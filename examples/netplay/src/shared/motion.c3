module shared;

import std::math;
import std::time;

const int TICK_RATE = 60;
const NanoDuration TICK = (NanoDuration)(1_000_000_000 / TICK_RATE);
const int SNAPSHOT_TICKS = 2;
const int SUBPIXELS = 64;
const float SPEED = 210.0f;

struct Position
{
	float x;
	float y;
}

// Both peers integrate exactly one tick on the same coordinate grid as the wire.
fn Position simulate(Position at, MoveInput direction)
{
	float step = SPEED / TICK_RATE;
	if (direction.dx && direction.dy) step = math::round(step * SUBPIXELS / math::sqrt(2.0f)) / SUBPIXELS;
	float half = BOX_SIZE / 2.0f;
	return {
		math::clamp(at.x + direction.dx * step, half, WORLD_WIDTH - half),
		math::clamp(at.y + direction.dy * step, half, WORLD_HEIGHT - half),
	};
}
