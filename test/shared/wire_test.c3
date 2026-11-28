module test_shared_wire;

import shared;
import std::core::dstring;

fn void state_round_trips_over_the_wire() @test
{
	WorldState state;
	state.self_id = 3;
	state.count = 2;
	state.boxes[0] = { .id = 3, .x = 120, .y = 80, .color = 0x3B82F6FF };
	state.boxes[1] = { .id = 7, .x = 300, .y = 200, .color = 0xEF4444FF };

	DString body = { };
	shared::wire_encode_state(&state, &body);

	WorldState decoded;
	assert(shared::wire_decode_state(body.str_view(), &decoded));
	assert(decoded.self_id == 3);
	assert(decoded.count == 2);
	assert(decoded.boxes[0].id == 3);
	assert(decoded.boxes[0].x == 120);
	assert(decoded.boxes[0].y == 80);
	assert(decoded.boxes[0].color == 0x3B82F6FF);
	assert(decoded.boxes[1].id == 7);
	assert(decoded.boxes[1].color == 0xEF4444FF);
}

fn void input_payloads_are_validated() @test
{
	int id;
	MoveInput[2] inputs;
	assert(shared::wire_decode_input("4 -1 1", &id, inputs[..]) == 1);
	assert(id == 4);
	assert(inputs[0].dx == -1 && inputs[0].dy == 1);

	assert(shared::wire_decode_input("4 2 0", &id, inputs[..]) == 0);
	assert(shared::wire_decode_input("4 0", &id, inputs[..]) == 0);
	assert(shared::wire_decode_input("-1 0 0", &id, inputs[..]) == 0);
	assert(shared::wire_decode_input("4 0 1 bad 0", &id, inputs[..]) == 0);
	assert(shared::wire_decode_input("4 0 1 0 1 0 1", &id, inputs[..]) == 0);
}

fn void input_batches_preserve_order_at_world_bounds() @test
{
	MoveInput[2] sent = { { -1, 0 }, { 1, 1 } };
	String body = shared::wire_encode_input(4, sent[..]);
	int id;
	MoveInput[2] received;
	assert(shared::wire_decode_input(body, &id, received[..]) == 2 && id == 4);

	int x = shared::BOX_SIZE / 2;
	int y = shared::BOX_SIZE / 2;
	foreach (input : received) shared::apply_movement(&x, &y, input);
	assert(x == shared::BOX_SIZE / 2 + shared::MOVE_STEP);
	assert(y == shared::BOX_SIZE / 2 + shared::MOVE_STEP);
	assert(shared::wire_encode_input(4, sent[:0]) == "4 0 0");
}
