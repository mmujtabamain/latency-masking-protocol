module client;

import shared;
import std::math;
import std::time;

const int MAX_PENDING_INPUTS = shared::MAX_QUEUED_DELTAS;
const NanoDuration INPUT_INTERVAL = (NanoDuration)(shared::INPUT_STEP_MS * 1_000_000);

struct PendingDelta
{
	MoveInput delta;
	Clock ready_at;
}

fn MoveInput ease_velocity(MoveInput velocity, MoveInput direction)
{
	int target_x = direction.dx * shared::MOVE_STEP;
	int target_y = direction.dy * shared::MOVE_STEP;
	return {
		velocity.dx + math::clamp(target_x - velocity.dx, -2, 2),
		velocity.dy + math::clamp(target_y - velocity.dy, -2, 2),
	};
}

struct Prediction
{
	PendingDelta[MAX_PENDING_INPUTS] pending;
	int head;
	int count;
	int x;
	int y;
	Position from;
	Clock started;
}

fn void Prediction.reset(Prediction* self, int x, int y, Clock now)
{
	self.head = 0;
	self.count = 0;
	self.x = x;
	self.y = y;
	self.from = { (float)x, (float)y };
	self.started = now;
}

fn Position Prediction.position_at(Prediction* self, Clock now)
{
	return shared::interpolate_position(self.from, self.x, self.y, now - self.started, INPUT_INTERVAL);
}

fn bool Prediction.needs_frame(Prediction* self, Clock last_frame)
{
	return last_frame - self.started < INPUT_INTERVAL &&
		(self.from.x != (float)self.x || self.from.y != (float)self.y);
}

fn void Prediction.set_target(Prediction* self, int x, int y, Clock now)
{
	if (x == self.x && y == self.y) return;
	self.from = self.position_at(now);
	self.x = x;
	self.y = y;
	self.started = now;
}

fn void Prediction.push(Prediction* self, MoveInput delta, Clock now, Duration sending_delay = time::DURATION_ZERO)
{
	if ((delta.dx == 0 && delta.dy == 0) || self.count == MAX_PENDING_INPUTS) return;
	int tail = (self.head + self.count) % MAX_PENDING_INPUTS;
	self.pending[tail] = { delta, now + sending_delay };
	self.count++;

	int x = self.x;
	int y = self.y;
	shared::apply_delta(&x, &y, delta);
	self.set_target(x, y, now);
}

fn int Prediction.copy_ready(Prediction* self, MoveInput[] batch, int outstanding, Clock now)
{
	int limit = math::min(self.count - outstanding, (int)batch.len);
	int count = 0;
	for (; count < limit; count++)
	{
		PendingDelta next = self.pending[(self.head + outstanding + count) % MAX_PENDING_INPUTS];
		if (next.ready_at > now) break;
		batch[count] = next.delta;
	}
	return count;
}

fn void Prediction.reconcile(Prediction* self, int x, int y, int acknowledged, Clock now)
{
	assert(acknowledged <= self.count);
	self.head = (self.head + acknowledged) % MAX_PENDING_INPUTS;
	self.count -= acknowledged;
	for (int i = 0; i < self.count; i++)
	{
		shared::apply_delta(&x, &y, self.pending[(self.head + i) % MAX_PENDING_INPUTS].delta);
	}
	self.set_target(x, y, now);
}
