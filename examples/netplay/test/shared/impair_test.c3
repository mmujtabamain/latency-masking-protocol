module test_shared_impair;

import shared;
import enet;

fn void impairment_specs_parse_hosts_ports_starts_and_values() @test
{
	Impairments list;
	assert(list.add("upstream=80"));
	assert(list.add("peer:41000@6500=150/10/5"));
	assert(list.add("server@1000=0/0/100"));
	assert(list.count == 3);
	ImpairStep a = list.steps[0];
	assert(a.host == ImpairHost.UPSTREAM && a.port == 0 && a.start_us == 0 && a.delay_us == 80_000 && !a.jitter_us && !a.loss_ppm);
	ImpairStep b = list.steps[1];
	assert(b.host == ImpairHost.PEER && b.port == 41000 && b.start_us == 6_500_000);
	assert(b.delay_us == 150_000 && b.jitter_us == 10_000 && b.loss_ppm == 50_000);
	ImpairStep c = list.steps[2];
	assert(c.host == ImpairHost.SERVER && c.start_us == 1_000_000 && c.loss_ppm == 1_000_000);
}

fn void malformed_impairment_specs_are_rejected() @test
{
	Impairments list;
	assert(!list.add("upstream"));
	assert(!list.add("sideways=10"));
	assert(!list.add("peer:70000=10"));
	assert(!list.add("peer=-5"));
	assert(!list.add("peer=10/1/101"));
	assert(!list.add("peer=10/1/1/1"));
	assert(!list.add("peer@x=10"));
	assert(!list.add("peer="));
	assert(list.count == 0);
}

// Datagrams the stage cannot hold are discarded but reported to ENet as sent, so they look like
// loss. They must be counted apart from configured loss and surface in Impairments.report.
fn void impairment_overflow_is_counted_apart_from_configured_loss() @test
{
	enet::enet_initialize();
	enet::Host receiver;
	enet::Host sender;
	int receiver_port;
	int sender_port;
	assert(receiver.listen(4, 2, &receiver_port));
	assert(sender.listen(4, 2, &sender_port));
	int previous = enet::lmp_impair_capacity(1);
	assert(sender.impair(receiver_port, 20_000, 0, 0));

	Impairments list;
	ImpairCounters before = list.report(shared::now_us(), null, true);
	// Two connection attempts flush as two datagrams: the first is delayed, the second has no room.
	assert(sender.connect(0x7f000001, receiver_port, 2, 0) >= 0);
	assert(sender.connect(0x7f000001, receiver_port, 2, 0) >= 0);
	sender.flush();
	ImpairCounters after = list.report(shared::now_us(), null, true);
	assert(after.delayed - before.delayed == 1, "one datagram delayed");
	assert(after.overflow - before.overflow == 1, "one datagram overflowed");
	assert(after.dropped == before.dropped, "overflow is not configured loss");
	assert(list.reported.overflow == after.overflow);

	// A throttled report inside the interval returns what was last traced, without reading again.
	ImpairCounters throttled = list.report(list.reported_at + 1);
	assert(throttled.overflow == after.overflow);

	// Let the delayed datagram leave before the sockets close, then restore the stage.
	assert(sender.impair(receiver_port, 0, 0, 0));
	long deadline = shared::now_us() + 200_000;
	while (enet::lmp_impair_pump() >= 0 && shared::now_us() < deadline) enet::wait(&receiver, null, 5);
	enet::lmp_impair_capacity(previous);
	sender.close();
	receiver.close();
}

fn void receive_delay_holds_handshake_across_live_change() @test
{
	enet::enet_initialize();
	enet::Host receiver;
	enet::Host sender;
	int port;
	int source;
	assert(receiver.listen(2, 2, &port));
	assert(sender.listen(2, 2, &source));
	defer receiver.close();
	defer sender.close();
	assert(receiver.receive_delay(40_000));
	ulong delayed = shared::impair_counters().delayed;
	long start = shared::now_us();
	assert(sender.connect(0x7f000001, port, 2, 0) >= 0);
	sender.flush();
	enet::Event event;
	// A successful flush does not mean the loopback socket is already readable.
	while (shared::impair_counters().delayed == delayed)
	{
		assert(shared::now_us() < start + 500_000, "no datagram entered the receive queue");
		assert(receiver.poll(&event) == 0);
	}
	assert(receiver.receive_delay(0));
	while (shared::now_us() < start + 1_000_000)
	{
		(void)sender.poll(&event);
		if (receiver.poll(&event) == enet::CONNECT)
		{
			assert(shared::now_us() >= start + 40_000);
			return;
		}
		enet::wait(&receiver, &sender, 1);
	}
	assert(false, "delayed handshake timed out");
}
