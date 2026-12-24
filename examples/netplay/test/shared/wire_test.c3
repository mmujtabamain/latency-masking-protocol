module test_shared_wire;

import shared;

fn void input_history_requires_valid_directions_and_sequence() @test
{
	MoveInput[2] sent = { { -1, 0 }, { 1, 1 } };
	MoveInput[2] received;
	long sequence;
	char[shared::INPUT_HEADER + 2] bytes;
	assert(shared::encode_inputs(1, sent[..], bytes[..]) == 0);
	assert(shared::encode_inputs(7, sent[..], bytes[..]) == bytes.len);
	assert(shared::decode_inputs(bytes[..], received[..], &sequence) == 2);
	assert(sequence == 7 && received[0].dx == -1 && received[1].dy == 1);
	assert(!shared::decode_inputs(bytes[:8], received[..], &sequence));
	bytes[8] = 9;
	assert(!shared::decode_inputs(bytes[..], received[..], &sequence));
	sent[0].dx = -2;
	assert(!shared::encode_inputs(7, sent[..], bytes[..]));
}

fn void snapshots_are_independent_and_big_endian() @test
{
	WorldState world = { .tick = 42, .self_id = 1, .count = shared::MAX_CLIENTS };
	for (int i = 0; i < world.count; i++) world.boxes[i] = { i + 1, 70.0f + i, 80, shared::box_color(i + 1), 7 };
	world.boxes[0].coverage = 0x100000002;
	char[shared::MAX_SNAPSHOT] bytes;
	int size = shared::encode_snapshot(&world, bytes[..]);
	assert(size == shared::MAX_SNAPSHOT && size == 524);
	assert(bytes[3] == 1 && bytes[11] == 42 && bytes[23] == 1 && bytes[27] == 2);
	WorldState received;
	long ack;
	assert(shared::decode_snapshot(bytes[..], &received, &ack));
	assert(ack == 0x100000002 && received.count == shared::MAX_CLIENTS);
	assert(received.boxes[31].x == 101 && received.boxes[31].color == shared::box_color(32));
	assert(received.boxes[31].coverage == 7);
	world.count = 1;
	world.boxes[0].x = 400.5f;
	world.boxes[0].coverage = 8;
	size = shared::encode_snapshot(&world, bytes[..]);
	assert(shared::decode_snapshot(bytes[:size], &received, &ack));
	assert(received.count == 1 && received.boxes[0].x == 400.5f && received.tick == 42 && ack == 8);
}

fn void malformed_snapshots_do_not_mutate_state() @test
{
	WorldState world = { .tick = 42, .self_id = 1, .count = 2 };
	world.boxes[0] = { 1, 70, 80, shared::box_color(1), 1 };
	world.boxes[1] = world.boxes[0];
	char[shared::MAX_SNAPSHOT] bytes;
	int size = shared::encode_snapshot(&world, bytes[..]);
	WorldState received = { .self_id = 42 };
	long ack = 99;
	assert(!shared::decode_snapshot(bytes[:size], &received, &ack));
	assert(!shared::decode_snapshot(bytes[:size - 1], &received, &ack));
	assert(!shared::decode_snapshot(bytes[:0], &received, &ack));
	// A recipient that has no record of its own, a zero player ID and a negative coverage.
	bytes[3] = 3;
	assert(!shared::decode_snapshot(bytes[:28], &received, &ack));
	bytes[3] = 1;
	bytes[20] = 0x80;
	assert(!shared::decode_snapshot(bytes[:28], &received, &ack));
	bytes[20] = 0;
	bytes[15] = 0;
	assert(!shared::decode_snapshot(bytes[:28], &received, &ack));
	assert(received.self_id == 42 && ack == 99);
}
