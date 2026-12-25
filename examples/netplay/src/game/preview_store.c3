module game;

import lmp;
import std::core::mem;

// Consumer-owned reconciliation state for the netplay movement element stream. The core only
// validates previews and keeps coverage watermarks; this store keeps the unique pending direction
// codes above coverage so the renderer can replay the contiguous run on top of the latest
// authoritative snapshot.

const int PREVIEW_RING = 256;
const int PREVIEW_ELEMENT = 1; // one direction code per input sequence
const long PREVIEW_TTL = 4 * lmp::SEC + 500 * lmp::MS;

struct PreviewEntry
{
	ulong sequence;
	char[PREVIEW_ELEMENT] bytes;
	long arrived;
}

struct PreviewPublisher
{
	ulong session;
	ulong coverage;
	ulong newest;
	PreviewEntry[PREVIEW_RING] ring; // indexed by sequence % PREVIEW_RING
}

struct PreviewMetrics
{
	long previews; // fresh pending elements stored
	long duplicates;
	long late;
	long out_of_window;
	long expired;
}

struct PreviewStore
{
	ulong stream;
	PreviewPublisher*[lmp::MAX_PUBLISHERS] publishers;
	int publisher_count;
	PreviewMetrics metrics;
}

fn void PreviewStore.init(&self, ulong stream)
{
	*self = { .stream = stream };
}

fn void PreviewStore.free(&self)
{
	for (int i = 0; i < self.publisher_count; i++) mem::free(self.publishers[i]);
	self.publisher_count = 0;
}

fn PreviewPublisher* PreviewStore.publisher(&self, ulong session, bool create)
{
	for (int i = 0; i < self.publisher_count; i++) if (self.publishers[i].session == session) return self.publishers[i];
	if (!create || self.publisher_count == lmp::MAX_PUBLISHERS) return null;
	PreviewPublisher* p = mem::new(PreviewPublisher);
	*p = { .session = session };
	self.publishers[self.publisher_count++] = p;
	return p;
}

// A fresh preview element from the core (already validated, late-filtered and de-duplicated by
// the core's receiver; the store keeps its own watermark check for snapshots that advanced
// coverage ahead of the last COVERAGE message and guards its ring).
fn bool PreviewStore.on_preview(&self, ulong session, ulong sequence, char[] payload, long now = 0)
{
	if (!sequence || payload.len != PREVIEW_ELEMENT)
	{
		self.metrics.out_of_window++;
		return false;
	}
	PreviewPublisher* p = self.publisher(session, true);
	if (!p)
	{
		self.metrics.out_of_window++;
		return false;
	}
	if (sequence <= p.coverage)
	{
		self.metrics.late++;
		return false;
	}
	if (sequence - p.coverage > PREVIEW_RING)
	{
		self.metrics.out_of_window++;
		return false;
	}
	PreviewEntry* op = &p.ring[sequence % PREVIEW_RING];
	if (op.sequence == sequence)
	{
		self.metrics.duplicates++;
		return false;
	}
	*op = { .sequence = sequence, .arrived = now };
	op.bytes[:PREVIEW_ELEMENT] = payload[..];
	if (sequence > p.newest) p.newest = sequence;
	self.metrics.previews++;
	return true;
}

fn void PreviewStore.advance(&self, PreviewPublisher* p, ulong coverage)
{
	if (coverage <= p.coverage) return;
	p.coverage = coverage;
	if (p.newest < p.coverage) p.newest = p.coverage;
}

// Authoritative snapshot coverage for one publisher: settle every sequence at or below it and
// drop those pending elements, keeping later ones for replay.
fn void PreviewStore.on_checkpoint(&self, ulong session, ulong coverage, long now = 0)
{
	PreviewPublisher* p = self.publisher(session, true);
	if (!p) return;
	self.advance(p, coverage);
	(void)now;
}

// COVERAGE event from the core: same monotonic watermark and clearing.
fn void PreviewStore.on_coverage(&self, ulong session, ulong coverage)
{
	PreviewPublisher* p = self.publisher(session, true);
	if (!p) return;
	self.advance(p, coverage);
}

// The pending element stored for a sequence above coverage, or an empty slice when it is missing.
fn char[] PreviewStore.get(&self, ulong session, ulong sequence)
{
	PreviewPublisher* p = self.publisher(session, false);
	if (!p || sequence <= p.coverage) return {};
	PreviewEntry* op = &p.ring[sequence % PREVIEW_RING];
	if (op.sequence != sequence) return {};
	return op.bytes[..];
}

// Length of the pending contiguous run directly above coverage.
fn ulong PreviewStore.contiguous(&self, ulong session)
{
	PreviewPublisher* p = self.publisher(session, false);
	if (!p) return 0;
	ulong n;
	while (n < PREVIEW_RING)
	{
		ulong sequence = p.coverage + 1 + n;
		PreviewEntry* op = &p.ring[sequence % PREVIEW_RING];
		if (op.sequence != sequence) break;
		n++;
	}
	return n;
}

// COVERAGE and snapshots travel on different channels, so the core's coverage watermark can
// advance before the authoritative snapshot carrying the matching base position arrives. The
// ring keeps settled previews until their slots are overwritten so replay from the snapshot's
// older coverage remains exact during that window.
fn char[] PreviewStore.get_after(&self, ulong session, ulong sequence)
{
	PreviewPublisher* p = self.publisher(session, false);
	if (!p) return {};
	PreviewEntry* op = &p.ring[sequence % PREVIEW_RING];
	if (op.sequence != sequence) return {};
	return op.bytes[..];
}

fn ulong PreviewStore.contiguous_after(&self, ulong session, ulong coverage)
{
	PreviewPublisher* p = self.publisher(session, false);
	if (!p) return 0;
	ulong n;
	while (n < PREVIEW_RING)
	{
		ulong sequence = coverage + 1 + n;
		PreviewEntry* op = &p.ring[sequence % PREVIEW_RING];
		if (op.sequence != sequence) break;
		n++;
	}
	return n;
}

fn ulong PreviewStore.coverage(&self, ulong session)
{
	PreviewPublisher* p = self.publisher(session, false);
	return p ? p.coverage : 0;
}

// Drops pending previews of a publisher (route loss, revocation or a discarded route); coverage
// stays monotonic so stale previews remain filtered. Already-covered elements stay in the ring
// until overwritten so replay from an older snapshot base remains exact.
fn void PreviewStore.discard(&self, ulong session)
{
	PreviewPublisher* p = self.publisher(session, false);
	if (!p) return;
	foreach (&op : p.ring)
	{
		if (op.sequence > p.coverage) *op = {};
	}
	p.newest = p.coverage;
}

// Pending elements older than the store's TTL are forgotten; authoritative coverage normally
// settles them long before this.
fn void PreviewStore.service(&self, long now)
{
	for (int i = 0; i < self.publisher_count; i++)
	{
		PreviewPublisher* p = self.publishers[i];
		foreach (&op : p.ring)
		{
			if (!op.sequence || op.sequence <= p.coverage) continue;
			if (now > op.arrived && now - op.arrived > PREVIEW_TTL)
			{
				*op = {};
				self.metrics.expired++;
			}
		}
	}
}
