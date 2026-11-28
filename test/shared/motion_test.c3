module test_shared_motion;

import shared;
import std::time;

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
