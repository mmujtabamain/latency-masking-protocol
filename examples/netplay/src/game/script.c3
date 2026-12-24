module game;

import shared;

// Small deterministic generator so that a seed reproduces a workload exactly on every platform.
struct Rng
{
	ulong state;
}

fn ulong Rng.next(Rng* self)
{
	self.state += 0x9E3779B97F4A7C15;
	ulong z = self.state;
	z = (z ^ (z >> 30)) * 0xBF58476D1CE4E5B9;
	z = (z ^ (z >> 27)) * 0x94D049BB133111EB;
	return z ^ (z >> 31);
}

// Uniform integer in [low, high].
fn int Rng.range(Rng* self, int low, int high)
{
	if (high <= low) return low;
	return low + (int)(self.next() % (ulong)(high - low + 1));
}

fn double Rng.unit(Rng* self) => (double)(self.next() >> 11) / (double)(1ul << 53);

enum ScriptKind
{
	ONSETS,
	CONTINUOUS,
	IDLE,
}

// A motion script is a pure function of its seed and the tick index. Onsets are separated by
// idle periods so that every observer can attribute a visible start of motion to one onset.
// Directions alternate with their opposite, which keeps the player away from the walls without
// reading its position, so the script never depends on where the server spawned the player.
struct Script
{
	ScriptKind kind;
	Rng rng;
	long segment_end;
	bool moving;
	MoveInput direction;
	MoveInput last_direction;
	int onsets;
}

const MoveInput[8] DIRECTIONS = {
	{ 1, 0 }, { -1, 0 }, { 0, 1 }, { 0, -1 }, { 1, 1 }, { -1, -1 }, { 1, -1 }, { -1, 1 },
};

fn void Script.init(Script* self, ScriptKind kind, ulong seed)
{
	*self = { .kind = kind, .rng = { seed * 0x2545F4914F6CDD1D + 1 } };
	// Start idle for a seeded interval so that bots do not all move on the same tick.
	self.segment_end = self.rng.range(30, 90);
}

// Returns the direction for tick index `tick` (60 Hz, counted from 0) and whether this tick
// starts a new onset. Ticks must be requested in increasing order.
fn MoveInput Script.sample(Script* self, long tick, bool* onset)
{
	*onset = false;
	switch (self.kind)
	{
		case IDLE:
			return {};
		case CONTINUOUS:
			if (tick >= self.segment_end)
			{
				self.direction = DIRECTIONS[self.rng.range(0, 7)];
				self.segment_end = tick + self.rng.range(20, 60);
				if (!self.moving) *onset = true;
				self.moving = true;
			}
			return self.direction;
		case ONSETS:
			if (tick < self.segment_end) return self.moving ? self.direction : (MoveInput){};
			if (self.moving)
			{
				self.moving = false;
				self.segment_end = tick + self.rng.range(48, 84);
				return {};
			}
			self.moving = true;
			*onset = true;
			self.onsets++;
			if (self.onsets % 2 == 0)
			{
				self.direction = { -self.last_direction.dx, -self.last_direction.dy };
			}
			else
			{
				self.direction = DIRECTIONS[self.rng.range(0, 7)];
			}
			self.last_direction = self.direction;
			self.segment_end = tick + self.rng.range(15, 30);
			return self.direction;
	}
}

const float WANDER_MARGIN = 90;

// Random motion for a player that can see its own position (the GUI client's "Random motion"):
// a new random direction every 1/3 to 1 s, turned away from any wall it is close to and heading
// into, so the player roams the whole world instead of pinning itself in a corner.
fn MoveInput Script.wander(Script* self, long tick, Position at)
{
	if (tick >= self.segment_end || !self.moving)
	{
		self.direction = DIRECTIONS[self.rng.range(0, 7)];
		self.segment_end = tick + self.rng.range(20, 60);
		self.moving = true;
	}
	MoveInput d = self.direction;
	if (at.x < WANDER_MARGIN && d.dx < 0) d.dx = 1;
	if (at.x > shared::WORLD_WIDTH - WANDER_MARGIN && d.dx > 0) d.dx = -1;
	if (at.y < WANDER_MARGIN && d.dy < 0) d.dy = 1;
	if (at.y > shared::WORLD_HEIGHT - WANDER_MARGIN && d.dy > 0) d.dy = -1;
	self.direction = d;
	return d;
}
