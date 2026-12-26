module lmp_test_codec;

import lmp;
import std::core::mem;

fn void round_trips_every_record_type() @test
{
	char[lmp::PACKET_CEILING] buffer;
	for (int t = 1; t < (int)lmp::SPECS.len; t++)
	{
		MsgType type  = (MsgType)t;
		Msg m         = lmp::msg(type, 1, 2, 3, 4, 5, 6, 7);
		String schema = lmp::SPECS[t].schema;
		// Keep every scalar within its declared width.
		int field;
		foreach (letter : schema)
		{
			switch (letter)
			{
				case 'b': m.f[field++] = 0xAB;
				case 'h': m.f[field++] = 0xBEEF;
				case 'w': m.f[field++] = 0xDEADBEEF;
				case 'q': m.f[field++] = 0x0102030405060708 + (ulong)field;
				default:
			}
		}
		char[3] payload = { 0, 0xFF, 0x80 };
		m.payload = payload[..];
		m.list_len = 3;
		m.list[0] = 9;
		m.list[1] = 0;
		m.list[2] = ulong::max;
		int length = lmp::encode(&m, buffer[..]);
		assert(length > 0, "type %d did not encode", t);
		Msg back;
		assert(lmp::decode(buffer[:length], lmp::msg_channel(type), &back), "type %d did not decode", t);
		assert(back.type == type);
		for (int i = 0; i < field; i++) assert(back.f[i] == m.f[i]);
		if (schema.contains("p")) assert(back.payload.len == 3 && back.payload[0] == 0 && back.payload[1] == 0xFF);
		if (schema.contains("l")) assert(back.list_len == 3 && back.list[2] == ulong::max);
	}
}

fn void empty_and_binary_payloads_survive() @test
{
	char[lmp::PACKET_CEILING] buffer;
	Msg m      = lmp::msg(MsgType.SUBMIT, 1, 2);
	int length = lmp::encode(&m, buffer[..]);
	Msg back;
	assert(lmp::decode(buffer[:length], lmp::CHANNEL_EVENTS, &back) && back.payload.len == 0);
	char[lmp::MAX_PAYLOAD] big;
	for (int i = 0; i < big.len; i++) big[i] = (char)(i * 7);
	m.payload = big[..];
	length = lmp::encode(&m, buffer[..]);
	assert(length > 0 && length <= lmp::PACKET_CEILING);
	assert(lmp::decode(buffer[:length], lmp::CHANNEL_EVENTS, &back) && back.payload.len == lmp::MAX_PAYLOAD);
	assert(mem::equals(back.payload.ptr, (char*)&big, big.len));
}

fn void rejects_malformed_messages() @test
{
	char[lmp::PACKET_CEILING] buffer;
	Msg m           = lmp::msg(MsgType.VERDICT, 5, 0, 1, 2, 3);
	char[4] payload = { 1, 2, 3, 4 };
	m.payload = payload[..];
	int length = lmp::encode(&m, buffer[..]);
	Msg back;
	assert(lmp::decode(buffer[:length], lmp::CHANNEL_EVENTS, &back));
	// Wrong channel for the type.
	assert(!lmp::decode(buffer[:length], lmp::CHANNEL_PREVIEW, &back));
	// Truncated and trailing data.
	assert(!lmp::decode(buffer[:length - 1], lmp::CHANNEL_EVENTS, &back));
	char[lmp::PACKET_CEILING] longer;
	longer[:length] = buffer[:length];
	assert(!lmp::decode(longer[:length + 1], lmp::CHANNEL_EVENTS, &back));
	// Unknown and zero types.
	buffer[0] = 250;
	assert(!lmp::decode(buffer[:length], lmp::CHANNEL_EVENTS, &back));
	buffer[0] = 0;
	assert(!lmp::decode(buffer[:length], lmp::CHANNEL_EVENTS, &back));
	// A payload length that runs past the end.
	length = lmp::encode(&m, buffer[..]);
	buffer[length - 6] = (char)0xFF;
	assert(!lmp::decode(buffer[:length], lmp::CHANNEL_EVENTS, &back));
	// Too short for an envelope.
	assert(!lmp::decode(buffer[:3], lmp::CHANNEL_EVENTS, &back));
}

fn void refuses_values_wider_than_their_field() @test
{
	char[lmp::PACKET_CEILING] buffer;
	Msg m = lmp::msg(MsgType.UNSUBSCRIBE, 7, 256);
	assert(lmp::encode(&m, buffer[..]) == 0);
	char[lmp::MAX_PAYLOAD + 1] big;
	Msg s = lmp::msg(MsgType.SUBMIT, 1, 2);
	s.payload = big[..];
	assert(lmp::encode(&s, buffer[..]) == 0);
	Msg l = lmp::msg(MsgType.RENEW);
	l.list_len = lmp::MAX_LIST + 1;
	assert(lmp::encode(&l, buffer[..]) == 0);
	char[8] small;
	Msg c = lmp::msg(MsgType.SUBMIT, 1, 2);
	assert(lmp::encode(&c, small[..]) == 0);
}

fn void zero_and_maximum_identifiers_round_trip() @test
{
	char[lmp::PACKET_CEILING] buffer;
	Msg m      = lmp::msg(MsgType.PREVIEW, ulong::max, 0, ulong::max, 1);
	int length = lmp::encode(&m, buffer[..]);
	Msg back;
	assert(lmp::decode(buffer[:length], lmp::CHANNEL_PREVIEW, &back));
	assert(back.f[0] == ulong::max && back.f[1] == 0 && back.f[2] == ulong::max);
	OpId id = { back.f[1], back.f[2], back.f[3] };
	assert(!id.valid());
}

fn void configuration_defaults_are_valid_and_checked() @test
{
	Config c = lmp::default_config();
	assert(c.valid());
	c.candidate_cap = c.outgoing_cap - 1;
	assert(!c.valid());
	c = lmp::default_config();
	c.retain_saving = c.enter_saving + 1;
	assert(!c.valid());
	c = lmp::default_config();
	c.physical_cap = c.outgoing_cap + c.incoming_cap + 1;
	assert(!c.valid());
}

// A replacement admission carries the full 64-bit grant it replaces; a wider estimate is refused
// instead of being truncated, and the refusal is counted by the outbox.
fn void replacement_admissions_carry_a_full_grant_id() @test
{
	char[lmp::PACKET_CEILING] buffer;
	Msg ask = lmp::msg(MsgType.ADMIT_ASK, 7, 0xAB0E651200000002, 5, 123_000, 0xAB0E651200000009);
	ask.flags = 1;
	int n = lmp::encode(&ask, buffer[..]);
	assert(n > 0);
	Msg back;
	assert(lmp::decode(buffer[:n], lmp::CHANNEL_CONTROL, &back));
	assert(back.flags == 1 && back.f[4] == 0xAB0E651200000009 && back.f[3] == 123_000);
	Outbox box;
	box.init(4);
	defer box.free();
	Msg wide = lmp::msg(MsgType.ADMIT_ASK, 7, 1, 5, 0x1_0000_0000, 0);
	assert(!box.push(0, &wide));
	assert(box.dropped == 1 && box.count == 0);
}

fn void element_digest_is_sha256() @test
{
	char[3] abc     = { 'a', 'b', 'c' };
	char[32] digest = lmp::element_digest(abc[..]);
	char[32] expected = {
		0xba,
		0x78,
		0x16,
		0xbf,
		0x8f,
		0x01,
		0xcf,
		0xea,
		0x41,
		0x41,
		0x40,
		0xde,
		0x5d,
		0xae,
		0x22,
		0x23,
		0xb0,
		0x03,
		0x61,
		0xa3,
		0x96,
		0x17,
		0x7a,
		0x9c,
		0xb4,
		0x10,
		0xff,
		0x61,
		0xf2,
		0x00,
		0x15,
		0xad,
	};
	assert(mem::equals((char*)&digest, (char*)&expected, 32));
	assert(lmp::DIGEST_SIZE == 32);
}

fn void verdict_carries_acceptance_and_digest() @test
{
	char[lmp::PACKET_CEILING] buffer;
	char[32] digest;
	for (int i = 0; i < 32; i++) digest[i] = (char)(i + 1);
	Msg accepted = lmp::msg(MsgType.VERDICT, 3, 100, 7, 1);
	accepted.payload = digest[..];
	int n = lmp::encode(&accepted, buffer[..]);
	Msg back;
	assert(lmp::decode(buffer[:n], lmp::CHANNEL_EVENTS, &back));
	assert(back.f[0] == 3 && back.f[1] == 100 && back.f[2] == 7 && back.f[3] == 1 && back.payload.len == 32);
	Msg rejected = lmp::msg(MsgType.VERDICT, 3, 100, 8, 0);
	n = lmp::encode(&rejected, buffer[..]);
	assert(lmp::decode(buffer[:n], lmp::CHANNEL_EVENTS, &back));
	assert(back.f[3] == 0 && back.payload.len == 0);
}