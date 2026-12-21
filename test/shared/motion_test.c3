module test_shared_motion;

import shared;
import std::math;
import std::time;

fn void cardinal_and_diagonal_speed_match_within_coordinate_precision() @test
{
	Position straight = { 100, 100 };
	Position diagonal = straight;
	for (int i = 0; i < shared::TICK_RATE; i++)
	{
		straight = shared::simulate(straight, { 1, 0 });
		diagonal = shared::simulate(diagonal, { 1, 1 });
	}
	assert(straight.x == 310 && straight.y == 100);
	assert(math::abs((diagonal.x - 100) * math::sqrt(2.0f) - shared::SPEED) < 1.0f);
	assert(shared::simulate(straight, {}).x == straight.x);
	assert(shared::simulate({ 21, 979 }, { -1, 1 }).y == 979);
}

fn void remote_motion_continues_through_unchanged_and_reordered_snapshots() @test
{
	WorldMotion motion = {};
	WorldState world = { .self_id = 1, .count = 2 };
	world.boxes[0] = { .id = 1, .x = 100, .y = 100 };
	world.boxes[1] = { .id = 2, .x = 200, .y = 200 };
	Clock start = (Clock)time::sec(1).to_nano();
	NanoDuration interval = time::ms(100).to_nano();
	motion.update(&world, start, interval);
	assert(motion.boxes[1].position_at(start).x == 200);
	assert(motion.active_until < start);

	world.boxes[0].x = 160;
	world.boxes[1].x = 280;
	Clock changed = start + interval;
	motion.update(&world, changed, interval);
	assert(motion.boxes[0].position_at(changed).x == 160);
	assert(motion.boxes[1].position_at(changed).x == 200);

	Clock halfway = changed + interval / 2;
	assert(motion.boxes[1].position_at(halfway).x == 240);
	BoxState local = world.boxes[0];
	world.boxes[0] = world.boxes[1];
	world.boxes[1] = local;
	motion.update(&world, halfway, interval);
	assert(motion.boxes[0].id == 2 && motion.boxes[0].position_at(halfway).x == 240);
	assert(motion.active_until == changed + interval);
	assert(motion.boxes[0].position_at(changed + interval).x == 280);
}

fn void retargeting_starts_at_the_interpolated_position() @test
{
	WorldMotion motion = {};
	WorldState world = { .count = 1 };
	world.boxes[0] = { .id = 1, .x = 100, .y = 100 };
	Clock start = (Clock)time::sec(1).to_nano();
	NanoDuration interval = time::ms(100).to_nano();
	motion.update(&world, start, interval);

	world.boxes[0].x = 180;
	motion.update(&world, start, interval);
	Clock halfway = start + interval / 2;
	world.boxes[0].x = 120;
	motion.update(&world, halfway, interval);
	assert(motion.boxes[0].position_at(halfway).x == 140);
	assert(motion.boxes[0].position_at(halfway + interval).x == 120);

	world.count = 0;
	motion.update(&world, halfway, interval);
	assert(motion.count == 0 && motion.active_until < halfway);
}
