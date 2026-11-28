module client;

import shared;
import std::math;
import std::time;

const int MAX_PENDING_INPUTS = 2 * shared::MAX_INPUT_BATCH;
const NanoDuration INPUT_INTERVAL = (NanoDuration)(shared::INPUT_STEP_MS * 1_000_000);

struct CameraPosition
{
	float x;
	float y;
}

struct Prediction
{
	MoveInput[MAX_PENDING_INPUTS] pending;
	int head;
	int count;
	int x;
	int y;
	CameraPosition from;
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

fn CameraPosition Prediction.position_at(Prediction* self, Clock now)
{
	float fraction = math::clamp((float)(now - self.started) / (float)INPUT_INTERVAL, 0.0f, 1.0f);
	return {
		self.from.x + ((float)self.x - self.from.x) * fraction,
		self.from.y + ((float)self.y - self.from.y) * fraction,
	};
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

fn void Prediction.push(Prediction* self, MoveInput input, Clock now)
{
	if ((input.dx == 0 && input.dy == 0) || self.count == MAX_PENDING_INPUTS) return;
	int tail = (self.head + self.count) % MAX_PENDING_INPUTS;
	self.pending[tail] = input;
	self.count++;

	int x = self.x;
	int y = self.y;
	shared::apply_movement(&x, &y, input);
	self.set_target(x, y, now);
}

fn int Prediction.copy_pending(Prediction* self, MoveInput[] batch)
{
	int count = math::min(self.count, (int)batch.len);
	for (int i = 0; i < count; i++) batch[i] = self.pending[(self.head + i) % MAX_PENDING_INPUTS];
	return count;
}

fn void Prediction.reconcile(Prediction* self, int x, int y, int acknowledged, Clock now)
{
	assert(acknowledged <= self.count);
	self.head = (self.head + acknowledged) % MAX_PENDING_INPUTS;
	self.count -= acknowledged;
	for (int i = 0; i < self.count; i++)
	{
		shared::apply_movement(&x, &y, self.pending[(self.head + i) % MAX_PENDING_INPUTS]);
	}
	self.set_target(x, y, now);
}
