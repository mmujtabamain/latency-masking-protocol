module lmp_test_remote;

import game;
import lmp;
import shared;
import std::time;

fn void noop(void* context, lmp::Event* e) {}

// The plan's worked example: a horizontal input advances 3.5 units at 210 units/s and 60 Hz.
fn void replay_matches_the_worked_movement_example() @test
{
	CoveredRx rx;
	rx.init(1, lmp::SEC, { &noop, null });
	defer rx.free();
	ulong session = 77;
	rx.on_checkpoint(session, 50, 0);
	char[3] right = { 7, 7, 7 }; // direction code of { 1, 0 }
	assert(shared::direction_code({ 1, 0 }) == 7);
	assert(rx.on_batch(session, 53, 1, right[..], 1) == 3);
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
	CoveredRx rx;
	rx.init(1, lmp::SEC, { &noop, null });
	defer rx.free();
	ulong session = 5;
	rx.on_checkpoint(session, 10, 0);
	char[1] right = { 7 };
	assert(rx.on_batch(session, 12, 1, right[..], 0) == 1);
	assert(game::replay({ 100, 100 }, 10, &rx, session).x == 100);
	assert(rx.on_batch(session, 11, 1, right[..], 0) == 1);
	assert(game::replay({ 100, 100 }, 10, &rx, session).x == 107);
}

fn void display_smooths_corrections_and_falls_back_without_a_route() @test
{
	CoveredRx rx;
	rx.init(1, lmp::SEC, { &noop, null });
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
	char[3] right = { 7, 7, 7 };
	assert(rx.on_batch(9, 53, 1, right[..], 0) == 3);
	r.last_preview = 1000;
	Position shown = view.display(&world.boxes[1], &history, &rx, start, 1000);
	assert(shown.x == 110.5f);
	// Without previews for 250 ms the display falls back to interpolation.
	shown = view.display(&world.boxes[1], &history, &rx, start, 400_000);
	assert(view.metrics.fallbacks == 1);
}
