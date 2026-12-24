module lmp_test_server;

import lmp;
import std::core::mem;

const ulong MOVE = 1;
const ulong GLOBAL = 1;

fn void send(ServerCore* s, int conn, Msg m)
{
	char[lmp::PACKET_CEILING] bytes;
	int n = lmp::encode(&m, bytes[..]);
	assert(n > 0);
	s.on_receive(conn, lmp::msg_channel(m.type), bytes[:n], 0);
}

// Counts queued messages of a type for a connection and clears the outbox.
fn int drain(ServerCore* s, int conn, MsgType type)
{
	int n;
	while (Out* o = s.outbox.pop())
	{
		Msg m;
		assert(lmp::decode(o.bytes[:o.length], o.channel, &m));
		if (o.conn == conn && m.type == type) n++;
	}
	return n;
}

fn ServerCore* make()
{
	ServerCore* s = mem::new(ServerCore);
	s.init(lmp::default_config(), 3, {});
	ulong[2] groups = { GLOBAL, 100 };
	assert(s.register_stream(MOVE, Policy.COVERED, groups[..], 16));
	return s;
}

fn void destroy(ServerCore* s)
{
	s.free();
	mem::free(s);
}

fn void ordered_streams_need_exactly_one_group() @test
{
	ServerCore* s = make();
	defer destroy(s);
	ulong[2] two = { 5, 6 };
	assert(!s.register_stream(2, Policy.SPECULATIVE, two[..]));
	assert(s.register_stream(2, Policy.SPECULATIVE, two[:1]));
	assert(!s.register_stream(2, Policy.SPECULATIVE, two[:1]));
	assert(!s.register_stream(3, Policy.SPECULATIVE, two[:1], lmp::MAX_PAYLOAD + 1));
}

fn void covered_stream_descriptors_are_validated() @test
{
	ServerCore* s = make();
	defer destroy(s);
	ulong[1] groups = { GLOBAL };
	// A fixed element size is only valid for COVERED streams, must fit the payload bound and limit.
	assert(!s.register_stream(3, Policy.SPECULATIVE, groups[..], 16, lmp::BLOCK_ELEMENT));
	assert(!s.register_stream(3, Policy.COVERED, groups[..], 8, lmp::BLOCK_ELEMENT));
	assert(!s.register_stream(3, Policy.COVERED, groups[..], 16, lmp::COVERED_ELEMENT + 1));
	assert(s.register_stream(3, Policy.COVERED, groups[..], 36, lmp::BLOCK_ELEMENT));
	assert(!s.register_stream(3, Policy.COVERED, groups[..], 36, lmp::BLOCK_ELEMENT));
	// Generic COVERED streams without a fixed element size keep their previous semantics.
	assert(s.register_stream(4, Policy.COVERED, groups[..], 16, 0));
}

fn void sessions_are_fresh_incarnations_and_players_are_bound() @test
{
	ServerCore* s = make();
	defer destroy(s);
	ulong a = s.on_connect(10, 1, 0x7F000001, 5000);
	ulong b = s.on_connect(11, 2, 0x7F000001, 5001);
	assert(a && b && a != b);
	s.announce(s.slot_of_conn(11), true);
	// The newcomer learns the existing player and the existing player learns the newcomer.
	assert(drain(s, 10, MsgType.PLAYER) == 1);
	s.on_disconnect(11, 0);
	ulong c = s.on_connect(11, 3, 0x7F000001, 5002);
	assert(c != b);
}

fn void relay_reaches_only_relay_subscribers_of_the_publisher_group() @test
{
	ServerCore* s = make();
	defer destroy(s);
	(void)s.on_connect(1, 1, 0, 0);
	(void)s.on_connect(2, 2, 0, 0);
	(void)s.on_connect(3, 3, 0, 0);
	send(s, 1, lmp::msg(MsgType.HELLO, 0, 0, 0));
	send(s, 2, lmp::msg(MsgType.HELLO, lmp::MODE_RELAY, 0, 0));
	send(s, 3, lmp::msg(MsgType.HELLO, 0, 0, 0));
	send(s, 1, lmp::msg(MsgType.SUBSCRIBE, GLOBAL, lmp::ROLE_PUBLISH, 1));
	send(s, 2, lmp::msg(MsgType.SUBSCRIBE, GLOBAL, lmp::ROLE_SUBSCRIBE, 1));
	send(s, 3, lmp::msg(MsgType.SUBSCRIBE, GLOBAL, lmp::ROLE_SUBSCRIBE, 1));
	(void)drain(s, 0, MsgType.NONE);
	char[3] codes = { 5, 5, 3 };
	s.relay(s.slot_of_conn(1), MOVE, 3, 1, codes[..]);
	int to_relay;
	int to_plain;
	while (Out* o = s.outbox.pop())
	{
		Msg m;
		assert(lmp::decode(o.bytes[:o.length], o.channel, &m) && m.type == MsgType.RELAY);
		assert((m.flags & 0x7F) == 1 && m.payload.len == 3 && m.f[2] == 3);
		if (o.conn == 2) to_relay++;
		if (o.conn == 3) to_plain++;
	}
	assert(to_relay == 1 && to_plain == 0);
}

fn void grants_need_both_memberships_and_expire_without_renewal() @test
{
	ServerCore* s = make();
	defer destroy(s);
	(void)s.on_connect(1, 1, 0, 0);
	(void)s.on_connect(2, 2, 0, 0);
	int a = s.slot_of_conn(1);
	int b = s.slot_of_conn(2);
	assert(s.grant(a, b, GLOBAL, 0) == 0);
	send(s, 1, lmp::msg(MsgType.SUBSCRIBE, GLOBAL, lmp::ROLE_PUBLISH, 1));
	send(s, 2, lmp::msg(MsgType.SUBSCRIBE, GLOBAL, lmp::ROLE_SUBSCRIBE, 1));
	assert(s.grant(a, a, GLOBAL, 0) == 0);
	ulong g = s.grant(a, b, GLOBAL, 0);
	assert(g != 0);
	// Renewal by a party extends the lease; a stranger's renewal is ignored.
	Msg renew = lmp::msg(MsgType.RENEW);
	renew.list[0] = g;
	renew.list_len = 1;
	char[lmp::PACKET_CEILING] bytes;
	int n = lmp::encode(&renew, bytes[..]);
	s.on_receive(2, lmp::CHANNEL_CONTROL, bytes[:n], 20 * lmp::SEC);
	s.service(40 * lmp::SEC);
	assert(s.find_grant(g) != null);
	s.service(51 * lmp::SEC);
	assert(s.find_grant(g) == null);
}

fn void unsubscribing_revokes_the_grants_it_supported() @test
{
	ServerCore* s = make();
	defer destroy(s);
	(void)s.on_connect(1, 1, 0, 0);
	(void)s.on_connect(2, 2, 0, 0);
	send(s, 1, lmp::msg(MsgType.SUBSCRIBE, GLOBAL, lmp::ROLE_PUBLISH, 1));
	send(s, 2, lmp::msg(MsgType.SUBSCRIBE, GLOBAL, lmp::ROLE_SUBSCRIBE, 1));
	ulong g = s.grant(s.slot_of_conn(1), s.slot_of_conn(2), GLOBAL, 0);
	(void)drain(s, 0, MsgType.NONE);
	send(s, 2, lmp::msg(MsgType.UNSUBSCRIBE, GLOBAL, lmp::ROLE_SUBSCRIBE));
	assert(s.find_grant(g) == null);
	assert(drain(s, 1, MsgType.REVOKE) == 1);
}
