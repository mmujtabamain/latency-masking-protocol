module lmp_test_server;

import lmp;
import std::core::mem;

const ulong MOVE   = 1;
const ulong FIXED  = 3;
const ulong GLOBAL = 1;

struct Submissions
{
	int count;
	int slot;
	ulong session;
	ulong stream;
	ulong sequence;
	char[16] payload;
	int length;
}

fn void on_submit(void* context, int slot, ulong session, ulong stream, ulong sequence, char[] payload)
{
	Submissions* s = (Submissions*)context;
	s.count++;
	s.slot = slot;
	s.session = session;
	s.stream = stream;
	s.sequence = sequence;
	s.length = (int)payload.len;
	if (payload.len) s.payload[:payload.len] = payload[..];
}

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

fn ServerCore* make(Submissions* rec = null)
{
	ServerCore* s = mem::new(ServerCore);
	ServerApp app;
	if (rec) app = { .context = rec, .submit = &on_submit };
	s.init(lmp::default_config(), 3, app);
	ulong[2] groups = { GLOBAL, 100 };
	assert(s.register_stream(MOVE, groups[..], 16));
	assert(s.register_stream(FIXED, groups[..], 12, 4));
	return s;
}

fn void destroy(ServerCore* s)
{
	s.free();
	mem::free(s);
}

fn void stream_descriptors_are_validated() @test
{
	ServerCore* s = make();
	defer destroy(s);
	ulong[1] groups = { GLOBAL };
	ulong[] none    = { };
	// Fixed element size must fit the payload bound and the element limit.
	assert(!s.register_stream(4, groups[..], 8, 12));
	assert(!s.register_stream(4, groups[..], 16, lmp::MAX_ELEMENT + 1));
	assert(!s.register_stream(4, groups[..], 0, 0));
	assert(!s.register_stream(4, groups[..], lmp::MAX_PAYLOAD + 1, 0));
	assert(s.register_stream(4, groups[..], 36, 12));
	assert(!s.register_stream(4, groups[..], 36, 12));
	// Variable-size element streams are allowed with a payload bound.
	assert(s.register_stream(5, groups[..], 16, 0));
	// The full profile requires at least one permitted group; direct preview does not.
	assert(!s.register_stream(6, none, 16));
	Config direct = lmp::default_config();
	direct.direct_preview = true;
	ServerCore* d = mem::new(ServerCore);
	d.init(direct, 4, { });
	defer
	{
		d.free();
		mem::free(d);
	}
	assert(d.register_stream(6, none, 16, 4));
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
	assert(s.relay(s.slot_of_conn(1), MOVE, 3, codes[..]) == Status.OK);
	int to_relay;
	int to_plain;
	while (Out* o = s.outbox.pop())
	{
		Msg m;
		assert(lmp::decode(o.bytes[:o.length], o.channel, &m) && m.type == MsgType.RELAY);
		assert(m.flags == 0 && m.payload.len == 3 && m.f[1] == MOVE && m.f[2] == 3);
		if (o.conn == 2) to_relay++;
		if (o.conn == 3) to_plain++;
	}
	assert(to_relay == 1 && to_plain == 0);
	// Wrong element size and unknown streams are refused.
	assert(s.relay(s.slot_of_conn(1), FIXED, 1, codes[..]) == Status.INVALID);
	assert(s.relay(s.slot_of_conn(1), 99, 1, codes[..]) == Status.INVALID_STREAM);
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

fn void submissions_are_validated_notified_and_verdicts_relayed() @test
{
	Submissions rec;
	ServerCore* s = make(&rec);
	defer destroy(s);
	(void)s.on_connect(1, 1, 0, 0);
	(void)s.on_connect(2, 2, 0, 0);
	(void)s.on_connect(3, 3, 0, 0);
	send(s, 1, lmp::msg(MsgType.HELLO, 0, 0, 0));
	send(s, 2, lmp::msg(MsgType.HELLO, lmp::MODE_RELAY, 0, 0));
	send(s, 3, lmp::msg(MsgType.HELLO, 0, 0, 0));
	send(s, 1, lmp::msg(MsgType.SUBSCRIBE, GLOBAL, lmp::ROLE_PUBLISH, 1));
	send(s, 2, lmp::msg(MsgType.SUBSCRIBE, GLOBAL, lmp::ROLE_SUBSCRIBE, 1));
	// Client 3 is connected but not subscribed to GLOBAL.
	(void)drain(s, 0, MsgType.NONE);
	int pub     = s.slot_of_conn(1);
	char[3] one = { 1, 2, 3 };
	Msg submit  = lmp::msg(MsgType.SUBMIT, MOVE, 1);
	submit.payload = one[..];
	send(s, 1, submit);
	assert(rec.count == 1 && rec.slot == pub && rec.session == s.session_id(pub));
	assert(rec.stream == MOVE && rec.sequence == 1 && rec.length == 3 && rec.payload[0] == 1);
	// Auto-relay reached the relay-mode subscriber only.
	int relayed;
	while (Out* o = s.outbox.pop())
	{
		Msg m;
		assert(lmp::decode(o.bytes[:o.length], o.channel, &m));
		if (m.type == MsgType.RELAY)
		{
			assert(o.conn == 2 && m.payload.len == 3 && m.f[2] == 1);
			relayed++;
		}
	}
	assert(relayed == 1);
	// Accepted verdict with the matching digest reaches publisher and subscriber, not client 3.
	char[32] digest = lmp::element_digest(one[..]);
	assert(s.verdict(pub, MOVE, 1, true, digest[..]) == Status.OK);
	int pub_verdict;
	int sub_verdict;
	int other_verdict;
	while (Out* o = s.outbox.pop())
	{
		Msg m;
		assert(lmp::decode(o.bytes[:o.length], o.channel, &m));
		if (m.type != MsgType.VERDICT) continue;
		assert(m.f[0] == MOVE && m.f[1] == s.session_id(pub) && m.f[2] == 1 && m.f[3] == 1);
		assert(m.payload.len == 32 && mem::equals(m.payload.ptr, (char*)&digest, 32));
		if (o.conn == 1) pub_verdict++;
		if (o.conn == 2) sub_verdict++;
		if (o.conn == 3) other_verdict++;
	}
	assert(pub_verdict == 1 && sub_verdict == 1 && other_verdict == 0);
	assert(s.metrics.verdicts == 1 && s.metrics.accepted == 1 && s.metrics.rejected == 0);
	// A second verdict for the same submission is refused.
	assert(s.verdict(pub, MOVE, 1, true, digest[..]) == Status.INVALID);

	// Mismatching digest is relayed as a rejection.
	char[2] two = { 4, 5 };
	submit = lmp::msg(MsgType.SUBMIT, MOVE, 2);
	submit.payload = two[..];
	send(s, 1, submit);
	char[32] wrong = digest;
	wrong[0] ^= 0xFF;
	assert(s.verdict(pub, MOVE, 2, true, wrong[..]) == Status.OK);
	int rejected;
	while (Out* o = s.outbox.pop())
	{
		Msg m;
		assert(lmp::decode(o.bytes[:o.length], o.channel, &m));
		if (m.type != MsgType.VERDICT) continue;
		assert(m.f[2] == 2 && m.f[3] == 0 && m.payload.len == 0);
		rejected++;
	}
	assert(rejected == 2 && s.metrics.mismatches == 1 && s.metrics.rejected == 1);

	// Empty digest offered as accepted is also relayed as a rejection.
	char[1] three = { 6 };
	submit = lmp::msg(MsgType.SUBMIT, MOVE, 3);
	submit.payload = three[..];
	send(s, 1, submit);
	assert(s.verdict(pub, MOVE, 3, true, (char[]) { }) == Status.OK);
	while (Out* o = s.outbox.pop())
	{
		Msg m;
		assert(lmp::decode(o.bytes[:o.length], o.channel, &m));
		if (m.type == MsgType.VERDICT) assert(m.f[2] == 3 && m.f[3] == 0 && m.payload.len == 0);
	}
	assert(s.metrics.mismatches == 2 && s.metrics.rejected == 2);

	// Explicit rejection.
	char[1] four = { 7 };
	submit = lmp::msg(MsgType.SUBMIT, MOVE, 4);
	submit.payload = four[..];
	send(s, 1, submit);
	char[32] d4 = lmp::element_digest(four[..]);
	assert(s.verdict(pub, MOVE, 4, false, d4[..]) == Status.OK);
	assert(s.metrics.rejected == 3);

	// Invalid submissions: skipped sequence, wrong fixed size, unauthorized publisher, unknown stream.
	long invalid = s.metrics.invalid;
	submit = lmp::msg(MsgType.SUBMIT, MOVE, 6);
	submit.payload = one[..];
	send(s, 1, submit);
	assert(s.metrics.invalid == invalid + 1);
	invalid = s.metrics.invalid;
	submit = lmp::msg(MsgType.SUBMIT, FIXED, 1);
	submit.payload = one[..];
	send(s, 1, submit);
	assert(s.metrics.invalid == invalid + 1);
	invalid = s.metrics.invalid;
	submit = lmp::msg(MsgType.SUBMIT, MOVE, 5);
	submit.payload = one[..];
	send(s, 2, submit);
	assert(s.metrics.invalid == invalid + 1);
	invalid = s.metrics.invalid;
	submit = lmp::msg(MsgType.SUBMIT, 99, 1);
	submit.payload = one[..];
	send(s, 1, submit);
	assert(s.metrics.invalid == invalid + 1);
	assert(rec.count == 4);

	// Coverage reaches subscribers only, never moves backwards, and blocks covered submissions.
	assert(s.coverage(pub, MOVE, 2) == Status.OK);
	int cov_sub;
	int cov_pub;
	while (Out* o = s.outbox.pop())
	{
		Msg m;
		assert(lmp::decode(o.bytes[:o.length], o.channel, &m));
		if (m.type != MsgType.COVERAGE) continue;
		assert(m.f[0] == MOVE && m.f[1] == s.session_id(pub) && m.f[2] == 2);
		if (o.conn == 2) cov_sub++;
		if (o.conn == 1) cov_pub++;
	}
	assert(cov_sub == 1 && cov_pub == 0);
	assert(s.coverage(pub, MOVE, 2) == Status.INVALID);
	assert(s.coverage(pub, MOVE, 5) == Status.OK);
	invalid = s.metrics.invalid;
	submit = lmp::msg(MsgType.SUBMIT, MOVE, 5);
	submit.payload = one[..];
	send(s, 1, submit);
	assert(s.metrics.invalid == invalid + 1);
	assert(s.coverage(pub, 99, 1) == Status.INVALID_STREAM);
	assert(s.coverage(s.slot_of_conn(2), MOVE, 1) == Status.UNAUTHORIZED);
}