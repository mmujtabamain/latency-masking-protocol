module game;

import shared;
import std::time;

// Covers the combined input delays and the snapshot timeout at 60 Hz.
const int PENDING = 512;

struct PredictedInput
{
	MoveInput direction;
	Clock ready;
}

struct Prediction
{
	PredictedInput[PENDING] history;
	long sequence;
	long acknowledged;
	Position position;
}

fn bool Prediction.push(Prediction* self, MoveInput direction, Clock ready)
{
	if (self.sequence - self.acknowledged >= PENDING) return false;
	self.sequence++;
	self.history[self.sequence % PENDING] = { direction, ready };
	self.position = shared::simulate(self.position, direction);
	return true;
}

fn int Prediction.batch(Prediction* self, long sent, Clock now, MoveInput[] out, long* newest)
{
	long last = sent;
	while (last < self.sequence && self.history[(last + 1) % PENDING].ready <= now) last++;
	if (last == sent) return 0;
	long first = last - shared::INPUT_HISTORY + 1;
	if (first <= self.acknowledged) first = self.acknowledged + 1;
	for (long i = first; i <= last; i++) out[i - first] = self.history[i % PENDING].direction;
	*newest = last;
	return (int)(last - first + 1);
}

fn void Prediction.reconcile(Prediction* self, Position confirmed, long ack)
{
	assert(ack >= self.acknowledged && ack <= self.sequence);
	self.acknowledged = ack;
	self.position = confirmed;
	for (long i = ack + 1; i <= self.sequence; i++)
	{
		self.position = shared::simulate(self.position, self.history[i % PENDING].direction);
	}
}

// Play remote actors two snapshots behind the server on its fixed tick timeline.
const int SAMPLES = 8;

struct SnapshotHistory
{
	WorldState[SAMPLES] frames;
	int latest;
	int count;
	Clock anchor;
}

fn void SnapshotHistory.record(SnapshotHistory* self, WorldState* world, Clock now)
{
	if (self.count)
	{
		long elapsed = world.tick - self.frames[self.latest].tick;
		if (elapsed <= 0) return;
		self.anchor = self.anchor + (NanoDuration)((long)shared::TICK * elapsed);
		// Rebase when a stall exceeds the buffered timeline.
		if (self.anchor > now || now - self.anchor > shared::TICK * shared::SNAPSHOT_TICKS * 2) self.anchor = now;
	}
	else { self.anchor = now; }
	self.latest = (self.latest + 1) % SAMPLES;
	self.frames[self.latest] = *world;
	if (self.count < SAMPLES) self.count++;
}

fn Position SnapshotHistory.sample(SnapshotHistory* self, BoxState* box, Clock now)
{
	Position newer = { box.x, box.y };
	if (self.count < 2) return newer;
	NanoDuration behind = shared::TICK * (2 * shared::SNAPSHOT_TICKS) - (now - self.anchor);
	long latest_tick = self.frames[self.latest].tick;
	NanoDuration newer_age = time::NANO_DURATION_ZERO;
	for (int i = 1; i < self.count; i++)
	{
		WorldState* older = &self.frames[(self.latest + SAMPLES - i) % SAMPLES];
		int index = older.box_index(box.id);
		if (index < 0 || behind <= newer_age) return newer;
		BoxState* previous = &older.boxes[index];
		NanoDuration age = (NanoDuration)((long)shared::TICK * (latest_tick - older.tick));
		if (behind <= age)
		{
			float t = (float)(behind - newer_age) / (float)(age - newer_age);
			return { newer.x + t * (previous.x - newer.x), newer.y + t * (previous.y - newer.y) };
		}
		newer = { previous.x, previous.y };
		newer_age = age;
	}
	return newer;
}

// The most recent sampled commands regardless of their upstream readiness: peer previews are
// built from these, so a delayed upstream send cursor never holds them back.
fn int Prediction.recent(Prediction* self, MoveInput[] out, long* newest)
{
	if (!self.sequence) return 0;
	long first = self.sequence - (long)out.len + 1;
	if (first <= self.acknowledged) first = self.acknowledged + 1;
	if (first < 1) first = 1;
	if (first > self.sequence) return 0;
	for (long i = first; i <= self.sequence; i++) out[i - first] = self.history[i % PENDING].direction;
	*newest = self.sequence;
	return (int)(self.sequence - first + 1);
}
