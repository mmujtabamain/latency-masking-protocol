module lmp_vectors;

import lmp;
import std::io;

// Prints docs/spec/vectors.json: one record per message type, encoded by the C3 reference codec,
// plus records the decoder must reject. Other implementations decode each "bytes" on its channel,
// compare every field, then re-encode and compare the bytes.

fn void hex(char[] bytes)
{
	foreach (b : bytes) io::printf("%02x", b);
}

fn ulong value(int type, int field, char letter)
{
	// Deterministic values that fill each width: q uses all 64 bits, w 32, h 16, b 8.
	ulong seed = (ulong)type * 0x9E37_79B9_7F4A_7C15 + (ulong)(field + 1) * 0xBF58_476D_1CE4_E5B9;
	seed ^= seed >> 29;
	switch (letter)
	{
		case 'b': return seed & 0xFF;
		case 'h': return seed & 0xFFFF;
		case 'w': return seed & 0xFFFF_FFFF;
		default: return seed;
	}
}

fn void emit(lmp::Msg* m, bool first)
{
	char[lmp::PACKET_CEILING] out;
	int n = lmp::encode(m, out[..]);
	if (!n) return;
	lmp::Msg back;
	if (!lmp::decode(out[:n], lmp::msg_channel(m.type), &back) || back.flags != m.flags || back.f != m.f ||
		back.payload != m.payload || back.list_len != m.list_len)
	{
		io::eprintfn("C3 codec does not round-trip %s", m.type);
		$$trap();
	}
	String schema = lmp::SPECS[m.type.ordinal].schema;
	io::printf("%s\n    {\"type\": \"%s\", \"code\": %d, \"channel\": %d, \"schema\": \"%s\", \"flags\": %d, \"fields\": [",
		first ? "" : ",", m.type, m.type.ordinal, lmp::msg_channel(m.type), schema, m.flags);
	int count;
	foreach (letter : schema) if (letter != 'p' && letter != 'l') count++;
	for (int i = 0; i < count; i++) io::printf("%s\"%d\"", i ? ", " : "", m.f[i]);
	io::printf("], \"payload\": \"");
	hex(m.payload);
	io::printf("\", \"list\": [");
	for (int i = 0; i < m.list_len; i++) io::printf("%s\"%d\"", i ? ", " : "", m.list[i]);
	io::printf("], \"bytes\": \"");
	hex(out[:n]);
	io::printf("\"}");
}

fn void reject(String why, int channel, char[] bytes, bool first)
{
	lmp::Msg m;
	if (lmp::decode(bytes, channel, &m))
	{
		io::eprintfn("C3 codec accepted an invalid vector: %s", why);
		$$trap();
	}
	io::printf("%s\n    {\"why\": \"%s\", \"channel\": %d, \"bytes\": \"", first ? "" : ",", why, channel);
	hex(bytes);
	io::printf("\"}");
}

fn int main()
{
	char[64] payload;
	for (int i = 0; i < 64; i++) payload[i] = (char)(i * 7 + 3);
	io::printf("{\n  \"version\": \"%08x\",\n  \"peer_version\": \"%08x\",\n  \"valid\": [", lmp::VERSION, lmp::PEER_VERSION);
	bool first = true;
	for (int t = 1; t < (int)lmp::SPECS.len; t++)
	{
		lmp::Msg m = { .type = (lmp::MsgType)t };
		String schema = lmp::SPECS[t].schema;
		int field;
		foreach (letter : schema)
		{
			switch (letter)
			{
				case 'p':
					m.payload = payload[:(t * 5) % 64];
				case 'l':
					m.list_len = t % 5 + 1;
					for (int i = 0; i < m.list_len; i++) m.list[i] = value(t, 20 + i, 'q');
				default:
					m.f[field] = value(t, field, letter);
					field++;
			}
		}
		m.flags = (char)(t * 37);
		emit(&m, first);
		first = false;
		// The same type with empty payload and list, and zero fields.
		lmp::Msg empty = { .type = (lmp::MsgType)t };
		emit(&empty, false);
	}
	// A COVERED preview batch: flag 0x80 | element size 5, three elements.
	lmp::Msg batch = lmp::msg(lmp::MsgType.PREVIEW, 7, 0x0000_0001_0000_0002, 1, 42);
	batch.flags = (char)(0x80 | 5);
	batch.payload = payload[:15];
	emit(&batch, false);
	io::printf("\n  ],\n  \"invalid\": [");
	char[lmp::PACKET_CEILING] out;
	lmp::Msg hello = lmp::msg(lmp::MsgType.HELLO, 2, 40000, 0x00040408);
	int n = lmp::encode(&hello, out[..]);
	reject("wrong channel", lmp::CHANNEL_EVENTS, out[:n], true);
	reject("truncated body", lmp::CHANNEL_CONTROL, out[:n - 1], false);
	reject("short envelope", lmp::CHANNEL_CONTROL, out[:3], false);
	char[16] trailing;
	trailing[:n] = out[:n];
	trailing[n] = 0;
	trailing[3] = (char)(n - 4 + 1);
	reject("trailing byte", lmp::CHANNEL_CONTROL, trailing[:n + 1], false);
	char[8] unknown = { 99, 0, 0, 0, 0, 0, 0, 0 };
	reject("unknown type", lmp::CHANNEL_CONTROL, unknown[:4], false);
	char[4] none = { 0, 0, 0, 0 };
	reject("type zero", lmp::CHANNEL_CONTROL, none[..], false);
	lmp::Msg renew = { .type = lmp::MsgType.RENEW, .list_len = 1 };
	n = lmp::encode(&renew, out[..]);
	out[4] = 17;
	reject("list longer than 16", lmp::CHANNEL_CONTROL, out[:n], false);
	lmp::Msg submit = lmp::msg(lmp::MsgType.SUBMIT, 1, 2, 3);
	submit.payload = payload[:4];
	n = lmp::encode(&submit, out[..]);
	out[n - 6] = 0x04;
	out[n - 5] = 0x01;
	reject("payload length over 1024", lmp::CHANNEL_EVENTS, out[:n], false);
	io::printf("\n  ]\n}\n");
	return 0;
}
