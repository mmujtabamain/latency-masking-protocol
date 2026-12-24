module lmp;

// Latency Masking Protocol core: identities, policies, limits and configuration. Nothing in
// module lmp reads an OS clock, touches ENet or knows about coordinates; callers pass the
// current monotonic time in microseconds and move bytes between endpoints themselves.

const int PACKET_CEILING = 1200;
const int MAX_PAYLOAD = 1024;
const int MAX_LIST = 16;
const int MAX_GROUPS_PER_SESSION = 64;
const int MAX_OPERATION = 64;
const ulong MOVEMENT_STREAM = 1;
const ulong OPERATION_STREAM = 2;
const ulong BLOCK_STREAM = 3;
const ulong STATUS_STREAM = 4;
// Fixed element sizes for the Minecraft COVERED streams. Other stream ids may be registered
// without a fixed element size.
const int MOVEMENT_ELEMENT = 40;
const int BLOCK_ELEMENT = 12;
const int STATUS_ELEMENT = 123;

fn int covered_element_size(ulong stream)
{
	switch (stream)
	{
		case MOVEMENT_STREAM: return MOVEMENT_ELEMENT;
		case BLOCK_STREAM: return BLOCK_ELEMENT;
		case STATUS_STREAM: return STATUS_ELEMENT;
		default: return 0;
	}
}
const int DECISION_CACHE = 256;
const int PENDING_PER_STREAM = 256;
const int PENDING_BYTES_PER_STREAM = 64 * 1024;
const int PREVIEW_BYTES_PER_CLIENT = 1024 * 1024;
const int RESOLVED_WINDOW = 64;
const int EXPIRED_MEMORY = 64;

// HELLO mode bits (direct-preview profile uses mesh/random/operations in addition to relay/peers).
const char MODE_MESH = 4;
const char MODE_RANDOM = 8;
const char MODE_OPERATIONS = 16;
// PLAYER present bits: present plus operations capability.
const ulong PRESENT_OPERATIONS = 2;

// Wire versions carried in ENet connect data.
const uint VERSION = 0x4c4d5003;
const uint PEER_VERSION = 0x4c4d5083;

// ENet channels of wire version 3.
const int CHANNEL_INPUT = 0;
const int CHANNEL_SNAPSHOT = 1;
const int CHANNEL_PREVIEW = 2;
const int CHANNEL_CONTROL = 3;
const int CHANNEL_EVENTS = 4;
const int CHANNELS = 5;

enum Delivery : char
{
	UNRELIABLE_SEQUENCED,
	UNRELIABLE_UNSEQUENCED,
	RELIABLE,
}

fn Delivery channel_delivery(int channel)
{
	switch (channel)
	{
		case CHANNEL_PREVIEW: return Delivery.UNRELIABLE_UNSEQUENCED;
		case CHANNEL_CONTROL:
		case CHANNEL_EVENTS: return Delivery.RELIABLE;
		default: return Delivery.UNRELIABLE_SEQUENCED;
	}
}

enum Policy : char
{
	AUTHORITATIVE,
	SPECULATIVE,
	LATEST_STATE,
	COVERED,
}

fn bool Policy.previews(self) => self != Policy.AUTHORITATIVE;
// Policies whose submissions travel reliably and receive one decision each.
fn bool Policy.decided(self) => self == Policy.AUTHORITATIVE || self == Policy.SPECULATIVE || self == Policy.LATEST_STATE;

enum Outcome : char
{
	ACCEPTED,
	TRANSFORMED,
	REJECTED,
}

// Explicit results of application calls. Peer queue failures never surface here.
enum Status : char
{
	OK,
	INVALID_STREAM,
	UNAUTHORIZED,
	NOT_READY,
	TOO_LARGE,
	BACKPRESSURE,
	INVALID,
}

// An operation is identified by its publisher's session incarnation, its stream and the
// publisher's own sequence in that stream. Sequences start at one.
struct OpId
{
	ulong session;
	ulong stream;
	ulong sequence;
}

fn bool OpId.equals(self, OpId other) @operator(==)
{
	return self.session == other.session && self.stream == other.stream && self.sequence == other.sequence;
}

fn bool OpId.valid(self) => self.session != 0 && self.stream != 0 && self.sequence != 0;

// Tunable budgets and timers. Durations are in microseconds.
struct Config
{
	int outgoing_cap;
	int incoming_cap;
	int physical_cap;
	int candidate_cap;
	int probe_budget;
	int bootstrap_draws;
	int explore_count;
	long explore_interval;
	long reevaluate_interval;
	long refresh_coalesce;
	long enter_saving;
	long retain_saving;
	double replace_factor;
	long min_tenure;
	long cooldown_initial;
	long cooldown_max;
	long probe_timeout;
	long probe_spacing;
	long stale_measurement;
	long standby_expiry;
	long lease;
	long lease_renew;
	long idle_demote;
	long expiry_initial;
	long expiry_min;
	long expiry_max;
	long operation_expiry;
	int cooldown_records;
	bool direct_preview;
}

const long MS = 1000;
const long SEC = 1_000_000;

fn Config default_config()
{
	return {
		.outgoing_cap = 4,
		.incoming_cap = 4,
		.physical_cap = 8,
		.candidate_cap = 8,
		.probe_budget = 2,
		.bootstrap_draws = 32,
		.explore_count = 2,
		.explore_interval = 10 * SEC,
		.reevaluate_interval = 2 * SEC,
		.refresh_coalesce = 2 * SEC,
		.enter_saving = 10 * MS,
		.retain_saving = 5 * MS,
		.replace_factor = 1.2,
		.min_tenure = 10 * SEC,
		.cooldown_initial = 30 * SEC,
		.cooldown_max = 300 * SEC,
		.probe_timeout = 3 * SEC,
		.probe_spacing = 100 * MS,
		.stale_measurement = 30 * SEC,
		.standby_expiry = 60 * SEC,
		.lease = 30 * SEC,
		.lease_renew = 10 * SEC,
		.idle_demote = 30 * SEC,
		.expiry_initial = 1 * SEC,
		.expiry_min = 250 * MS,
		.expiry_max = 5 * SEC,
		.operation_expiry = 5 * SEC,
		.cooldown_records = 16,
	};
}

// Startup validation: capacity must hold the active set, and caps must be positive.
fn bool Config.valid(&self)
{
	if (self.outgoing_cap < 0 || self.incoming_cap < 0 || self.physical_cap < 0) return false;
	if (self.candidate_cap < self.outgoing_cap) return false;
	if (self.physical_cap < self.outgoing_cap || self.physical_cap < self.incoming_cap) return false;
	if (self.physical_cap > self.outgoing_cap + self.incoming_cap) return false;
	if (self.retain_saving > self.enter_saving || self.replace_factor < 1.0) return false;
	if (self.expiry_min > self.expiry_max || self.cooldown_initial > self.cooldown_max) return false;
	if (self.lease_renew >= self.lease || self.probe_budget < 0) return false;
	return true;
}
