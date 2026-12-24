module lmp_ffi;

import lmp;
import std::core::mem;

// Flat C ABI over the core direct-preview profile. No full-discovery module is linked into this
// wrapper. Handles are opaque; every call validates pointers, lengths, enums and handle magic
// before touching the core. Core events are copied into C-owned queues here; there are no
// callbacks into the embedding runtime.

const int LMP_OK = 0;
const int LMP_INVALID_ARGUMENT = -1;
const int LMP_INVALID_HANDLE = -2;
const int LMP_INVALID_ENUM = -3;
const int LMP_TOO_LARGE = -4;
const int LMP_NOT_READY = -5;
const int LMP_UNAUTHORIZED = -6;
const int LMP_BACKPRESSURE = -7;
const int LMP_UNSUPPORTED = -8;
const int LMP_NOT_FOUND = -9;
const int LMP_BUFFER_TOO_SMALL = -10;
const int LMP_ABI_MISMATCH = -11;
const int LMP_INTERNAL = -12;

const uint FFI_CLIENT_MAGIC = 0x434C4D50;
const uint FFI_SERVER_MAGIC = 0x534C4D50;
const int FFI_EVENT_CAPACITY = 128;
const int FFI_EVENT_PAYLOAD = 256;
const int FFI_MAX_ROWS = 8192;

const int LMP_EVENT_META_WORDS = 12;
const int LMP_CLIENT_STATE_WORDS = 50;
const int LMP_SERVER_STATE_WORDS = 8;
const int LMP_SERVER_METRIC_WORDS = 14;
const int LMP_SESSION_WORDS = 14;
const int LMP_GRANT_WORDS = 7;
const int LMP_MEMBER_WORDS = 5;
const int LMP_GROUP_WORDS = 3;
const int LMP_MEASUREMENT_WORDS = 6;
const int LMP_PUBLISHER_WORDS = 4;
const int LMP_CLIENT_GRANT_WORDS = 6;
const int LMP_CLIENT_LINK_WORDS = 7;
const int LMP_STREAM_WORDS = 5;

// Must match lmp_config in lmp_abi.h (four int32 fields followed by int64 fields).
struct FfiConfig
{
	int outgoing_cap;
	int incoming_cap;
	int physical_cap;
	int probe_budget;
	long enter_saving;
	long probe_timeout;
	long probe_spacing;
	long stale_measurement;
	long lease;
	long lease_renew;
	long idle_demote;
	long expiry;
	long operation_expiry;
}

struct FfiEvent
{
	int type;
	int flags;
	ulong stream;
	ulong session;
	ulong sequence;
	ulong revision;
	int outcome;
	int matched;
	int changed;
	long lead;
	int payload_len;
	int element;
	char[FFI_EVENT_PAYLOAD] payload;
}

struct FfiClient
{
	uint magic;
	ClientCore core;
	FfiEvent[FFI_EVENT_CAPACITY] events;
	int event_head;
	int event_count;
	long events_dropped;
}

struct FfiServer
{
	uint magic;
	ServerCore core;
}

fn void ffi_on_event(void* context, Event* e)
{
	FfiClient* self = (FfiClient*)context;
	if (!self || self.magic != FFI_CLIENT_MAGIC) return;
	if (self.event_count >= FFI_EVENT_CAPACITY)
	{
		self.events_dropped++;
		return;
	}
	FfiEvent* f = &self.events[(self.event_head + self.event_count) % FFI_EVENT_CAPACITY];
	*f = {
		.type = (int)e.type.ordinal,
		.flags = 0,
		.stream = e.stream,
		.session = e.id.session,
		.sequence = e.id.sequence,
		.revision = e.revision,
		.outcome = (int)e.outcome.ordinal,
		.matched = e.matched ? 1 : 0,
		.changed = e.changed ? 1 : 0,
		.lead = e.lead,
		.element = e.element,
	};
	int length = (int)e.payload.len;
	if (length > FFI_EVENT_PAYLOAD) length = FFI_EVENT_PAYLOAD;
	for (int i = 0; i < length; i++) f.payload[i] = e.payload[i];
	f.payload_len = length;
	self.event_count++;
}

fn bool ffi_read_config(void* raw, Config* out)
{
	if (!raw) return false;
	FfiConfig* c = (FfiConfig*)raw;
	if (c.outgoing_cap < 0 || c.outgoing_cap > 255) return false;
	if (c.incoming_cap < 0 || c.incoming_cap > 255) return false;
	if (c.physical_cap < 0 || c.physical_cap > 255) return false;
	if (c.probe_budget < 0 || c.probe_budget > 255) return false;
	if (c.enter_saving < 0 || c.probe_timeout < 0 || c.probe_spacing < 0) return false;
	if (c.stale_measurement < 0 || c.lease <= 0 || c.lease_renew <= 0 || c.lease_renew >= c.lease) return false;
	if (c.idle_demote < 0 || c.expiry <= 0 || c.operation_expiry <= 0) return false;
	Config config = lmp::default_config();
	config.outgoing_cap = c.outgoing_cap;
	config.incoming_cap = c.incoming_cap;
	config.physical_cap = c.physical_cap;
	config.probe_budget = c.probe_budget;
	config.enter_saving = c.enter_saving;
	config.probe_timeout = c.probe_timeout;
	config.probe_spacing = c.probe_spacing;
	config.stale_measurement = c.stale_measurement;
	config.lease = c.lease;
	config.lease_renew = c.lease_renew;
	config.idle_demote = c.idle_demote;
	config.expiry_initial = c.expiry;
	config.expiry_min = c.expiry < config.expiry_min ? c.expiry : config.expiry_min;
	config.expiry_max = c.expiry > config.expiry_max ? c.expiry : config.expiry_max;
	config.operation_expiry = c.operation_expiry;
	config.direct_preview = true;
	*out = config;
	return true;
}

fn FfiClient* ffi_client(void* handle)
{
	if (!handle) return null;
	FfiClient* self = (FfiClient*)handle;
	if (self.magic != FFI_CLIENT_MAGIC) return null;
	return self;
}

fn FfiServer* ffi_server(void* handle)
{
	if (!handle) return null;
	FfiServer* self = (FfiServer*)handle;
	if (self.magic != FFI_SERVER_MAGIC) return null;
	return self;
}

fn int ffi_poll_out(Outbox* box, int* conn, int* channel, char* buffer, int capacity, int* out_length)
{
	if (!box || !conn || !channel || !out_length) return LMP_INVALID_ARGUMENT;
	if (capacity < 0) return LMP_INVALID_ARGUMENT;
	if (capacity > 0 && !buffer) return LMP_INVALID_ARGUMENT;
	if (!box.count)
	{
		*out_length = 0;
		return 0;
	}
	Out* o = &box.items[box.head];
	if (o.length > capacity)
	{
		*out_length = o.length;
		return LMP_BUFFER_TOO_SMALL;
	}
	for (int i = 0; i < o.length; i++) buffer[i] = o.bytes[i];
	*conn = o.conn;
	*channel = o.channel;
	*out_length = o.length;
	box.head = (box.head + 1) % box.capacity;
	box.count--;
	return 1;
}

fn int ffi_poll_out_client(FfiClient* self, int* conn, int* channel, char* buffer, int capacity, int* out_length)
{
	return ffi_poll_out(&self.core.outbox, conn, channel, buffer, capacity, out_length);
}

fn int ffi_poll_out_server(FfiServer* self, int* conn, int* channel, char* buffer, int capacity, int* out_length)
{
	return ffi_poll_out(&self.core.outbox, conn, channel, buffer, capacity, out_length);
}

fn int ffi_event(FfiClient* self, long* meta, int meta_words, char* payload, int capacity, int* out_length)
{
	if (!meta || meta_words < LMP_EVENT_META_WORDS || !out_length) return LMP_INVALID_ARGUMENT;
	if (capacity < 0) return LMP_INVALID_ARGUMENT;
	if (capacity > 0 && !payload) return LMP_INVALID_ARGUMENT;
	if (!self.event_count)
	{
		*out_length = 0;
		return 0;
	}
	FfiEvent* f = &self.events[self.event_head];
	if (f.payload_len > capacity)
	{
		*out_length = f.payload_len;
		return LMP_BUFFER_TOO_SMALL;
	}
	meta[0] = (long)f.type;
	meta[1] = (long)f.flags;
	meta[2] = (long)f.stream;
	meta[3] = (long)f.session;
	meta[4] = (long)f.sequence;
	meta[5] = (long)f.revision;
	meta[6] = (long)f.outcome;
	meta[7] = (long)f.matched;
	meta[8] = (long)f.changed;
	meta[9] = f.lead;
	meta[10] = (long)f.payload_len;
	meta[11] = (long)f.element;
	for (int i = 0; i < f.payload_len; i++) payload[i] = f.payload[i];
	*out_length = f.payload_len;
	self.event_head = (self.event_head + 1) % FFI_EVENT_CAPACITY;
	self.event_count--;
	return 1;
}

fn void ffi_fill_session(ServerCore* core, int slot, long* out)
{
	SessionRec* s = &core.sessions[slot];
	bool operations = core.direct_operations(slot);
	bool peers = s.hello && (s.mode & lmp::MODE_PEERS) != 0 && s.peer_port != 0;
	out[0] = (long)s.conn;
	out[1] = (long)s.player;
	out[2] = (long)s.id;
	out[3] = (long)(int)s.mode;
	out[4] = (long)s.peer_port;
	out[5] = s.hello ? 1 : 0;
	out[6] = operations ? 1 : 0;
	out[7] = peers ? 1 : 0;
	out[8] = s.rtt;
	out[9] = (long)s.outgoing_cap;
	out[10] = (long)s.incoming_cap;
	out[11] = (long)s.physical_cap;
	out[12] = s.operations_offered ? 1 : 0;
	out[13] = (long)core.direct_present(slot);
}

fn ClientStream* ffi_covered_stream(FfiClient* self, ulong stream)
{
	if (!stream) return null;
	ClientStream* s = self.core.stream(stream);
	if (!s || s.policy != Policy.COVERED || !s.covered) return null;
	return s;
}

// ---------------------------------------------------------------------------------------------
// Exported C ABI: globals and client.

fn int lmp_abi_version() @export("lmp_abi_version")
{
	return 2;
}

fn int lmp_client_create(void* raw_config, int mode, int peer_port, void** out) @export("lmp_client_create")
{
	if (!out) return LMP_INVALID_ARGUMENT;
	*out = null;
	if (mode < 0 || mode > 31 || (mode & ~31) != 0) return LMP_INVALID_ENUM;
	if (peer_port < 0 || peer_port > 65535) return LMP_INVALID_ARGUMENT;
	Config config;
	if (!ffi_read_config(raw_config, &config)) return LMP_INVALID_ARGUMENT;
	FfiClient* self = mem::new(FfiClient);
	*self = { .magic = FFI_CLIENT_MAGIC };
	self.core.init(config, (char)mode, (ushort)peer_port, { .context = self, .on_event = &ffi_on_event });
	*out = self;
	return LMP_OK;
}

fn void lmp_client_destroy(void* handle) @export("lmp_client_destroy")
{
	FfiClient* self = ffi_client(handle);
	if (!self) return;
	self.magic = 0;
	self.core.free();
	mem::free(self);
}

fn int lmp_client_start(void* handle) @export("lmp_client_start")
{
	FfiClient* self = ffi_client(handle);
	if (!self) return LMP_INVALID_HANDLE;
	self.core.start();
	return LMP_OK;
}

fn int lmp_client_set_mode(void* handle, int mode, int peer_port, long now) @export("lmp_client_set_mode")
{
	FfiClient* self = ffi_client(handle);
	if (!self) return LMP_INVALID_HANDLE;
	if (mode < 0 || mode > 31 || (mode & ~31) != 0) return LMP_INVALID_ENUM;
	if (peer_port < 0 || peer_port > 65535) return LMP_INVALID_ARGUMENT;
	self.core.direct_set_mode((char)mode, (ushort)peer_port, now);
	return LMP_OK;
}

fn int lmp_client_set_rtt(void* handle, long rtt, long now) @export("lmp_client_set_rtt")
{
	FfiClient* self = ffi_client(handle);
	if (!self) return LMP_INVALID_HANDLE;
	if (rtt < 0) return LMP_INVALID_ARGUMENT;
	self.core.set_server_rtt(rtt, now);
	return LMP_OK;
}

fn int lmp_client_service(void* handle, long now) @export("lmp_client_service")
{
	FfiClient* self = ffi_client(handle);
	if (!self) return LMP_INVALID_HANDLE;
	self.core.service(now);
	return LMP_OK;
}

fn int lmp_client_receive(void* handle, int conn, int channel, char* bytes, int length, long now) @export("lmp_client_receive")
{
	FfiClient* self = ffi_client(handle);
	if (!self) return LMP_INVALID_HANDLE;
	if (conn < 0) return LMP_INVALID_ARGUMENT;
	if (channel < 0 || channel >= lmp::CHANNELS) return LMP_INVALID_ENUM;
	if (length <= 0 || length > lmp::PACKET_CEILING || !bytes) return LMP_INVALID_ARGUMENT;
	self.core.on_receive(conn, channel, bytes[:length], now);
	return LMP_OK;
}

fn int lmp_client_peer_opened(void* handle, int link, ulong pair, uint ipv4, ushort port, long now) @export("lmp_client_peer_opened")
{
	FfiClient* self = ffi_client(handle);
	if (!self) return LMP_INVALID_HANDLE;
	if (link <= 0) return LMP_INVALID_ARGUMENT;
	self.core.direct_peer_opened(link, pair, ipv4, port, now);
	return LMP_OK;
}

fn int lmp_client_peer_closed(void* handle, int link, long now) @export("lmp_client_peer_closed")
{
	FfiClient* self = ffi_client(handle);
	if (!self) return LMP_INVALID_HANDLE;
	if (link <= 0) return LMP_INVALID_ARGUMENT;
	self.core.peer_lost(link, false);
	(void)now;
	return LMP_OK;
}

fn int lmp_client_next_dial(void* handle, ulong* pair, uint* ipv4, ushort* port, ulong* partner) @export("lmp_client_next_dial")
{
	FfiClient* self = ffi_client(handle);
	if (!self) return LMP_INVALID_HANDLE;
	if (!pair || !ipv4 || !port || !partner) return LMP_INVALID_ARGUMENT;
	Dial* dial = self.core.next_dial();
	if (!dial) return 0;
	*pair = dial.pair;
	*ipv4 = dial.ipv4;
	*port = dial.port;
	*partner = dial.partner;
	return 1;
}

fn int lmp_client_next_hangup(void* handle) @export("lmp_client_next_hangup")
{
	FfiClient* self = ffi_client(handle);
	if (!self) return LMP_INVALID_HANDLE;
	return self.core.next_hangup();
}

fn int lmp_client_poll_out(void* handle, int* conn, int* channel, char* buffer, int capacity, int* out_length) @export("lmp_client_poll_out")
{
	FfiClient* self = ffi_client(handle);
	if (!self) return LMP_INVALID_HANDLE;
	return ffi_poll_out_client(self, conn, channel, buffer, capacity, out_length);
}

fn int lmp_client_poll_event(void* handle, long* meta, int meta_words, char* payload, int capacity, int* out_length) @export("lmp_client_poll_event")
{
	FfiClient* self = ffi_client(handle);
	if (!self) return LMP_INVALID_HANDLE;
	return ffi_event(self, meta, meta_words, payload, capacity, out_length);
}

fn int lmp_client_state(void* handle, long* out, int words) @export("lmp_client_state")
{
	FfiClient* self = ffi_client(handle);
	if (!self) return LMP_INVALID_HANDLE;
	if (!out) return LMP_INVALID_ARGUMENT;
	if (words < LMP_CLIENT_STATE_WORDS) return LMP_BUFFER_TOO_SMALL;
	for (int i = 0; i < LMP_CLIENT_STATE_WORDS; i++) out[i] = 0;
	ClientCore* core = &self.core;
	out[0] = (long)core.session;
	out[1] = (long)core.player;
	out[2] = core.welcomed ? 1 : 0;
	out[3] = (long)(int)core.mode;
	out[4] = (long)core.peer_port;
	out[5] = core.server_rtt;
	out[6] = core.operations_offered ? 1 : 0;
	out[7] = (long)core.ops.pending();
	out[8] = core.metrics.published;
	out[9] = core.metrics.previews_sent;
	out[10] = core.metrics.previews_dropped;
	out[11] = core.metrics.peer_invalid;
	out[12] = core.metrics.upstream_invalid;
	out[13] = core.metrics.unauthorized_previews;
	out[14] = core.metrics.backpressure;
	out[15] = core.metrics.relayed_received;
	out[16] = core.metrics.resyncs;
	out[17] = core.metrics.stale_previews;
	out[18] = core.metrics.transfers;
	out[19] = core.metrics.transfer_off_sum;
	out[20] = core.metrics.transfer_off_count;
	out[21] = core.metrics.transfer_off_max;
	out[22] = core.metrics.probe_successes;
	out[23] = core.metrics.probe_failures;
	out[24] = core.metrics.hellos_rejected;
	out[25] = core.metrics.refused_connections;
	out[26] = core.metrics.coverage_received;
	out[27] = core.ops.shown;
	out[28] = core.ops.duplicates;
	out[29] = core.ops.late;
	out[30] = core.ops.dropped;
	out[31] = core.ops.accepted;
	out[32] = core.ops.rejected;
	out[33] = core.ops.expired;
	out[34] = core.ops.completed_count;
	out[35] = (long)core.outbox.count;
	out[36] = core.outbox.dropped;
	out[37] = self.events_dropped;
	out[38] = (long)core.link_count();
	int grants;
	foreach (&g : core.grants) if (g.used) grants++;
	out[39] = (long)grants;
	ClientStream* movement = core.stream(lmp::MOVEMENT_STREAM);
	if (movement)
	{
		out[40] = movement.server_wait;
		out[41] = movement.processing_delay;
	}
	// Covered-stream metrics are summed across streams; recent lead is queried separately with a clock.
	foreach (&s : core.streams)
	{
		if (!s.used || !s.covered) continue;
		out[44] += s.covered.metrics.lead_sum;
		out[45] += s.covered.metrics.lead_count;
		out[46] += s.covered.metrics.fresh;
		out[47] += s.covered.metrics.duplicates;
		out[48] += s.covered.metrics.late;
		out[49] += s.covered.metrics.expired;
	}
	out[42] = -1;
	out[43] = (long)core.operation_sequence;
	return LMP_OK;
}

fn long lmp_client_recent_lead(void* handle, long now) @export("lmp_client_recent_lead")
{
	FfiClient* self = ffi_client(handle);
	if (!self) return -1;
	long recent = -1;
	foreach (&s : self.core.streams)
	{
		if (!s.used || !s.covered) continue;
		long r = s.covered.recent_lead(now);
		if (r >= 0) recent = r;
	}
	return recent;
}

fn int lmp_client_submit_operation(void* handle, char* payload, int length, long now, ulong* out_sequence) @export("lmp_client_submit_operation")
{
	FfiClient* self = ffi_client(handle);
	if (!self) return LMP_INVALID_HANDLE;
	if (!out_sequence) return LMP_INVALID_ARGUMENT;
	*out_sequence = 0;
	if (length <= 0 || length > lmp::MAX_OPERATION || !payload) return LMP_TOO_LARGE;
	ulong sequence = self.core.direct_submit(payload[:length], now);
	if (!sequence) return LMP_NOT_READY;
	*out_sequence = sequence;
	return LMP_OK;
}

fn int lmp_client_publish_covered(void* handle, ulong stream, ulong newest, char* element, int length, long now, int* out_sent) @export("lmp_client_publish_covered")
{
	FfiClient* self = ffi_client(handle);
	if (!self) return LMP_INVALID_HANDLE;
	if (!out_sent) return LMP_INVALID_ARGUMENT;
	*out_sent = 0;
	if (!stream || !newest) return LMP_INVALID_ARGUMENT;
	if (length <= 0 || length > lmp::COVERED_ELEMENT || !element) return LMP_TOO_LARGE;
	ClientStream* s = ffi_covered_stream(self, stream);
	if (!s) return LMP_UNSUPPORTED;
	if (s.covered.element && length != s.covered.element) return LMP_INVALID_ARGUMENT;
	if (length > s.payload_bound) return LMP_TOO_LARGE;
	*out_sent = self.core.direct_publish_covered(stream, newest, element[:length], now);
	return LMP_OK;
}

fn int lmp_client_preview_covered(void* handle, ulong stream, ulong group, ulong newest, int element, char* payload, int length, int* out_sent) @export("lmp_client_preview_covered")
{
	FfiClient* self = ffi_client(handle);
	if (!self) return LMP_INVALID_HANDLE;
	if (!out_sent) return LMP_INVALID_ARGUMENT;
	*out_sent = 0;
	if (!stream || !group || !newest) return LMP_INVALID_ARGUMENT;
	if (element <= 0 || element > lmp::COVERED_ELEMENT) return LMP_INVALID_ENUM;
	if (length <= 0 || length > lmp::MAX_PAYLOAD || !payload) return LMP_TOO_LARGE;
	if (length % element != 0) return LMP_INVALID_ARGUMENT;
	ClientStream* s = ffi_covered_stream(self, stream);
	if (!s) return LMP_UNSUPPORTED;
	if (s.covered.element && element != s.covered.element) return LMP_INVALID_ARGUMENT;
	if (length > s.payload_bound) return LMP_TOO_LARGE;
	*out_sent = self.core.preview_covered(stream, group, newest, element, payload[:length]);
	return LMP_OK;
}

fn int lmp_client_covered_checkpoint(void* handle, ulong stream, ulong publisher, ulong coverage, long now) @export("lmp_client_covered_checkpoint")
{
	FfiClient* self = ffi_client(handle);
	if (!self) return LMP_INVALID_HANDLE;
	if (!stream || !publisher) return LMP_INVALID_ARGUMENT;
	if (!ffi_covered_stream(self, stream)) return LMP_UNSUPPORTED;
	self.core.covered_checkpoint(stream, publisher, coverage, now);
	return LMP_OK;
}

fn int lmp_client_player_of(void* handle, ulong session) @export("lmp_client_player_of")
{
	FfiClient* self = ffi_client(handle);
	if (!self) return LMP_INVALID_HANDLE;
	return self.core.player_of(session);
}

fn ulong lmp_client_session_of(void* handle, int player) @export("lmp_client_session_of")
{
	FfiClient* self = ffi_client(handle);
	if (!self) return 0;
	return self.core.session_of(player);
}

fn int lmp_client_publisher_count(void* handle, ulong stream) @export("lmp_client_publisher_count")
{
	FfiClient* self = ffi_client(handle);
	if (!self) return LMP_INVALID_HANDLE;
	ClientStream* s = ffi_covered_stream(self, stream);
	if (!s) return 0;
	return s.covered.publisher_count;
}

fn int lmp_client_publisher_info(void* handle, ulong stream, int index, long* out, int words) @export("lmp_client_publisher_info")
{
	FfiClient* self = ffi_client(handle);
	if (!self) return LMP_INVALID_HANDLE;
	if (!out) return LMP_INVALID_ARGUMENT;
	if (words < LMP_PUBLISHER_WORDS) return LMP_BUFFER_TOO_SMALL;
	ClientStream* s = ffi_covered_stream(self, stream);
	if (!s) return 0;
	if (index < 0 || index >= s.covered.publisher_count) return 0;
	CoveredPublisher* p = s.covered.publishers[index];
	out[0] = (long)p.session;
	out[1] = (long)p.coverage;
	out[2] = (long)p.newest;
	out[3] = p.last_relayed;
	return 1;
}

fn int lmp_client_publisher_info_by_session(void* handle, ulong stream, ulong session, long* out, int words) @export("lmp_client_publisher_info_by_session")
{
	FfiClient* self = ffi_client(handle);
	if (!self) return LMP_INVALID_HANDLE;
	if (!out) return LMP_INVALID_ARGUMENT;
	if (words < LMP_PUBLISHER_WORDS) return LMP_BUFFER_TOO_SMALL;
	ClientStream* s = ffi_covered_stream(self, stream);
	if (!s) return 0;
	CoveredPublisher* p = s.covered.publisher(session, false);
	if (!p) return 0;
	out[0] = (long)p.session;
	out[1] = (long)p.coverage;
	out[2] = (long)p.newest;
	out[3] = p.last_relayed;
	return 1;
}

fn int lmp_client_publisher_latest(void* handle, ulong stream, ulong session, long now, char* buffer, int capacity, ulong* out_sequence, int* out_length) @export("lmp_client_publisher_latest")
{
	FfiClient* self = ffi_client(handle);
	if (!self) return LMP_INVALID_HANDLE;
	if (!out_sequence || !out_length) return LMP_INVALID_ARGUMENT;
	*out_sequence = 0;
	*out_length = 0;
	if (capacity < 0) return LMP_INVALID_ARGUMENT;
	if (capacity > 0 && !buffer) return LMP_INVALID_ARGUMENT;
	ClientStream* s = ffi_covered_stream(self, stream);
	if (!s) return 0;
	CoveredPublisher* p = s.covered.publisher(session, false);
	if (!p || p.suspended || p.newest <= p.coverage) return 0;
	CoveredOp* op = &p.ring[p.newest % lmp::COVERED_RING];
	if (op.sequence != p.newest || !op.length) return 0;
	if (now - op.arrived > s.covered.expiry) return 0;
	int length = (int)op.length;
	if (length > capacity)
	{
		*out_length = length;
		return LMP_BUFFER_TOO_SMALL;
	}
	for (int i = 0; i < length; i++) buffer[i] = op.bytes[i];
	*out_sequence = p.newest;
	*out_length = length;
	return 1;
}

fn int lmp_client_publisher_element(void* handle, ulong stream, ulong session, ulong sequence, char* buffer, int capacity, int* out_length) @export("lmp_client_publisher_element")
{
	FfiClient* self = ffi_client(handle);
	if (!self) return LMP_INVALID_HANDLE;
	if (!out_length) return LMP_INVALID_ARGUMENT;
	*out_length = 0;
	if (capacity < 0) return LMP_INVALID_ARGUMENT;
	if (capacity > 0 && !buffer) return LMP_INVALID_ARGUMENT;
	if (!sequence) return 0;
	ClientStream* s = ffi_covered_stream(self, stream);
	if (!s) return 0;
	CoveredPublisher* p = s.covered.publisher(session, false);
	if (!p) return 0;
	CoveredOp* op = &p.ring[sequence % lmp::COVERED_RING];
	if (op.sequence != sequence || !op.length) return 0;
	int length = (int)op.length;
	if (length > capacity)
	{
		*out_length = length;
		return LMP_BUFFER_TOO_SMALL;
	}
	for (int i = 0; i < length; i++) buffer[i] = op.bytes[i];
	*out_length = length;
	return 1;
}

fn int lmp_client_streams(void* handle, long* out, int max_rows, int* out_rows) @export("lmp_client_streams")
{
	FfiClient* self = ffi_client(handle);
	if (!self) return LMP_INVALID_HANDLE;
	if (!out_rows) return LMP_INVALID_ARGUMENT;
	if (max_rows < 0 || max_rows > FFI_MAX_ROWS) return LMP_INVALID_ARGUMENT;
	if (max_rows > 0 && !out) return LMP_INVALID_ARGUMENT;
	int total;
	foreach (&s : self.core.streams) if (s.used) total++;
	*out_rows = total;
	if (max_rows < total) return LMP_BUFFER_TOO_SMALL;
	int row;
	foreach (&s : self.core.streams)
	{
		if (!s.used) continue;
		long* r = &out[row * LMP_STREAM_WORDS];
		r[0] = (long)s.id;
		r[1] = (long)s.policy.ordinal;
		r[2] = (long)s.payload_bound;
		r[3] = s.covered ? (long)s.covered.element : 0;
		r[4] = s.covered ? (long)s.covered.publisher_count : 0;
		row++;
	}
	return LMP_OK;
}

fn int lmp_client_grants(void* handle, long* out, int max_rows, int* out_rows) @export("lmp_client_grants")
{
	FfiClient* self = ffi_client(handle);
	if (!self) return LMP_INVALID_HANDLE;
	if (!out_rows) return LMP_INVALID_ARGUMENT;
	if (max_rows < 0 || max_rows > FFI_MAX_ROWS) return LMP_INVALID_ARGUMENT;
	if (max_rows > 0 && !out) return LMP_INVALID_ARGUMENT;
	int total;
	foreach (&g : self.core.grants) if (g.used) total++;
	*out_rows = total;
	if (max_rows < total) return LMP_BUFFER_TOO_SMALL;
	int row;
	foreach (&g : self.core.grants)
	{
		if (!g.used) continue;
		long* r = &out[row * LMP_CLIENT_GRANT_WORDS];
		r[0] = (long)g.id;
		r[1] = (long)g.publisher;
		r[2] = (long)g.subscriber;
		r[3] = (long)g.group;
		r[4] = g.lease_until;
		r[5] = g.last_preview;
		row++;
	}
	return LMP_OK;
}

fn int lmp_client_links(void* handle, long* out, int max_rows, int* out_rows) @export("lmp_client_links")
{
	FfiClient* self = ffi_client(handle);
	if (!self) return LMP_INVALID_HANDLE;
	if (!out_rows) return LMP_INVALID_ARGUMENT;
	if (max_rows < 0 || max_rows > FFI_MAX_ROWS) return LMP_INVALID_ARGUMENT;
	if (max_rows > 0 && !out) return LMP_INVALID_ARGUMENT;
	int total;
	foreach (&l : self.core.links) if (l.used) total++;
	*out_rows = total;
	if (max_rows < total) return LMP_BUFFER_TOO_SMALL;
	int row;
	foreach (&l : self.core.links)
	{
		if (!l.used) continue;
		long* r = &out[row * LMP_CLIENT_LINK_WORDS];
		r[0] = (long)l.conn;
		r[1] = (long)l.session;
		r[2] = (long)l.pair;
		r[3] = l.ready ? 1 : 0;
		r[4] = l.outbound ? 1 : 0;
		r[5] = l.rtt;
		r[6] = l.last_used;
		row++;
	}
	return LMP_OK;
}

// ---------------------------------------------------------------------------------------------
// Exported C ABI: server.

fn int lmp_server_create(void* raw_config, ulong run, void** out) @export("lmp_server_create")
{
	if (!out) return LMP_INVALID_ARGUMENT;
	*out = null;
	Config config;
	if (!ffi_read_config(raw_config, &config)) return LMP_INVALID_ARGUMENT;
	FfiServer* self = mem::new(FfiServer);
	*self = { .magic = FFI_SERVER_MAGIC };
	self.core.init(config, run, {});
	ulong[] none = {};
	if (!self.core.register_stream(lmp::MOVEMENT_STREAM, Policy.COVERED, none, 3 * lmp::MOVEMENT_ELEMENT,
			lmp::MOVEMENT_ELEMENT) ||
		!self.core.register_stream(lmp::BLOCK_STREAM, Policy.COVERED, none, 3 * lmp::BLOCK_ELEMENT,
			lmp::BLOCK_ELEMENT) ||
		!self.core.register_stream(lmp::STATUS_STREAM, Policy.COVERED, none, 3 * lmp::STATUS_ELEMENT,
			lmp::STATUS_ELEMENT))
	{
		self.core.free();
		mem::free(self);
		return LMP_INTERNAL;
	}
	*out = self;
	return LMP_OK;
}

fn void lmp_server_destroy(void* handle) @export("lmp_server_destroy")
{
	FfiServer* self = ffi_server(handle);
	if (!self) return;
	self.magic = 0;
	self.core.free();
	mem::free(self);
}

fn ulong lmp_server_connect(void* handle, int conn, int player, uint ipv4, ushort port) @export("lmp_server_connect")
{
	FfiServer* self = ffi_server(handle);
	if (!self || conn < 0) return 0;
	return self.core.on_connect(conn, player, ipv4, port);
}

fn int lmp_server_disconnect(void* handle, int conn, long now) @export("lmp_server_disconnect")
{
	FfiServer* self = ffi_server(handle);
	if (!self) return LMP_INVALID_HANDLE;
	if (conn < 0) return LMP_INVALID_ARGUMENT;
	self.core.on_disconnect(conn, now);
	return LMP_OK;
}

fn int lmp_server_receive(void* handle, int conn, int channel, char* bytes, int length, long now) @export("lmp_server_receive")
{
	FfiServer* self = ffi_server(handle);
	if (!self) return LMP_INVALID_HANDLE;
	if (conn < 0) return LMP_INVALID_ARGUMENT;
	if (channel < 0 || channel >= lmp::CHANNELS) return LMP_INVALID_ENUM;
	if (length <= 0 || length > lmp::PACKET_CEILING || !bytes) return LMP_INVALID_ARGUMENT;
	self.core.on_receive(conn, channel, bytes[:length], now);
	return LMP_OK;
}

fn int lmp_server_interest(void* handle, int publisher_conn, int subscriber_conn, int on, long now) @export("lmp_server_interest")
{
	FfiServer* self = ffi_server(handle);
	if (!self) return LMP_INVALID_HANDLE;
	if (publisher_conn < 0 || subscriber_conn < 0 || (on != 0 && on != 1)) return LMP_INVALID_ARGUMENT;
	int pub = self.core.slot_of_conn(publisher_conn);
	int sub = self.core.slot_of_conn(subscriber_conn);
	if (pub < 0 || sub < 0) return LMP_NOT_FOUND;
	self.core.direct_interest(pub, sub, on != 0, now);
	return LMP_OK;
}

fn int lmp_server_introduce(void* handle, int publisher_conn, int subscriber_conn, ulong group, long now, ulong* out_pair) @export("lmp_server_introduce")
{
	FfiServer* self = ffi_server(handle);
	if (!self) return LMP_INVALID_HANDLE;
	if (!out_pair) return LMP_INVALID_ARGUMENT;
	*out_pair = 0;
	if (publisher_conn < 0 || subscriber_conn < 0) return LMP_INVALID_ARGUMENT;
	int pub = self.core.slot_of_conn(publisher_conn);
	int sub = self.core.slot_of_conn(subscriber_conn);
	if (pub < 0 || sub < 0) return LMP_NOT_FOUND;
	ulong selected = group ? group : self.core.session_id(pub);
	*out_pair = self.core.introduce_direct(pub, sub, selected, now);
	return LMP_OK;
}

fn int lmp_server_grant(void* handle, int publisher_conn, int subscriber_conn, ulong group, long now, ulong* out_grant) @export("lmp_server_grant")
{
	FfiServer* self = ffi_server(handle);
	if (!self) return LMP_INVALID_HANDLE;
	if (!out_grant) return LMP_INVALID_ARGUMENT;
	*out_grant = 0;
	if (publisher_conn < 0 || subscriber_conn < 0) return LMP_INVALID_ARGUMENT;
	int pub = self.core.slot_of_conn(publisher_conn);
	int sub = self.core.slot_of_conn(subscriber_conn);
	if (pub < 0 || sub < 0) return LMP_NOT_FOUND;
	ulong selected = group ? group : self.core.session_id(pub);
	*out_grant = self.core.grant(pub, sub, selected, now);
	return LMP_OK;
}

fn int lmp_server_revoke(void* handle, ulong grant, int reason) @export("lmp_server_revoke")
{
	FfiServer* self = ffi_server(handle);
	if (!self) return LMP_INVALID_HANDLE;
	if (!grant) return LMP_INVALID_ARGUMENT;
	if (reason < 1 || reason > 6) return LMP_INVALID_ENUM;
	GrantRec* g = self.core.find_grant(grant);
	if (!g) return LMP_NOT_FOUND;
	self.core.revoke(g, reason);
	return LMP_OK;
}

fn int lmp_server_renew_grant(void* handle, int conn, ulong grant, long now) @export("lmp_server_renew_grant")
{
	FfiServer* self = ffi_server(handle);
	if (!self) return LMP_INVALID_HANDLE;
	if (conn < 0 || !grant) return LMP_INVALID_ARGUMENT;
	int slot = self.core.slot_of_conn(conn);
	if (slot < 0) return LMP_NOT_FOUND;
	if (!self.core.find_grant(grant)) return LMP_NOT_FOUND;
	self.core.renew(slot, grant, now);
	return LMP_OK;
}

fn int lmp_server_move_publication(void* handle, int conn, ulong stream, ulong from_group, ulong to_group, long now, ulong* out_generation) @export("lmp_server_move_publication")
{
	FfiServer* self = ffi_server(handle);
	if (!self) return LMP_INVALID_HANDLE;
	if (!out_generation) return LMP_INVALID_ARGUMENT;
	*out_generation = 0;
	if (conn < 0 || !stream) return LMP_INVALID_ARGUMENT;
	int slot = self.core.slot_of_conn(conn);
	if (slot < 0) return LMP_NOT_FOUND;
	*out_generation = self.core.move_publication(slot, stream, from_group, to_group, now);
	return LMP_OK;
}

fn int lmp_server_open(void* handle, int conn, int kind, ulong* out_operation) @export("lmp_server_open")
{
	FfiServer* self = ffi_server(handle);
	if (!self) return LMP_INVALID_HANDLE;
	if (!out_operation) return LMP_INVALID_ARGUMENT;
	*out_operation = 0;
	if (conn < 0 || kind < 0 || kind > 255) return LMP_INVALID_ARGUMENT;
	int slot = self.core.slot_of_conn(conn);
	if (slot < 0) return LMP_NOT_FOUND;
	*out_operation = self.core.direct_open(slot, kind);
	return LMP_OK;
}

fn int lmp_server_decide(void* handle, int conn, ulong operation, int accept) @export("lmp_server_decide")
{
	FfiServer* self = ffi_server(handle);
	if (!self) return LMP_INVALID_HANDLE;
	if (conn < 0 || !operation || (accept != 0 && accept != 1)) return LMP_INVALID_ARGUMENT;
	int slot = self.core.slot_of_conn(conn);
	if (slot < 0) return LMP_NOT_FOUND;
	self.core.direct_decide(slot, operation, accept != 0);
	return LMP_OK;
}

fn int lmp_server_complete(void* handle, int conn, ulong operation) @export("lmp_server_complete")
{
	FfiServer* self = ffi_server(handle);
	if (!self) return LMP_INVALID_HANDLE;
	if (conn < 0 || !operation) return LMP_INVALID_ARGUMENT;
	int slot = self.core.slot_of_conn(conn);
	if (slot < 0) return LMP_NOT_FOUND;
	self.core.direct_complete(slot, operation);
	return LMP_OK;
}

fn int lmp_server_coverage_stream(void* handle, int conn, ulong stream, ulong sequence) @export("lmp_server_coverage_stream")
{
	FfiServer* self = ffi_server(handle);
	if (!self) return LMP_INVALID_HANDLE;
	if (conn < 0 || !stream || !sequence) return LMP_INVALID_ARGUMENT;
	int slot = self.core.slot_of_conn(conn);
	if (slot < 0) return LMP_NOT_FOUND;
	if (!self.core.sessions[slot].hello) return LMP_NOT_READY;
	StreamRec* st = self.core.stream(stream);
	if (!st) return LMP_NOT_FOUND;
	if (st.policy != Policy.COVERED) return LMP_UNSUPPORTED;
	self.core.direct_coverage(slot, stream, sequence);
	return LMP_OK;
}

fn int lmp_server_relay_stream(void* handle, int conn, ulong stream, ulong sequence, char* element, int length) @export("lmp_server_relay_stream")
{
	FfiServer* self = ffi_server(handle);
	if (!self) return LMP_INVALID_HANDLE;
	if (conn < 0 || !stream || !sequence || length <= 0 || length > lmp::COVERED_ELEMENT || !element) return LMP_INVALID_ARGUMENT;
	int slot = self.core.slot_of_conn(conn);
	if (slot < 0) return LMP_NOT_FOUND;
	if (!self.core.sessions[slot].hello) return LMP_NOT_READY;
	StreamRec* st = self.core.stream(stream);
	if (!st) return LMP_NOT_FOUND;
	if (st.policy != Policy.COVERED) return LMP_UNSUPPORTED;
	if (st.element_size && length != st.element_size) return LMP_INVALID_ARGUMENT;
	if (length > st.payload_bound) return LMP_TOO_LARGE;
	self.core.relay(slot, stream, sequence, length, element[:length]);
	return LMP_OK;
}

fn int lmp_server_set_timing(void* handle, long server_wait, long processing_delay) @export("lmp_server_set_timing")
{
	FfiServer* self = ffi_server(handle);
	if (!self) return LMP_INVALID_HANDLE;
	if (server_wait < 0 || processing_delay < 0) return LMP_INVALID_ARGUMENT;
	self.core.server_wait = server_wait;
	self.core.processing_delay = processing_delay;
	return LMP_OK;
}

fn int lmp_server_advertise_timing(void* handle) @export("lmp_server_advertise_timing")
{
	FfiServer* self = ffi_server(handle);
	if (!self) return LMP_INVALID_HANDLE;
	for (int i = 0; i < self.core.stream_count; i++)
	{
		StreamRec* s = self.core.streams[i];
		if (s.policy == Policy.COVERED) self.core.advertise_timing(s.id);
	}
	return LMP_OK;
}

fn int lmp_server_set_relay(void* handle, int on) @export("lmp_server_set_relay")
{
	FfiServer* self = ffi_server(handle);
	if (!self) return LMP_INVALID_HANDLE;
	if (on != 0 && on != 1) return LMP_INVALID_ENUM;
	self.core.relay_enabled = on != 0;
	return LMP_OK;
}

fn int lmp_server_set_paused(void* handle, int on) @export("lmp_server_set_paused")
{
	FfiServer* self = ffi_server(handle);
	if (!self) return LMP_INVALID_HANDLE;
	if (on != 0 && on != 1) return LMP_INVALID_ENUM;
	self.core.paused = on != 0;
	return LMP_OK;
}

fn int lmp_server_service(void* handle, long now) @export("lmp_server_service")
{
	FfiServer* self = ffi_server(handle);
	if (!self) return LMP_INVALID_HANDLE;
	self.core.service(now);
	return LMP_OK;
}

fn int lmp_server_poll_out(void* handle, int* conn, int* channel, char* buffer, int capacity, int* out_length) @export("lmp_server_poll_out")
{
	FfiServer* self = ffi_server(handle);
	if (!self) return LMP_INVALID_HANDLE;
	return ffi_poll_out_server(self, conn, channel, buffer, capacity, out_length);
}

fn int lmp_server_state(void* handle, long* out, int words) @export("lmp_server_state")
{
	FfiServer* self = ffi_server(handle);
	if (!self) return LMP_INVALID_HANDLE;
	if (!out) return LMP_INVALID_ARGUMENT;
	if (words < LMP_SERVER_STATE_WORDS) return LMP_BUFFER_TOO_SMALL;
	for (int i = 0; i < LMP_SERVER_STATE_WORDS; i++) out[i] = 0;
	ServerCore* core = &self.core;
	out[0] = core.server_wait;
	out[1] = core.processing_delay;
	out[2] = core.relay_enabled ? 1 : 0;
	out[3] = core.paused ? 1 : 0;
	out[4] = (long)core.outbox.count;
	out[5] = core.outbox.dropped;
	for (int i = 0; i < lmp::MAX_SESSIONS; i++) if (core.sessions[i].used) out[6]++;
	for (int i = 0; i < lmp::MAX_GRANTS; i++) if (core.grants[i].used) out[7]++;
	return LMP_OK;
}

fn int lmp_server_metrics(void* handle, long* out, int words) @export("lmp_server_metrics")
{
	FfiServer* self = ffi_server(handle);
	if (!self) return LMP_INVALID_HANDLE;
	if (!out) return LMP_INVALID_ARGUMENT;
	if (words < LMP_SERVER_METRIC_WORDS) return LMP_BUFFER_TOO_SMALL;
	ServerMetrics* m = &self.core.metrics;
	out[0] = m.submissions;
	out[1] = m.accepted;
	out[2] = m.transformed;
	out[3] = m.rejected;
	out[4] = m.repeats;
	out[5] = m.resyncs;
	out[6] = m.invalid;
	out[7] = m.relayed;
	out[8] = m.grants;
	out[9] = m.revocations;
	out[10] = m.transfers;
	out[11] = m.introductions;
	out[12] = m.declined;
	out[13] = m.coverage;
	return LMP_OK;
}

fn int lmp_server_sessions(void* handle, long* out, int max_rows, int* out_rows) @export("lmp_server_sessions")
{
	FfiServer* self = ffi_server(handle);
	if (!self) return LMP_INVALID_HANDLE;
	if (!out_rows) return LMP_INVALID_ARGUMENT;
	if (max_rows < 0 || max_rows > FFI_MAX_ROWS) return LMP_INVALID_ARGUMENT;
	if (max_rows > 0 && !out) return LMP_INVALID_ARGUMENT;
	int total;
	for (int i = 0; i < lmp::MAX_SESSIONS; i++) if (self.core.sessions[i].used) total++;
	*out_rows = total;
	if (max_rows < total) return LMP_BUFFER_TOO_SMALL;
	int row;
	for (int i = 0; i < lmp::MAX_SESSIONS; i++)
	{
		if (!self.core.sessions[i].used) continue;
		ffi_fill_session(&self.core, i, &out[row * LMP_SESSION_WORDS]);
		row++;
	}
	return LMP_OK;
}

fn int lmp_server_session(void* handle, int conn, long* out, int words) @export("lmp_server_session")
{
	FfiServer* self = ffi_server(handle);
	if (!self) return LMP_INVALID_HANDLE;
	if (!out) return LMP_INVALID_ARGUMENT;
	if (conn < 0) return LMP_INVALID_ARGUMENT;
	if (words < LMP_SESSION_WORDS) return LMP_BUFFER_TOO_SMALL;
	int slot = self.core.slot_of_conn(conn);
	if (slot < 0) return 0;
	ffi_fill_session(&self.core, slot, out);
	return 1;
}

fn int lmp_server_grants(void* handle, long* out, int max_rows, int* out_rows) @export("lmp_server_grants")
{
	FfiServer* self = ffi_server(handle);
	if (!self) return LMP_INVALID_HANDLE;
	if (!out_rows) return LMP_INVALID_ARGUMENT;
	if (max_rows < 0 || max_rows > FFI_MAX_ROWS) return LMP_INVALID_ARGUMENT;
	if (max_rows > 0 && !out) return LMP_INVALID_ARGUMENT;
	int total;
	for (int i = 0; i < lmp::MAX_GRANTS; i++) if (self.core.grants[i].used) total++;
	*out_rows = total;
	if (max_rows < total) return LMP_BUFFER_TOO_SMALL;
	int row;
	for (int i = 0; i < lmp::MAX_GRANTS; i++)
	{
		GrantRec* g = &self.core.grants[i];
		if (!g.used) continue;
		long* r = &out[row * LMP_GRANT_WORDS];
		r[0] = (long)g.id;
		r[1] = self.core.sessions[g.publisher].used ? (long)self.core.sessions[g.publisher].conn : -1;
		r[2] = self.core.sessions[g.subscriber].used ? (long)self.core.sessions[g.subscriber].conn : -1;
		r[3] = (long)g.group;
		r[4] = g.lease_until;
		r[5] = (long)self.core.sessions[g.publisher].id;
		r[6] = (long)self.core.sessions[g.subscriber].id;
		row++;
	}
	return LMP_OK;
}

fn int lmp_server_members(void* handle, long* out, int max_rows, int* out_rows) @export("lmp_server_members")
{
	FfiServer* self = ffi_server(handle);
	if (!self) return LMP_INVALID_HANDLE;
	if (!out_rows) return LMP_INVALID_ARGUMENT;
	if (max_rows < 0 || max_rows > FFI_MAX_ROWS) return LMP_INVALID_ARGUMENT;
	if (max_rows > 0 && !out) return LMP_INVALID_ARGUMENT;
	int total;
	for (int slot = 0; slot < lmp::MAX_SESSIONS; slot++)
	{
		if (!self.core.sessions[slot].used) continue;
		if ((sz)slot >= self.core.index.sessions.len()) continue;
		MembershipList* list = self.core.index.sessions.get_ref((sz)slot);
		total += (int)list.len();
	}
	*out_rows = total;
	if (max_rows < total) return LMP_BUFFER_TOO_SMALL;
	int row;
	for (int slot = 0; slot < lmp::MAX_SESSIONS; slot++)
	{
		if (!self.core.sessions[slot].used) continue;
		if ((sz)slot >= self.core.index.sessions.len()) continue;
		MembershipList* list = self.core.index.sessions.get_ref((sz)slot);
		foreach (m : *list)
		{
			GroupSlot* group = self.core.index.groups.get_ref(m.group);
			long* r = &out[row * LMP_MEMBER_WORDS];
			r[0] = (long)self.core.sessions[slot].id;
			r[1] = (long)self.core.sessions[slot].conn;
			r[2] = (long)group.id;
			r[3] = (long)(int)m.role;
			r[4] = (long)m.generation;
			row++;
		}
	}
	return LMP_OK;
}

fn int lmp_server_groups(void* handle, long* out, int max_rows, int* out_rows) @export("lmp_server_groups")
{
	FfiServer* self = ffi_server(handle);
	if (!self) return LMP_INVALID_HANDLE;
	if (!out_rows) return LMP_INVALID_ARGUMENT;
	if (max_rows < 0 || max_rows > FFI_MAX_ROWS) return LMP_INVALID_ARGUMENT;
	if (max_rows > 0 && !out) return LMP_INVALID_ARGUMENT;
	int total;
	for (sz i = 0; i < self.core.index.groups.len(); i++)
	{
		GroupSlot* g = self.core.index.groups.get_ref(i);
		if (!g.publishers.len() && !g.subscribers.len()) continue;
		total++;
	}
	*out_rows = total;
	if (max_rows < total) return LMP_BUFFER_TOO_SMALL;
	int row;
	for (sz i = 0; i < self.core.index.groups.len(); i++)
	{
		GroupSlot* g = self.core.index.groups.get_ref(i);
		if (!g.publishers.len() && !g.subscribers.len()) continue;
		long* r = &out[row * LMP_GROUP_WORDS];
		r[0] = (long)g.id;
		r[1] = (long)g.publishers.len();
		r[2] = (long)g.subscribers.len();
		row++;
	}
	return LMP_OK;
}

fn int lmp_server_measurements(void* handle, long* out, int max_rows, int* out_rows) @export("lmp_server_measurements")
{
	FfiServer* self = ffi_server(handle);
	if (!self) return LMP_INVALID_HANDLE;
	if (!out_rows) return LMP_INVALID_ARGUMENT;
	if (max_rows < 0 || max_rows > FFI_MAX_ROWS) return LMP_INVALID_ARGUMENT;
	if (max_rows > 0 && !out) return LMP_INVALID_ARGUMENT;
	*out_rows = self.core.measurement_count;
	if (max_rows < self.core.measurement_count) return LMP_BUFFER_TOO_SMALL;
	for (int i = 0; i < self.core.measurement_count; i++)
	{
		PairMeasurement* m = &self.core.measurements[i];
		long* r = &out[i * LMP_MEASUREMENT_WORDS];
		r[0] = (long)m.pair;
		r[1] = self.core.sessions[m.a].used ? (long)self.core.sessions[m.a].conn : -1;
		r[2] = self.core.sessions[m.b].used ? (long)self.core.sessions[m.b].conn : -1;
		r[3] = m.rtt;
		r[4] = m.ok ? 1 : 0;
		r[5] = m.expires;
	}
	return LMP_OK;
}
