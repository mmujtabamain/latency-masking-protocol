module lmp;

import std::core::mem;

// Receiver for a COVERED stream. There is no decision per operation: a checkpoint's coverage c
// settles every sequence at or below c whatever the server did with it (applied, skipped or
// discarded). Previews are small fixed-size operations, often delivered in redundant batches;
// the receiver stores each unique sequence above coverage once so that the application can
// replay the contiguous run on top of its latest checkpoint.

const int COVERED_RING = 256;
const int COVERED_ELEMENT = 127;

struct CoveredOp
{
	ulong sequence;
	char[COVERED_ELEMENT] bytes;
	char length;
	long arrived;
	long deadline;
}

struct CoveredPublisher
{
	ulong session;
	ulong coverage;
	bool known;           // a checkpoint established coverage for this publisher
	bool suspended;       // no checkpoint within the expiry window
	long last_checkpoint;
	CoveredOp[COVERED_RING] ring; // indexed by sequence % COVERED_RING
	ulong newest;
	long last_relayed;    // when the server last relayed one of its actions (direct relay mode)
	// Usefulness, as seen by this receiver: settled operations, those previewed before their
	// checkpoint, and the summed lead (checkpoint arrival minus preview arrival).
	long eligible;
	long useful;
	long lead_sum;
}

struct CoveredMetrics
{
	long batches;
	long fresh;
	long duplicates;
	long late;
	long out_of_window;
	long expired;
	long suspended;
	long refused;
	long lead_sum;
	long lead_count;
	long[COVERED_RING] lead_samples;
	long[COVERED_RING] lead_at;
	int lead_next;
}

struct CoveredRx
{
	ulong stream;
	int element;        // expected fixed element size, or 0 when the profile accepts any size
	long expiry;
	CoveredPublisher*[MAX_PUBLISHERS] publishers;
	int publisher_count;
	Sink sink;
	CoveredMetrics metrics;
	bool direct;          // direct-preview profile: no baseline; accept previews before first coverage
}

fn void CoveredRx.init(&self, ulong stream, long expiry, Sink sink, int element = 0)
{
	*self = { .stream = stream, .element = element, .expiry = expiry, .sink = sink };
}

fn void CoveredRx.free(&self)
{
	for (int i = 0; i < self.publisher_count; i++) mem::free(self.publishers[i]);
	self.publisher_count = 0;
}

fn void CoveredRx.clear(&self)
{
	self.free();
}

fn CoveredPublisher* CoveredRx.publisher(&self, ulong session, bool create)
{
	for (int i = 0; i < self.publisher_count; i++) if (self.publishers[i].session == session) return self.publishers[i];
	if (!create || self.publisher_count == MAX_PUBLISHERS) return null;
	CoveredPublisher* p = mem::new(CoveredPublisher);
	p.session = session;
	self.publishers[self.publisher_count++] = p;
	return p;
}

fn void CoveredRx.remove(&self, ulong session)
{
	for (int i = 0; i < self.publisher_count; i++)
	{
		if (self.publishers[i].session != session) continue;
		mem::free(self.publishers[i]);
		self.publishers[i] = self.publishers[--self.publisher_count];
		return;
	}
}

// A redundant batch: `count` elements of `element` bytes for sequences newest - count + 1 .. newest.
// Returns the number of new sequences stored.
fn int CoveredRx.on_batch(&self, ulong session, ulong newest, int element, char[] payload, long now)
{
	self.metrics.batches++;
	if (element <= 0 || element > COVERED_ELEMENT || payload.len % element != 0 || !payload.len) return 0;
	if (self.element && element != self.element)
	{
		self.metrics.refused++;
		return 0;
	}
	ulong count = (ulong)payload.len / (ulong)element;
	if (newest < count) return 0;
	CoveredPublisher* p = self.publisher(session, false);
	if (!p && self.direct) p = self.publisher(session, true);
	// Direct-preview accepts previews before the first checkpoint and does not suspend a
	// publisher when checkpoints are sparse or delayed by the server (idle gaps, simulated
	// processing delay): the display layer owns preview deadlines. The full profile keeps its
	// checkpoint-gated suspension.
	if (!p || (!p.known && !self.direct) || (!self.direct && p.suspended))
	{
		self.metrics.refused++;
		return 0;
	}
	int fresh;
	for (ulong i = 0; i < count; i++)
	{
		ulong sequence = newest - count + 1 + i;
		if (sequence <= p.coverage)
		{
			self.metrics.late++;
			continue;
		}
		if (sequence - p.coverage > COVERED_RING)
		{
			self.metrics.out_of_window++;
			continue;
		}
		CoveredOp* op = &p.ring[sequence % COVERED_RING];
		if (op.sequence == sequence)
		{
			self.metrics.duplicates++;
			continue;
		}
		*op = { .sequence = sequence, .length = (char)element, .arrived = now, .deadline = now + self.expiry };
		op.bytes[:element] = payload[(usz)i * (usz)element:element];
		if (sequence > p.newest) p.newest = sequence;
		fresh++;
		self.metrics.fresh++;
		Event e = { .type = EventType.PREVIEW, .stream = self.stream, .element = element,
			.id = { session, self.stream, sequence }, .payload = op.bytes[:element] };
		self.sink.emit(&e);
	}
	return fresh;
}

// A checkpoint for one publisher: replace the base, discard every stored operation at or below
// the coverage, keep the rest for replay. Coverage never moves backwards.
fn void CoveredRx.on_checkpoint(&self, ulong session, ulong coverage, long now)
{
	CoveredPublisher* p = self.publisher(session, true);
	if (!p) return;
	if ((p.known || self.direct) && coverage > p.coverage && coverage - p.coverage <= COVERED_RING)
	{
		for (ulong sequence = p.coverage + 1; sequence <= coverage; sequence++)
		{
			p.eligible++;
			CoveredOp* op = &p.ring[sequence % COVERED_RING];
			if (op.sequence == sequence && op.length && now > op.arrived)
			{
				long lead = now - op.arrived;
				p.useful++;
				p.lead_sum += lead;
				self.metrics.lead_sum += lead;
				int slot = self.metrics.lead_next % COVERED_RING;
				self.metrics.lead_samples[slot] = lead;
				self.metrics.lead_at[slot] = now;
				self.metrics.lead_next++;
				self.metrics.lead_count++;
			}
		}
	}
	p.known = true;
	p.last_checkpoint = now;
	if (p.suspended)
	{
		p.suspended = false;
	}
	if (coverage < p.coverage) return;
	p.coverage = coverage;
	Event e = { .type = EventType.CHECKPOINT, .stream = self.stream, .element = self.element,
		.id = { session, self.stream, coverage } };
	self.sink.emit(&e);
}

// The operation stored for a sequence above coverage, or an empty slice when it is missing.
fn char[] CoveredRx.get(&self, ulong session, ulong sequence)
{
	CoveredPublisher* p = self.publisher(session, false);
	if (!p || p.suspended || sequence <= p.coverage) return {};
	CoveredOp* op = &p.ring[sequence % COVERED_RING];
	if (op.sequence != sequence || !op.length) return {};
	return op.bytes[:op.length];
}

// Length of the contiguous run of stored sequences directly above coverage.
fn ulong CoveredRx.contiguous(&self, ulong session)
{
	CoveredPublisher* p = self.publisher(session, false);
	if (!p || p.suspended) return 0;
	ulong n;
	while (n < COVERED_RING)
	{
		ulong sequence = p.coverage + 1 + n;
		CoveredOp* op = &p.ring[sequence % COVERED_RING];
		if (op.sequence != sequence || !op.length) break;
		n++;
	}
	return n;
}

fn ulong CoveredRx.coverage(&self, ulong session)
{
	CoveredPublisher* p = self.publisher(session, false);
	return p ? p.coverage : 0;
}

fn long CoveredRx.recent_lead(&self, long now)
{
	long sum;
	int count;
	int n = self.metrics.lead_count < COVERED_RING ? (int)self.metrics.lead_count : COVERED_RING;
	for (int i = 0; i < n; i++)
	{
		if (now - self.metrics.lead_at[i] >= SEC) continue;
		sum += self.metrics.lead_samples[i];
		count++;
	}
	return count ? sum / count : -1;
}

fn long CoveredRx.last_relayed(&self, ulong session)
{
	CoveredPublisher* p = self.publisher(session, false);
	return p ? p.last_relayed : 0;
}

// Drops every stored preview of a publisher (route loss or revocation); checkpoints continue.
fn void CoveredRx.discard(&self, ulong session)
{
	CoveredPublisher* p = self.publisher(session, false);
	if (!p) return;
	foreach (&op : p.ring) *op = {};
	p.newest = p.coverage;
	Event e = { .type = EventType.DISCARD, .stream = self.stream, .element = self.element,
		.id = { session, self.stream, 0 } };
	self.sink.emit(&e);
}

// Expiry: stored operations past their deadline are dropped. In the full profile,
// without a checkpoint for the whole expiry window, the publisher's previews are suspended
// until the next checkpoint arrives. Direct preview never suspends on sparse checkpoints.
fn void CoveredRx.service(&self, long now)
{
	for (int i = 0; i < self.publisher_count; i++)
	{
		CoveredPublisher* p = self.publishers[i];
		if (!p.known && !self.direct) continue;
		bool any_expired;
		foreach (&op : p.ring)
		{
			if (!op.length || op.sequence <= p.coverage || op.deadline > now) continue;
			Event e = { .type = EventType.EXPIRE, .stream = self.stream, .element = op.length,
				.id = { p.session, self.stream, op.sequence } };
			*op = {};
			self.metrics.expired++;
			any_expired = true;
			self.sink.emit(&e);
		}
		if (!self.direct && p.known && !p.suspended && now - p.last_checkpoint > self.expiry)
		{
			p.suspended = true;
			self.metrics.suspended++;
			foreach (&op : p.ring) *op = {};
			Event e = { .type = EventType.DISCARD, .stream = self.stream, .element = self.element,
				.id = { p.session, self.stream, 0 } };
			self.sink.emit(&e);
		}
		(void)any_expired;
	}
}
