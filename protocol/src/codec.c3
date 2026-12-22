module lmp;

import std::core::bitorder;

// Every LMP record on channels 2-4 is a generic envelope (type u8, flags u8, body length u16)
// followed by a body laid out by its type's schema. Fields are big-endian and checked; trailing
// bytes, unknown types, wrong channels and oversized messages are rejected before use.
//
// Schema letters: b u8, h u16, w u32, q u64, p payload (u16 length + at most MAX_PAYLOAD bytes),
// l list (u8 count + count u64 values, at most MAX_LIST).
enum MsgType : char
{
	NONE,
	// Control, channel 3 (server <-> client).
	HELLO,
	WELCOME,
	SUBSCRIBE,
	SUBSCRIPTION,
	UNSUBSCRIBE,
	STREAM,
	BASELINE_BEGIN,
	BASELINE_CHUNK,
	BASELINE_END,
	COVERAGE,
	RECOVERY,
	DISCOVER,
	CANDIDATES,
	PROBE_ASK,
	INTRODUCTION,
	PROBE_DONE,
	ADMIT_ASK,
	ADMIT_OFFER,
	ADMIT_REPLY,
	GRANT,
	GRANT_TRANSFER,
	REVOKE,
	RENEW,
	RELEASE,
	SERVER_TIMING,
	RTT_REPORT,
	PEER_TIMING,
	// Control, channel 3 (peer <-> peer).
	PEER_HELLO,
	// Events, channel 4.
	SUBMIT,
	CANONICAL,
	REJECT,
	RESYNC,
	// Previews and probes, channel 2.
	PREVIEW,
	RELAY,
	PROBE,
	PROBE_REPLY,
	REPORT,
	PLAYER,
}

const int MAX_FIELDS = 8;

struct Spec
{
	String schema;
	int channel;
}

// Indexed by MsgType ordinal.
const Spec[*] SPECS = {
	{ "", -1 },                 // NONE
	{ "bhw", CHANNEL_CONTROL },  // HELLO: mode, peer port, client tag
	{ "qwwh", CHANNEL_CONTROL }, // WELCOME: session, player id, observed ipv4, observed port
	{ "qbq", CHANNEL_CONTROL },  // SUBSCRIBE: group, role, request id
	{ "qbqb", CHANNEL_CONTROL }, // SUBSCRIPTION: group, role, generation, status
	{ "qb", CHANNEL_CONTROL },   // UNSUBSCRIBE: group, role
	{ "qbhl", CHANNEL_CONTROL }, // STREAM: stream, policy, payload bound, permitted groups
	{ "qqqw", CHANNEL_CONTROL }, // BASELINE_BEGIN: stream, revision, generation, total length
	{ "qhp", CHANNEL_CONTROL },  // BASELINE_CHUNK: stream, index, bytes
	{ "qqh", CHANNEL_CONTROL },  // BASELINE_END: stream, revision, chunk count
	{ "qqq", CHANNEL_CONTROL },  // COVERAGE: stream, publisher session, resolved-through sequence
	{ "qqqb", CHANNEL_CONTROL }, // RECOVERY: stream, generation, last applied revision, reason
	{ "qbl", CHANNEL_CONTROL },  // DISCOVER: request id, count, exclusions
	{ "ql", CHANNEL_CONTROL },   // CANDIDATES: request id, (candidate, group) pairs
	{ "qq", CHANNEL_CONTROL },   // PROBE_ASK: candidate session, group
	{ "qqwhwb", CHANNEL_CONTROL }, // INTRODUCTION: pair id, partner session, ipv4, port, expiry ms, initiator
	{ "qqwb", CHANNEL_CONTROL }, // PROBE_DONE: pair id, partner session, rtt us, ok
	{ "qqqwq", CHANNEL_CONTROL }, // ADMIT_ASK: request id, recipient session, group, estimated saving us, replaced grant
	{ "qqqw", CHANNEL_CONTROL }, // ADMIT_OFFER: request id, publisher session, group, estimated saving us
	{ "qb", CHANNEL_CONTROL },   // ADMIT_REPLY: request id, accept
	{ "qqqqqqw", CHANNEL_CONTROL }, // GRANT: grant, publisher, subscriber, group, pub gen, sub gen, lease ms
	{ "qqqq", CHANNEL_CONTROL }, // GRANT_TRANSFER: old grant, new grant, new group, new publisher generation
	{ "qb", CHANNEL_CONTROL },   // REVOKE: grant, reason
	{ "l", CHANNEL_CONTROL },    // RENEW: grants
	{ "qb", CHANNEL_CONTROL },   // RELEASE: grant, reason
	{ "qww", CHANNEL_CONTROL },  // SERVER_TIMING: stream, server wait us, processing delay us
	{ "w", CHANNEL_CONTROL },    // RTT_REPORT: rtt to server us
	{ "qw", CHANNEL_CONTROL },   // PEER_TIMING: session, its rtt to server us
	{ "qqqb", CHANNEL_CONTROL }, // PEER_HELLO: introduction pair id, sender session, partner session, role
	{ "qqqp", CHANNEL_EVENTS },  // SUBMIT: session, stream, sequence, payload
	{ "qbqqqp", CHANNEL_EVENTS }, // CANONICAL: revision, outcome, session, stream, sequence, payload
	{ "qqqh", CHANNEL_EVENTS },  // REJECT: session, stream, sequence, reason
	{ "qq", CHANNEL_EVENTS },    // RESYNC: stream, resolved-through sequence
	{ "qqqqp", CHANNEL_PREVIEW }, // PREVIEW: grant, session, stream, sequence, payload
	{ "qqqp", CHANNEL_PREVIEW }, // RELAY: session, stream, sequence, payload
	{ "qqq", CHANNEL_PREVIEW },  // PROBE: pair id, nonce, sender timestamp
	{ "qqq", CHANNEL_PREVIEW },  // PROBE_REPLY: pair id, nonce, echoed timestamp
	{ "qqww", CHANNEL_CONTROL }, // REPORT: grant, matched count, mean lead us, useful count
	{ "qwb", CHANNEL_CONTROL },  // PLAYER: session, application player id, present
};

struct Msg
{
	MsgType type;
	char flags;
	ulong[MAX_FIELDS] f;
	char[] payload;
	ulong[MAX_LIST] list;
	int list_len;
}

fn Msg msg(MsgType type, ulong a = 0, ulong b = 0, ulong c = 0, ulong d = 0, ulong e = 0, ulong g = 0, ulong h = 0)
{
	return { .type = type, .f = { a, b, c, d, e, g, h, 0 } };
}

fn int msg_channel(MsgType type) => SPECS[type.ordinal].channel;

const int ENVELOPE = 4;

// Encodes into out; returns the byte count, or 0 when a field does not fit its width or the
// result would exceed the packet ceiling.
fn int encode(Msg* m, char[] out)
{
	if (m.type == MsgType.NONE || (usz)m.type.ordinal >= SPECS.len) return 0;
	String schema = SPECS[m.type.ordinal].schema;
	usz at = ENVELOPE;
	int field;
	foreach (letter : schema)
	{
		switch (letter)
		{
			case 'b':
				ulong v = m.f[field++];
				if (v > 0xFF || at + 1 > out.len) return 0;
				out[at] = (char)v;
				at += 1;
			case 'h':
				ulong v = m.f[field++];
				if (v > 0xFFFF || at + 2 > out.len) return 0;
				bitorder::store_be(&out[at], (ushort)v);
				at += 2;
			case 'w':
				ulong v = m.f[field++];
				if (v > 0xFFFF_FFFF || at + 4 > out.len) return 0;
				bitorder::store_be(&out[at], (uint)v);
				at += 4;
			case 'q':
				if (at + 8 > out.len) return 0;
				bitorder::store_be(&out[at], m.f[field++]);
				at += 8;
			case 'p':
				if (m.payload.len > MAX_PAYLOAD || at + 2 + m.payload.len > out.len) return 0;
				bitorder::store_be(&out[at], (ushort)m.payload.len);
				at += 2;
				if (m.payload.len) out[at:m.payload.len] = m.payload[..];
				at += m.payload.len;
			case 'l':
				if (m.list_len < 0 || m.list_len > MAX_LIST || at + 1 + 8 * (usz)m.list_len > out.len) return 0;
				out[at] = (char)m.list_len;
				at += 1;
				for (int i = 0; i < m.list_len; i++)
				{
					bitorder::store_be(&out[at], m.list[i]);
					at += 8;
				}
			default:
				return 0;
		}
	}
	if (at > PACKET_CEILING || at - ENVELOPE > 0xFFFF) return 0;
	out[0] = (char)m.type.ordinal;
	out[1] = m.flags;
	bitorder::store_be(&out[2], (ushort)(at - ENVELOPE));
	return (int)at;
}

// Decodes bytes received on `channel`. The payload is a view into `bytes`; copy it before the
// buffer is reused. Returns false for any malformed, misplaced or oversized message.
fn bool decode(char[] bytes, int channel, Msg* m)
{
	*m = {};
	if (bytes.len < ENVELOPE || bytes.len > PACKET_CEILING) return false;
	int type = bytes[0];
	if (type <= 0 || type >= (int)SPECS.len) return false;
	Spec spec = SPECS[type];
	if (spec.channel != channel) return false;
	usz body = bitorder::load_be((ushort*)&bytes[2]);
	if (body != bytes.len - ENVELOPE) return false;
	usz at = ENVELOPE;
	int field;
	foreach (letter : spec.schema)
	{
		switch (letter)
		{
			case 'b':
				if (at + 1 > bytes.len) return false;
				m.f[field++] = bytes[at];
				at += 1;
			case 'h':
				if (at + 2 > bytes.len) return false;
				m.f[field++] = bitorder::load_be((ushort*)&bytes[at]);
				at += 2;
			case 'w':
				if (at + 4 > bytes.len) return false;
				m.f[field++] = bitorder::load_be((uint*)&bytes[at]);
				at += 4;
			case 'q':
				if (at + 8 > bytes.len) return false;
				m.f[field++] = bitorder::load_be((ulong*)&bytes[at]);
				at += 8;
			case 'p':
				if (at + 2 > bytes.len) return false;
				usz length = bitorder::load_be((ushort*)&bytes[at]);
				at += 2;
				if (length > MAX_PAYLOAD || at + length > bytes.len) return false;
				m.payload = bytes[at:length];
				at += length;
			case 'l':
				if (at + 1 > bytes.len) return false;
				int count = bytes[at];
				at += 1;
				if (count > MAX_LIST || at + 8 * (usz)count > bytes.len) return false;
				for (int i = 0; i < count; i++)
				{
					m.list[i] = bitorder::load_be((ulong*)&bytes[at]);
					at += 8;
				}
				m.list_len = count;
			default:
				return false;
		}
	}
	if (at != bytes.len) return false;
	m.type = (MsgType)type;
	m.flags = bytes[1];
	return true;
}
