module lmp;

import std::core::mem;

// Receiver-side reconciliation. Confirmed state is derived only from server messages; previews
// are disposable. The application owns its state: it is told what happened through events and
// rebuilds `displayed = rebuild(confirmed, eligible pending)` from the pending table.

enum EventType : char
{
	PREVIEW,        // a fresh preview was stored and may be applied provisionally
	DELIVER,        // an authoritative event in server order (matched/changed say what it settled)
	REJECT,         // the server rejected an operation; drop its provisional effect
	EXPIRE,         // a preview's display lifetime ended without a decision (local only)
	DISCARD,        // a preview was dropped by revocation, route loss or suspension
	CHECKPOINT,     // coverage moved: operations at or below it are settled
	BASELINE,       // a complete baseline was installed
	GAP,            // the stream is suspended until a fresh baseline arrives
}

struct Event
{
	EventType type;
	ulong stream;
	OpId id;
	int element;    // COVERED element size when known: preview/expiry length or stream element
	ulong revision;
	Outcome outcome;
	bool matched;   // DELIVER/REJECT: a preview of this operation was pending
	bool changed;   // DELIVER: canonical bytes differ from the preview
	char[] payload; // valid for the duration of the callback only
	long lead;      // DELIVER: canonical arrival minus preview arrival, when matched
}

alias EventFn = fn void(void* context, Event* event);

struct Sink
{
	EventFn fun;
	void* context;
}

fn void Sink.emit(&self, Event* event)
{
	if (self.fun) self.fun(self.context, event);
}

// Per-publisher record of which sequences are settled: a contiguous prefix plus a bounded
// sparse window of early decisions. Previews at or below `through` are always dropped.
struct Coverage
{
	ulong session;
	ulong through;
	ulong window;      // bit i: sequence through + 1 + i is settled
	bool known;        // coverage was established by the server
	ulong suspended_at; // non-zero: previews ignored until through >= this sequence
}

fn bool Coverage.settled(&self, ulong sequence)
{
	if (sequence <= self.through) return true;
	ulong offset = sequence - self.through - 1;
	return offset < RESOLVED_WINDOW && (self.window >> offset) & 1;
}

// Marks a sequence settled. Returns false when it lies beyond the window (coverage ambiguous).
fn bool Coverage.settle(&self, ulong sequence)
{
	if (sequence <= self.through) return true;
	ulong offset = sequence - self.through - 1;
	if (offset >= RESOLVED_WINDOW) return false;
	self.window |= 1ul << offset;
	while (self.window & 1)
	{
		self.window >>= 1;
		self.through++;
	}
	if (self.suspended_at && self.through >= self.suspended_at) self.suspended_at = 0;
	return true;
}

fn void Coverage.cover(&self, ulong through)
{
	self.known = true;
	if (through <= self.through) return;
	ulong shift = through - self.through;
	self.window = shift >= 64 ? 0 : self.window >> shift;
	self.through = through;
	while (self.window & 1)
	{
		self.window >>= 1;
		self.through++;
	}
	if (self.suspended_at && self.through >= self.suspended_at) self.suspended_at = 0;
}

struct Pending
{
	OpId id;
	char[] payload;
	long arrived;
	long deadline;
	ulong grant;
	bool used;
}

struct Buffered
{
	ulong revision;
	Outcome outcome;
	OpId id;
	char[MAX_PAYLOAD] bytes;
	int length;
}

const int MAX_PUBLISHERS = 64;
const int GAP_BUFFER = 16;

struct Metrics
{
	long previews;
	long duplicates;
	long conflicts;
	long late;
	long refused;
	long out_of_window;
	long matched;
	long corrected;
	long rejected;
	long expired;
	long discarded;
	long gaps;
	long resurrect_blocked;
}

// Shared counter of preview bytes held by one client across all of its streams.
struct Budget
{
	long bytes;
	long limit;
}

// Receiver for one AUTHORITATIVE, SPECULATIVE or LATEST_STATE stream.
struct StreamRx
{
	ulong stream;
	Policy policy;
	bool ready;          // a baseline (or a fresh stream's empty baseline) is installed
	bool recovering;
	ulong revision;      // last applied canonical revision
	Pending[PENDING_PER_STREAM] pending;
	int pending_count;
	long pending_bytes;
	Coverage[MAX_PUBLISHERS] publishers;
	int publisher_count;
	OpId[EXPIRED_MEMORY] expired;
	int expired_next;
	Buffered* gap;       // GAP_BUFFER canonical events received ahead of a missing revision
	int gap_count;
	long expiry;         // current preview lifetime
	double lead_mean;
	double lead_dev;
	int lead_samples;
	Budget* budget;
	Sink sink;
	Metrics metrics;
}

fn void StreamRx.init(&self, ulong stream, Policy policy, long expiry, Budget* budget, Sink sink)
{
	*self = { .stream = stream, .policy = policy, .expiry = expiry, .budget = budget, .sink = sink };
}

fn void StreamRx.free(&self)
{
	for (int i = 0; i < PENDING_PER_STREAM; i++) if (self.pending[i].used) self.drop_slot(i);
	if (self.gap) mem::free(self.gap);
	self.gap = null;
}

fn Coverage* StreamRx.publisher(&self, ulong session, bool create)
{
	for (int i = 0; i < self.publisher_count; i++) if (self.publishers[i].session == session) return &self.publishers[i];
	if (!create || self.publisher_count == MAX_PUBLISHERS) return null;
	Coverage* c = &self.publishers[self.publisher_count++];
	*c = { .session = session };
	return c;
}

fn int StreamRx.find(&self, OpId id)
{
	if (!self.pending_count) return -1;
	for (int i = 0; i < PENDING_PER_STREAM; i++) if (self.pending[i].used && self.pending[i].id == id) return i;
	return -1;
}

fn void StreamRx.drop_slot(&self, int i)
{
	Pending* p = &self.pending[i];
	self.pending_bytes -= p.payload.len;
	if (self.budget) self.budget.bytes -= p.payload.len;
	if (p.payload.len) mem::free(p.payload.ptr);
	*p = {};
	self.pending_count--;
}

fn bool StreamRx.was_expired(&self, OpId id)
{
	foreach (e : self.expired) if (e == id) return true;
	return false;
}

fn void StreamRx.forget_expired(&self, OpId id)
{
	foreach (&e : self.expired) if (*e == id) *e = {};
}

// Server-side session departure or a revocation: coverage for the publisher becomes unknown and
// its provisional effects are discarded.
fn void StreamRx.discard_publisher(&self, ulong session)
{
	for (int i = 0; i < PENDING_PER_STREAM; i++)
	{
		Pending* p = &self.pending[i];
		if (!p.used || p.id.session != session) continue;
		Event e = { .type = EventType.DISCARD, .stream = self.stream, .id = p.id, .payload = p.payload };
		self.drop_slot(i);
		self.metrics.discarded++;
		self.sink.emit(&e);
	}
}

// A preview from an authorized route. Returns true when it was stored.
fn bool StreamRx.on_preview(&self, OpId id, char[] payload, ulong grant, long now)
{
	self.metrics.previews++;
	if (!self.ready || self.recovering || !self.policy.previews() || !id.valid()) return false;
	Coverage* c = self.publisher(id.session, false);
	if (!c || !c.known || c.suspended_at)
	{
		self.metrics.refused++;
		return false;
	}
	if (c.settled(id.sequence))
	{
		self.metrics.late++;
		return false;
	}
	if (id.sequence - c.through > RESOLVED_WINDOW)
	{
		// An invented or far-future sequence cannot occupy state or move any watermark.
		self.metrics.out_of_window++;
		return false;
	}
	int existing = self.find(id);
	if (existing >= 0)
	{
		Pending* p = &self.pending[existing];
		if (p.payload.len == payload.len && (!payload.len || mem::equals(p.payload.ptr, payload.ptr, payload.len)))
		{
			self.metrics.duplicates++; // never extends the original deadline
		}
		else
		{
			self.metrics.conflicts++;  // suppress the conflicting copy and await the server
		}
		return false;
	}
	if (self.was_expired(id))
	{
		self.metrics.resurrect_blocked++;
		return false;
	}
	if (self.policy == Policy.LATEST_STATE)
	{
		// The newest complete value supersedes older pending values of the same publisher.
		for (int i = 0; i < PENDING_PER_STREAM; i++)
		{
			Pending* p = &self.pending[i];
			if (!p.used || p.id.session != id.session) continue;
			if (p.id.sequence > id.sequence) return false;
			Event e = { .type = EventType.DISCARD, .stream = self.stream, .id = p.id, .payload = p.payload };
			self.drop_slot(i);
			self.sink.emit(&e);
		}
	}
	if (self.pending_count >= PENDING_PER_STREAM || self.pending_bytes + payload.len > PENDING_BYTES_PER_STREAM ||
		(self.budget && self.budget.limit && self.budget.bytes + payload.len > self.budget.limit))
	{
		self.metrics.refused++;
		return false;
	}
	int slot = -1;
	for (int i = 0; i < PENDING_PER_STREAM; i++)
	{
		if (!self.pending[i].used)
		{
			slot = i;
			break;
		}
	}
	Pending* p = &self.pending[slot];
	*p = { .id = id, .arrived = now, .deadline = now + self.expiry, .grant = grant, .used = true };
	if (payload.len)
	{
		char* copy = mem::malloc(payload.len);
		mem::copy(copy, payload.ptr, payload.len);
		p.payload = copy[:payload.len];
	}
	self.pending_count++;
	self.pending_bytes += payload.len;
	if (self.budget) self.budget.bytes += payload.len;
	Event e = { .type = EventType.PREVIEW, .stream = self.stream, .id = id, .payload = p.payload };
	self.sink.emit(&e);
	return true;
}

fn void StreamRx.learn_lead(&self, long lead)
{
	if (lead < 0) return;
	double sample = (double)lead;
	if (!self.lead_samples)
	{
		self.lead_mean = sample;
		self.lead_dev = sample / 2;
	}
	else
	{
		double error = sample - self.lead_mean;
		self.lead_mean += 0.125 * error;
		self.lead_dev += 0.25 * ((error < 0 ? -error : error) - self.lead_dev);
	}
	self.lead_samples++;
	// After eight matches: smoothed preview-to-confirmation mean plus four deviations, clamped.
	if (self.lead_samples >= 8)
	{
		long adaptive = (long)(self.lead_mean + 4 * self.lead_dev);
		if (adaptive < self.expiry_floor()) adaptive = self.expiry_floor();
		if (adaptive > 5 * SEC) adaptive = 5 * SEC;
		self.expiry = adaptive;
	}
}

fn long StreamRx.expiry_floor(&self) => 250 * MS;

// An authoritative event in revision order (DELIVER semantics). Canonical bytes are complete, so
// it applies even when its preview was never seen.
fn void StreamRx.on_canonical(&self, ulong revision, Outcome outcome, OpId id, char[] payload, long now)
{
	if (self.recovering)
	{
		self.buffer(revision, outcome, id, payload);
		return;
	}
	if (revision <= self.revision) return;
	if (self.policy != Policy.LATEST_STATE && revision != self.revision + 1)
	{
		self.buffer(revision, outcome, id, payload);
		return;
	}
	self.apply(revision, outcome, id, payload, now);
	self.drain_gap(now);
}

fn void StreamRx.apply(&self, ulong revision, Outcome outcome, OpId id, char[] payload, long now)
{
	self.revision = revision;
	Event e = { .type = EventType.DELIVER, .stream = self.stream, .id = id, .revision = revision, .outcome = outcome,
		.payload = payload };
	int slot = self.find(id);
	if (slot >= 0)
	{
		Pending* p = &self.pending[slot];
		e.matched = true;
		e.changed = p.payload.len != payload.len || (payload.len && !mem::equals(p.payload.ptr, payload.ptr, payload.len));
		e.lead = now - p.arrived;
		self.learn_lead(e.lead);
		self.drop_slot(slot);
		if (e.changed)
		{
			self.metrics.corrected++;
		}
		else
		{
			self.metrics.matched++;
		}
	}
	if (self.was_expired(id)) self.forget_expired(id);
	Coverage* c = self.publisher(id.session, true);
	if (c)
	{
		if (self.policy == Policy.LATEST_STATE)
		{
			// A canonical replacement covers every older value of the publisher.
			c.known = true;
			c.cover(id.sequence);
			for (int i = 0; i < PENDING_PER_STREAM; i++)
			{
				Pending* p = &self.pending[i];
				if (p.used && p.id.session == id.session && p.id.sequence <= id.sequence) self.drop_slot(i);
			}
		}
		else if (!c.settle(id.sequence))
		{
			self.request_recovery();
		}
	}
	self.sink.emit(&e);
}

fn void StreamRx.on_reject(&self, OpId id, long now)
{
	Event e = { .type = EventType.REJECT, .stream = self.stream, .id = id, .outcome = Outcome.REJECTED };
	int slot = self.find(id);
	if (slot >= 0)
	{
		e.matched = true;
		e.payload = self.pending[slot].payload;
		self.metrics.rejected++;
		self.sink.emit(&e);
		self.drop_slot(slot);
	}
	else
	{
		self.sink.emit(&e);
	}
	if (self.was_expired(id)) self.forget_expired(id);
	Coverage* c = self.publisher(id.session, true);
	if (c && !c.settle(id.sequence)) self.request_recovery();
}

// Server-provided coverage for a publisher (on joining a stream, or inside a baseline).
fn void StreamRx.on_coverage(&self, ulong session, ulong through)
{
	Coverage* c = self.publisher(session, true);
	if (!c) return;
	c.cover(through);
	for (int i = 0; i < PENDING_PER_STREAM; i++)
	{
		Pending* p = &self.pending[i];
		if (!p.used || p.id.session != session || p.id.sequence > c.through) continue;
		Event e = { .type = EventType.DISCARD, .stream = self.stream, .id = p.id, .payload = p.payload };
		self.drop_slot(i);
		self.sink.emit(&e);
	}
}

fn void StreamRx.buffer(&self, ulong revision, Outcome outcome, OpId id, char[] payload)
{
	if (!self.gap) self.gap = mem::new_array(Buffered, GAP_BUFFER).ptr;
	for (int i = 0; i < self.gap_count; i++) if (self.gap[i].revision == revision) return;
	if (self.gap_count == GAP_BUFFER || payload.len > MAX_PAYLOAD)
	{
		// Overflow: restart baseline acquisition rather than grow without bound.
		self.gap_count = 0;
		self.request_recovery();
		return;
	}
	Buffered* b = &self.gap[self.gap_count++];
	b.revision = revision;
	b.outcome = outcome;
	b.id = id;
	b.length = (int)payload.len;
	if (payload.len) b.bytes[:payload.len] = payload[..];
	if (!self.recovering)
	{
		self.metrics.gaps++;
		self.request_recovery();
	}
}

fn void StreamRx.request_recovery(&self)
{
	if (self.recovering) return;
	self.recovering = true;
	Event e = { .type = EventType.GAP, .stream = self.stream, .revision = self.revision };
	self.sink.emit(&e);
}

fn void StreamRx.drain_gap(&self, long now)
{
	bool progress = true;
	while (progress && self.gap_count)
	{
		progress = false;
		for (int i = 0; i < self.gap_count; i++)
		{
			Buffered* b = &self.gap[i];
			if (b.revision <= self.revision)
			{
				self.gap[i] = self.gap[--self.gap_count];
				progress = true;
				break;
			}
			if (b.revision == self.revision + 1)
			{
				Buffered copy = *b;
				self.gap[i] = self.gap[--self.gap_count];
				self.apply(copy.revision, copy.outcome, copy.id, copy.bytes[:copy.length], now);
				progress = true;
				break;
			}
		}
	}
}

// Installs a complete baseline atomically: the application has already replaced its confirmed
// state; here coverage is applied, covered previews are removed and newer buffered canonical
// records are processed. Previews resume only after coverage is known.
fn void StreamRx.install_baseline(&self, ulong revision, ulong[] sessions, ulong[] through, long now)
{
	self.revision = revision;
	for (int i = 0; i < sessions.len; i++) self.on_coverage(sessions[i], through[i]);
	self.recovering = false;
	self.ready = true;
	Event e = { .type = EventType.BASELINE, .stream = self.stream, .revision = revision };
	self.sink.emit(&e);
	self.drain_gap(now);
}

// Display deadlines: an expired preview is removed and its publisher suspended until the server
// settles the expired sequence. Only an explicit decision or a covering baseline resolves it.
fn void StreamRx.service(&self, long now)
{
	if (!self.pending_count) return;
	for (int i = 0; i < PENDING_PER_STREAM; i++)
	{
		Pending* p = &self.pending[i];
		if (!p.used || p.deadline > now) continue;
		OpId id = p.id;
		Event e = { .type = EventType.EXPIRE, .stream = self.stream, .id = id, .payload = p.payload };
		self.drop_slot(i);
		self.metrics.expired++;
		self.expired[self.expired_next] = id;
		self.expired_next = (self.expired_next + 1) % EXPIRED_MEMORY;
		self.sink.emit(&e);
		Coverage* c = self.publisher(id.session, false);
		if (c && (!c.suspended_at || id.sequence > c.suspended_at)) c.suspended_at = id.sequence;
		// Clear the suspended publisher's other previews.
		for (int j = 0; j < PENDING_PER_STREAM; j++)
		{
			Pending* q = &self.pending[j];
			if (!q.used || q.id.session != id.session) continue;
			Event d = { .type = EventType.DISCARD, .stream = self.stream, .id = q.id, .payload = q.payload };
			self.drop_slot(j);
			self.metrics.discarded++;
			self.sink.emit(&d);
		}
	}
}

// Pending operations in display order: local arrival order with identity as the tie-break.
// Fills `out` with slot indices and returns how many.
fn int StreamRx.pending_order(&self, int[] out)
{
	int n;
	for (int i = 0; i < PENDING_PER_STREAM && n < out.len; i++) if (self.pending[i].used) out[n++] = i;
	for (int i = 1; i < n; i++)
	{
		int key = out[i];
		int j = i - 1;
		while (j >= 0 && pending_after(&self.pending[out[j]], &self.pending[key]))
		{
			out[j + 1] = out[j];
			j--;
		}
		out[j + 1] = key;
	}
	return n;
}

fn bool pending_after(Pending* a, Pending* b)
{
	if (a.arrived != b.arrived) return a.arrived > b.arrived;
	if (a.id.session != b.id.session) return a.id.session > b.id.session;
	return a.id.sequence > b.id.sequence;
}
