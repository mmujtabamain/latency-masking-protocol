module lmp;

import std::core::mem;

// Element streams and consumer notifications. Core validation keeps only a coverage watermark
// per (publisher, stream) plus a bounded arrival-timestamp window used for duplicate suppression
// and lead diagnostics. It never stores preview elements, deadlines, settlement state or
// rollback state: reconciliation belongs to the consumer.

enum EventType : char
{
	PREVIEW,  // a fresh, validated element preview
	VERDICT,  // server verified a submission: accepted with digest, or rejected
	COVERAGE, // coverage watermark for a publisher on a stream
	DISCARD,  // drop provisional consumer state for a publisher on a stream
	GRANT,    // a route was granted or transferred
	REVOKE,   // a route was revoked
}

struct Event
{
	EventType type;
	ulong stream;
	OpId id; // publisher session, stream and sequence (GRANT/REVOKE: publisher in id.session)
	ulong subscriber; // GRANT/REVOKE: subscriber session
	ulong grant; // GRANT/REVOKE: grant id
	ulong group; // GRANT/REVOKE: group
	int reason; // REVOKE reason
	int element; // payload length, or the stream's fixed element size for coverage/discard
	bool accepted; // VERDICT
	bool transfer; // GRANT: transferred from an older grant
	char[] payload; // PREVIEW element bytes or VERDICT digest (empty when rejected); callback lifetime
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

// Bounded arrival-timestamp window. Only timing diagnostics and duplicate suppression live here;
// elements themselves are delivered to the consumer and forgotten.
const int LEAD_WINDOW = 256;
const int LEAD_RING   = 256;

struct ElementPublisher
{
	ulong session;
	ulong coverage; // everything at or below this sequence is covered
	ulong newest; // newest preview sequence accepted (diagnostics)
	long last_relayed; // last relayed preview arrival time
	ulong[LEAD_WINDOW] arrived_seq;
	long[LEAD_WINDOW] arrived;
	// Usefulness, as seen by this receiver: settled sequences, those previewed before coverage,
	// and the summed lead (coverage arrival minus preview arrival).
	long eligible;
	long useful;
	long lead_sum;
}

struct ElementMetrics
{
	long previews;
	long duplicates;
	long late;
	long out_of_window;
	long refused;
	long coverage_updates;
	long lead_sum;
	long lead_count;
}

// Receiver state for one element stream. Shared by the full discovery profile and the
// direct-preview profile.
struct ElementRx
{
	ulong stream;
	int element; // fixed element size, or 0 when the stream accepts variable lengths
	int payload_bound;
	ElementPublisher*[MAX_PUBLISHERS] publishers;
	int publisher_count;
	Sink sink;
	ElementMetrics metrics;
	long[LEAD_RING] lead_samples;
	long[LEAD_RING] lead_at;
	int lead_next;
	long lead_count;
}

fn void ElementRx.init(&self, ulong stream, int element, int payload_bound, Sink sink)
{
	*self = { .stream = stream, .element = element, .payload_bound = payload_bound, .sink = sink };
}

fn void ElementRx.free(&self)
{
	for (int i = 0; i < self.publisher_count; i++) mem::free(self.publishers[i]);
	self.publisher_count = 0;
}

fn ElementPublisher* ElementRx.publisher(&self, ulong session, bool create)
{
	for (int i = 0; i < self.publisher_count; i++) if (self.publishers[i].session == session) return self.publishers[i];
	if (!create || self.publisher_count == MAX_PUBLISHERS) return null;
	ElementPublisher* p = mem::new(ElementPublisher);
	p.session = session;
	self.publishers[self.publisher_count++] = p;
	return p;
}

fn void ElementRx.remove(&self, ulong session)
{
	for (int i = 0; i < self.publisher_count; i++)
	{
		if (self.publishers[i].session != session) continue;
		mem::free(self.publishers[i]);
		self.publishers[i] = self.publishers[--self.publisher_count];
		return;
	}
}

fn bool ElementRx.valid_payload(&self, char[] payload)
{
	if (!payload.len || payload.len > (usz)self.payload_bound) return false;
	if (self.element && payload.len != (usz)self.element) return false;
	return true;
}

// A validated element preview. Sequences at or below coverage are late and dropped; sequences
// beyond the bounded window, duplicates and malformed sequences are dropped as validation.
fn bool ElementRx.on_element(&self, ulong session, ulong sequence, char[] payload, long now, bool relayed = false)
{
	self.metrics.previews++;
	if (!sequence || !self.valid_payload(payload))
	{
		self.metrics.refused++;
		return false;
	}
	ElementPublisher* p = self.publisher(session, true);
	if (!p)
	{
		self.metrics.refused++;
		return false;
	}
	if (sequence <= p.coverage)
	{
		self.metrics.late++;
		return false;
	}
	if (sequence - p.coverage > LEAD_WINDOW)
	{
		self.metrics.out_of_window++;
		return false;
	}
	int slot = (int)(sequence % LEAD_WINDOW);
	if (p.arrived_seq[slot] == sequence)
	{
		self.metrics.duplicates++;
		return false;
	}
	p.arrived_seq[slot] = sequence;
	p.arrived[slot] = now;
	if (sequence > p.newest) p.newest = sequence;
	if (relayed) p.last_relayed = now;
	Event e = {
		.type = EventType.PREVIEW,
		.stream = self.stream,
		.id = { session, self.stream, sequence },
		.element = (int)payload.len,
		.payload = payload
	};
	self.sink.emit(&e);
	return true;
}

// Coverage never moves backwards. Every sequence crossed is eligible; those whose preview arrived
// first are useful and contribute their lead to diagnostics for adaptive selection.
fn bool ElementRx.on_coverage(&self, ulong session, ulong through, long now)
{
	ElementPublisher* p = self.publisher(session, true);
	if (!p || through <= p.coverage) return false;
	ulong old  = p.coverage;
	ulong span = through - old;
	p.eligible += span > 0x7FFF_FFFF ? 0x7FFF_FFFF : (long)span;
	ulong count = span < LEAD_WINDOW ? span : LEAD_WINDOW;
	for (ulong offset = 1; offset <= count; offset++)
	{
		ulong sequence = old + offset;
		int slot       = (int)(sequence % LEAD_WINDOW);
		if (p.arrived_seq[slot] != sequence) continue;
		long lead = now - p.arrived[slot];
		p.arrived_seq[slot] = 0;
		if (lead < 0) continue;
		p.useful++;
		p.lead_sum += lead;
		self.metrics.lead_sum += lead;
		self.metrics.lead_count++;
		int at = self.lead_next % LEAD_RING;
		self.lead_samples[at] = lead;
		self.lead_at[at] = now;
		self.lead_next++;
		self.lead_count++;
	}
	p.coverage = through;
	self.metrics.coverage_updates++;
	Event e = {
		.type = EventType.COVERAGE,
		.stream = self.stream,
		.id = { session, self.stream, through },
		.element = self.element
	};
	self.sink.emit(&e);
	return true;
}

// Clears the diagnostic arrival window for a publisher and tells the consumer to discard its
// provisional effects. Coverage stays monotonic so late previews remain filtered after a route
// returns.
fn void ElementRx.discard(&self, ulong session)
{
	ElementPublisher* p = self.publisher(session, false);
	if (!p) return;
	foreach (&s : p.arrived_seq) *s = 0;
	foreach (&t : p.arrived) *t = 0;
	if (p.newest > p.coverage) p.newest = p.coverage;
	Event e = {
		.type = EventType.DISCARD,
		.stream = self.stream,
		.id = { session, self.stream, 0 },
		.element = self.element
	};
	self.sink.emit(&e);
}

// The session is gone: discard and free its record.
fn void ElementRx.forget(&self, ulong session)
{
	ElementPublisher* p = self.publisher(session, false);
	if (!p) return;
	self.discard(session);
	self.remove(session);
}

fn ulong ElementRx.coverage(&self, ulong session)
{
	ElementPublisher* p = self.publisher(session, false);
	return p ? p.coverage : 0;
}

fn long ElementRx.recent_lead(&self, long now)
{
	long sum;
	int count;
	int n = self.lead_count < LEAD_RING ? (int)self.lead_count : LEAD_RING;
	for (int i = 0; i < n; i++)
	{
		if (now - self.lead_at[i] >= SEC) continue;
		sum += self.lead_samples[i];
		count++;
	}
	return count ? sum / count : -1;
}