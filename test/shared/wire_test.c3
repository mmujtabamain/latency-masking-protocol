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
	int dx;
	int dy;
	assert(shared::wire_decode_input("4 -1 1", &id, &dx, &dy));
	assert(id == 4);
	assert(dx == -1);
	assert(dy == 1);

	assert(!shared::wire_decode_input("4 2 0", &id, &dx, &dy));
	assert(!shared::wire_decode_input("4 0", &id, &dx, &dy));
	assert(!shared::wire_decode_input("-1 0 0", &id, &dx, &dy));
}
