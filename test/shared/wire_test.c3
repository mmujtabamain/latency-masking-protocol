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
	for (int i = 0; i < world.count; i++) world.boxes[i] = { i + 1, 70.0f + i, 80, shared::box_color(i + 1) };
	char[shared::MAX_SNAPSHOT] bytes;
	int size = shared::encode_snapshot(&world, 0x100000002, bytes[..]);
	assert(size == shared::MAX_SNAPSHOT);
	assert(bytes[3] == 1 && bytes[7] == 1 && bytes[11] == 2);
	WorldState received;
	long ack;
	assert(shared::decode_snapshot(bytes[..], &received, &ack));
	assert(ack == 0x100000002 && received.count == shared::MAX_CLIENTS);
	assert(received.boxes[31].x == 101 && received.boxes[31].color == shared::box_color(32));
	world.count = 1;
	world.boxes[0].x = 400.5f;
	size = shared::encode_snapshot(&world, 8, bytes[..]);
	assert(shared::decode_snapshot(bytes[:size], &received, &ack));
	assert(received.count == 1 && received.boxes[0].x == 400.5f && received.tick == 42 && ack == 8);
}

fn void malformed_snapshots_do_not_mutate_state() @test
{
	WorldState world = { .tick = 42, .self_id = 1, .count = 2 };
	world.boxes[0] = { 1, 70, 80, shared::box_color(1) };
	world.boxes[1] = world.boxes[0];
	char[shared::MAX_SNAPSHOT] bytes;
	int size = shared::encode_snapshot(&world, 1, bytes[..]);
	WorldState received = { .self_id = 42 };
	long ack = 99;
	assert(!shared::decode_snapshot(bytes[:size], &received, &ack));
	assert(!shared::decode_snapshot(bytes[:size - 1], &received, &ack));
	assert(!shared::decode_snapshot(bytes[:0], &received, &ack));
	bytes[3] = 3;
	assert(!shared::decode_snapshot(bytes[:28], &received, &ack));
	bytes[3] = 1;
	bytes[24] = 0;
	assert(!shared::decode_snapshot(bytes[:28], &received, &ack));
	assert(received.self_id == 42 && ack == 99);
}
