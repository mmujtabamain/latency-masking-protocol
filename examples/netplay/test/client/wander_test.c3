module lmp_test_wander;

import game;
import shared;

// The client's "Random motion": it keeps changing direction, turns away from walls it is heading
// into, and roams the world rather than pinning itself in a corner.
fn void wander_roams_and_turns_away_from_walls() @test
{
	Script script;
	script.init(ScriptKind.CONTINUOUS, 7);
	Position at = { 30, 30 };   // start in the top-left corner
	int changes;
	MoveInput last;
	float min_x = 1000;
	float max_x = 0;
	float min_y = 1000;
	float max_y = 0;
	int pinned;
	for (long tick = 0; tick < 60 * 120; tick++)
	{
		MoveInput d = script.wander(tick, at);
		assert(d.dx || d.dy, "always moving");
		if (d.dx != last.dx || d.dy != last.dy) changes++;
		last = d;
		// Never heads further into a wall it is close to.
		if (at.x < game::WANDER_MARGIN) assert(d.dx >= 0);
		if (at.x > shared::WORLD_WIDTH - game::WANDER_MARGIN) assert(d.dx <= 0);
		if (at.y < game::WANDER_MARGIN) assert(d.dy >= 0);
		if (at.y > shared::WORLD_HEIGHT - game::WANDER_MARGIN) assert(d.dy <= 0);
		Position next = shared::simulate(at, d);
		if (next.x == at.x && next.y == at.y) pinned++;
		at = next;
		if (at.x < min_x) min_x = at.x;
		if (at.x > max_x) max_x = at.x;
		if (at.y < min_y) min_y = at.y;
		if (at.y > max_y) max_y = at.y;
	}
	assert(changes > 100, "it keeps changing direction");
	assert(pinned == 0, "it never stands against a wall");
	assert(max_x - min_x > 500 && max_y - min_y > 500, "two minutes cover most of the world");
}

fn void wander_is_reproducible_for_a_seed() @test
{
	Script a;
	Script b;
	a.init(ScriptKind.CONTINUOUS, 42);
	b.init(ScriptKind.CONTINUOUS, 42);
	Position at = { 500, 500 };
	for (long tick = 0; tick < 600; tick++)
	{
		MoveInput da = a.wander(tick, at);
		MoveInput db = b.wander(tick, at);
		assert(da.dx == db.dx && da.dy == db.dy);
	}
}
