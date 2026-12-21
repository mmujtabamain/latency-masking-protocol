module test_shared_motion;

import shared;
import std::math;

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
