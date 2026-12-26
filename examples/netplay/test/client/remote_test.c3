module lmp_test_remote;

import game;
import lmp;
import shared;
import std::time;

// The plan's worked example: a horizontal input advances 3.5 units at 210 units/s and 60 Hz.
fn void replay_matches_the_worked_movement_example() @test
{
	PreviewStore rx;
	rx.init(1);
	defer rx.free();
	ulong session = 77;
	rx.on_checkpoint(session, 50, 0);
	char[1] right = { 7 }; // direction code of { 1, 0 }
	assert(shared::direction_code({ 1, 0 }) == 7);
	assert(rx.on_preview(session, 51, right[..], 1));
	assert(rx.on_preview(session, 52, right[..], 1));
	assert(rx.on_preview(session, 53, right[..], 1));
	Position at = game::replay({ 100, 100 }, 50, &rx, session);
	assert(at.x == 110.5f);
	// A snapshot of 107 through 52 still displays 110.5.
	rx.on_checkpoint(session, 52, 2);
	assert(game::replay({ 107, 100 }, 52, &rx, session).x == 110.5f);
	// A snapshot of 103.5 through 52 (one input skipped by the server) yields 107.
	assert(game::replay({ 103.5f, 100 }, 52, &rx, session).x == 107.0f);
}

fn void replay_stops_at_a_gap_and_never_invents_inputs() @test
{
	PreviewStore rx;
	rx.init(1);
	defer rx.free();
	ulong session = 5;
	rx.on_checkpoint(session, 10, 0);
	char[1] right = { 7 };
	assert(rx.on_preview(session, 12, right[..], 0));
	assert(game::replay({ 100, 100 }, 10, &rx, session).x == 100);
	assert(rx.on_preview(session, 11, right[..], 0));
	assert(game::replay({ 100, 100 }, 10, &rx, session).x == 107);
}

fn void display_smooths_corrections_and_falls_back_without_a_route() @test
{
	PreviewStore rx;
	rx.init(1);
	defer rx.free();
	RemoteView view;
	SnapshotHistory history;
	WorldState world = { .tick = 2, .self_id = 1, .count = 2 };
	world.boxes[0] = { 1, 500, 500, 1, 0 };
	world.boxes[1] = { 2, 100, 100, 1, 50 };
	Clock start = (Clock)time::sec(1).to_nano();
	history.record(&world, start);
	view.on_snapshot(&world, &rx, null, 0);
	Remote* r = view.find(2, false);
	r.session = 9;
	rx.on_checkpoint(9, 50, 0);
	char[1] right = { 7 };
	assert(rx.on_preview(9, 51, right[..], 0));
	assert(rx.on_preview(9, 52, right[..], 0));
	assert(rx.on_preview(9, 53, right[..], 0));
	r.last_preview = 1000;
	Position shown = view.display(&world.boxes[1], &history, &rx, start, 1000);
	assert(shown.x == 110.5f);
	// Without previews for 250 ms the display falls back to interpolation.
	shown = view.display(&world.boxes[1], &history, &rx, start, 400_000);
	assert(view.metrics.fallbacks == 1);
}

// The client's "update paths": direct when a grant from that publisher carried a preview
// recently, relay when previews arrive on no direct route, server when only snapshots move it.
fn void update_path_tells_direct_relay_and_server_apart() @test
{
	RemoteView view;
	lmp::ClientCore* core = mem::new(lmp::ClientCore);
	defer mem::free(core);
	core.session = 9;
	long now = 10_000_000;

	assert(view.path(core, 5, now) == UpdatePath.SERVER, "unknown player: snapshots only");
	Remote* r = view.find(5, true);
	r.session = 41;
	assert(view.path(core, 5, now) == UpdatePath.SERVER, "no preview yet");

	r.last_preview = now - 10_000;
	assert(view.path(core, 5, now, Mode.RELAY) == UpdatePath.RELAY, "relay mode only gets relayed previews");
	// Peer modes get previews only on direct routes, even right after a transfer replaced the grant.
	assert(view.path(core, 5, now, Mode.ADAPTIVE) == UpdatePath.DIRECT);
	assert(view.path(core, 5, now, Mode.MESH) == UpdatePath.DIRECT);

	core.grants[0] = { .used = true, .id = 3, .publisher = 41, .subscriber = 9, .last_preview = now - 20_000 };
	assert(view.path(core, 5, now, Mode.RELAY) == UpdatePath.DIRECT, "a live grant is direct in any mode");
	assert(view.path(null, 5, now, Mode.RELAY) == UpdatePath.RELAY);

	// A grant to someone else, or one that went quiet, is not this player's direct route.
	core.grants[0].subscriber = 8;
	assert(view.path(core, 5, now, Mode.RELAY) == UpdatePath.RELAY);
	core.grants[0].subscriber = 9;
	core.grants[0].last_preview = now - game::ROUTE_IDLE_US;
	assert(view.path(core, 5, now, Mode.RELAY) == UpdatePath.RELAY);

	// Once previews stop altogether the player is back on snapshots.
	r.last_preview = now - game::ROUTE_IDLE_US;
	assert(view.path(core, 5, now) == UpdatePath.SERVER);
	assert(UpdatePath.DIRECT.label() == "direct" && UpdatePath.RELAY.label() == "relay" && UpdatePath.SERVER.label() == "server");
}
