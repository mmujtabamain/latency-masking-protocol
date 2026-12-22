module test_client_diagnostics;

import game;
import std::core::mem;

fn void diagnostics_report_unknown_measurements_as_unknown() @test
{
	SessionStats s = { .mode = Mode.ADAPTIVE, .server_rtt_ms = -1, .peer_rtt_ms = -1, .lead_ms = -1 };
	@pool()
	{
		String text = s.describe(tmem);
		assert(text.contains("Mode adaptive"));
		assert(text.contains("Server RTT unknown"));
		assert(text.contains("best peer RTT unknown"));
		assert(text.contains("matched lead unknown"));
		assert(text.contains("Routes to none · from none"));
	};
}

fn void diagnostics_list_routes_and_counts() @test
{
	SessionStats s = { .mode = Mode.RANDOM, .outgoing = 2, .incoming = 1, .candidates = 3, .server_rtt_ms = 81,
		.peer_rtt_ms = 6, .lead_ms = 170, .pending = 4, .corrections = 1, .expired = 2, .fallbacks = 5,
		.out_count = 2, .in_count = 1 };
	s.routes_out[0] = 2;
	s.routes_out[1] = 3;
	s.routes_in[0] = 2;
	@pool()
	{
		String text = s.describe(tmem);
		assert(text.contains("out 2 · in 1 · candidates 3"));
		assert(text.contains("Routes to 2, 3 · from 2"));
		assert(text.contains("Server RTT 81 ms · best peer RTT 6 ms · matched lead 170 ms"));
		assert(text.contains("Pending 4 · corrections 1 · expired 2 · fallbacks 5"));
	};
}

fn void snapshot_only_client_skips_protocol_startup() @test
{
	game::Session session = { .mode = Mode.SERVER };
	session.on_upstream_connected();
	assert(!session.started && !session.core && !session.peers.is_open());
	assert(!session.movement());
	game::RemoteView remote;
	SessionStats stats = game::stats(&session, &remote);
	assert(stats.mode == Mode.SERVER && !stats.outgoing && !stats.incoming && !stats.candidates);
}
