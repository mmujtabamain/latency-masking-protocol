module game;

import lmp;
import shared;
import std::math;
import std::time;

// Remote rendering for the movement adapter. Every remote player has its latest confirmed
// position and coverage (the snapshot record, a checkpoint of its element stream). While previews
// arrive (from a direct peer route or the server relay) it is drawn from a prediction: the
// confirmed position plus a replay of the unique contiguous inputs above coverage, with the same
// movement function as the server and without the two-snapshot interpolation delay. Otherwise it
// is drawn from ordinary interpolation. Visible corrections are smoothed over 100 ms; spawns, new
// sessions and jumps larger than one box snap.

const long SMOOTH_US = 100_000;
const long ROUTE_IDLE_US = 250_000;

struct Remote
{
	int id;
	ulong session;
	Position base;
	long coverage;
	bool predicted;
	long last_preview;
	Position offset;       // visible correction still being smoothed away
	long offset_start;
	Position shown;
	bool has_shown;
	long blend_start;      // switching between prediction and interpolation
	Position blend_from;
}

struct RemoteMetrics
{
	long corrections;
	double correction_distance;
	long snaps;
	long fallbacks;
}

struct RemoteView
{
	Remote[shared::MAX_CLIENTS] players;
	int count;
	RemoteMetrics metrics;
	bool latest_only;   // matched-rendering control: draw the newest snapshot, no interpolation delay
}

fn Remote* RemoteView.find(&self, int id, bool create)
{
	for (int i = 0; i < self.count; i++) if (self.players[i].id == id) return &self.players[i];
	if (!create || self.count == shared::MAX_CLIENTS) return null;
	Remote* r = &self.players[self.count++];
	*r = { .id = id };
	return r;
}

// Replays the contiguous previewed inputs above `coverage` from `base`.
fn Position replay(Position base, long coverage, PreviewStore* rx, ulong session, long* replayed = null)
{
	Position at = base;
	if (!rx || !session) return at;
	ulong from = coverage < 0 ? 0 : (ulong)coverage;
	ulong count = rx.contiguous_after(session, from);
	for (ulong i = 1; i <= count; i++)
	{
		char[] op = rx.get_after(session, from + i);
		if (!op.len || op[0] > 8) break;
		at = shared::simulate(at, shared::direction_of(op[0]));
	}
	if (replayed) *replayed = (long)count;
	return at;
}

// A new authoritative snapshot: replace every base, and turn the difference the new base makes
// to the current prediction into a smoothed visible correction.
fn void RemoteView.on_snapshot(&self, WorldState* world, PreviewStore* rx, lmp::ClientCore* core, long now)
{
	for (int i = 0; i < world.count; i++)
	{
		BoxState* box = &world.boxes[i];
		if (box.id == world.self_id) continue;
		Remote* r = self.find(box.id, true);
		if (!r) continue;
		ulong session = core ? core.session_of(box.id) : 0;
		Position old_target = r.predicted ? replay(r.base, r.coverage, rx, r.session) : r.base;
		if (session != r.session)
		{
			// Never blend across session incarnations.
			r.session = session;
			r.has_shown = false;
			r.offset = {};
		}
		if (rx && session) rx.on_checkpoint(session, (ulong)box.coverage, now);
		r.base = { box.x, box.y };
		r.coverage = box.coverage;
		if (r.predicted && r.has_shown)
		{
			Position new_target = replay(r.base, r.coverage, rx, r.session);
			float dx = old_target.x - new_target.x;
			float dy = old_target.y - new_target.y;
			float distance = math::sqrt(dx * dx + dy * dy);
			if (distance > 0.01f)
			{
				self.metrics.corrections++;
				self.metrics.correction_distance += distance;
				if (distance > shared::BOX_SIZE)
				{
					self.metrics.snaps++;
					r.offset = {};
				}
				else
				{
					Position current = r.offset_value(now);
					r.offset = { current.x + dx, current.y + dy };
					r.offset_start = now;
				}
			}
		}
	}
	// Players that left are forgotten.
	for (int i = 0; i < self.count; i++)
	{
		if (world.box_index(self.players[i].id) >= 0) continue;
		self.players[i] = self.players[--self.count];
		i--;
	}
}

fn Position Remote.offset_value(&self, long now)
{
	long elapsed = now - self.offset_start;
	if (elapsed >= SMOOTH_US) return {};
	float k = 1.0f - (float)elapsed / (float)SMOOTH_US;
	return { self.offset.x * k, self.offset.y * k };
}

// Which path a remote player's displayed motion comes from now: a direct peer route (a grant
// from that publisher that carried a preview recently), server-relayed previews (previews arrive
// but on no direct route), or only the server's snapshots (interpolation).
enum UpdatePath : char
{
	SERVER,
	RELAY,
	DIRECT,
}

fn String UpdatePath.label(self)
{
	switch (self)
	{
		case SERVER: return "server";
		case RELAY: return "relay";
		case DIRECT: return "direct";
	}
}

// Relay mode receives previews only from the server relay and the peer modes only on direct
// routes, so a recent preview's path follows from the mode. A grant from that publisher that
// carried a preview recently also counts as direct (in any mode).
fn UpdatePath RemoteView.path(&self, lmp::ClientCore* core, int id, long now, Mode mode = Mode.ADAPTIVE)
{
	Remote* r = self.find(id, false);
	if (!r || !r.session || !r.last_preview || now - r.last_preview >= ROUTE_IDLE_US) return UpdatePath.SERVER;
	if (core)
	{
		foreach (&g : core.grants)
		{
			if (g.used && g.publisher == r.session && g.subscriber == core.session && g.last_preview &&
				now - g.last_preview < ROUTE_IDLE_US) return UpdatePath.DIRECT;
		}
	}
	return mode == Mode.RELAY || mode == Mode.SERVER ? UpdatePath.RELAY : UpdatePath.DIRECT;
}

// Marks that a preview for this session arrived (route is active).
fn void RemoteView.on_preview(&self, lmp::ClientCore* core, ulong session, long now)
{
	int id = core.player_of(session);
	Remote* r = id ? self.find(id, false) : null;
	if (r) r.last_preview = now;
}

// The position to draw for a remote player now.
fn Position RemoteView.display(&self, BoxState* box, SnapshotHistory* history, PreviewStore* rx, Clock clock_now, long now)
{
	Remote* r = self.find(box.id, false);
	Position interpolated = self.latest_only ? (Position){ box.x, box.y } : history.sample(box, clock_now);
	if (!r) return interpolated;
	bool route = rx && r.session && r.last_preview && now - r.last_preview < ROUTE_IDLE_US;
	Position target;
	if (route)
	{
		if (!r.predicted)
		{
			r.predicted = true;
			r.blend_start = now;
			r.blend_from = r.has_shown ? r.shown : interpolated;
		}
		target = replay(r.base, r.coverage, rx, r.session);
		Position offset = r.offset_value(now);
		target = { target.x + offset.x, target.y + offset.y };
	}
	else
	{
		if (r.predicted)
		{
			// Route lost: blend back to ordinary interpolation.
			r.predicted = false;
			r.blend_start = now;
			r.blend_from = r.has_shown ? r.shown : interpolated;
			r.offset = {};
			self.metrics.fallbacks++;
		}
		target = interpolated;
	}
	if (r.has_shown && now - r.blend_start < SMOOTH_US)
	{
		float k = (float)(now - r.blend_start) / (float)SMOOTH_US;
		float dx = target.x - r.blend_from.x;
		float dy = target.y - r.blend_from.y;
		if (math::sqrt(dx * dx + dy * dy) <= shared::BOX_SIZE) target = { r.blend_from.x + dx * k, r.blend_from.y + dy * k };
	}
	r.shown = target;
	r.has_shown = true;
	return target;
}
