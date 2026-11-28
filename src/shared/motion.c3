module shared;

import std::math;
import std::time;

struct Position
{
	float x;
	float y;
}

fn Position interpolate_position(Position from, int x, int y, NanoDuration elapsed, NanoDuration duration)
{
	float fraction = math::clamp((float)elapsed / (float)duration, 0.0f, 1.0f);
	return { from.x + ((float)x - from.x) * fraction, from.y + ((float)y - from.y) * fraction };
}

struct BoxMotion
{
	int id;
	int x;
	int y;
	Position from;
	Clock started;
	NanoDuration duration;
}

fn Position BoxMotion.position_at(BoxMotion* self, Clock now)
{
	if (self.duration == time::NANO_DURATION_ZERO) return { (float)self.x, (float)self.y };
	return interpolate_position(self.from, self.x, self.y, now - self.started, self.duration);
}

struct WorldMotion
{
	BoxMotion[MAX_CLIENTS] boxes;
	int count;
	Clock active_until;
}

fn void WorldMotion.update(WorldMotion* self, WorldState* world, Clock now, NanoDuration duration)
{
	WorldMotion next = { .count = world.count };
	for (int i = 0; i < world.count; i++)
	{
		BoxState* box = &world.boxes[i];
		BoxMotion motion = { .id = box.id, .x = box.x, .y = box.y };
		if (box.id != world.self_id)
		{
			foreach (&old : self.boxes[:self.count])
			{
				if (old.id != box.id) continue;
				motion = *old;
				if (box.x != old.x || box.y != old.y)
				{
					motion.from = old.position_at(now);
					motion.x = box.x;
					motion.y = box.y;
					motion.started = now;
					motion.duration = duration;
				}
				break;
			}
		}
		Clock end = motion.started + motion.duration;
		if (end > next.active_until) next.active_until = end;
		next.boxes[i] = motion;
	}
	*self = next;
}
