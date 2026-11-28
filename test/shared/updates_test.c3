module test_shared_updates;

import shared;
import std::core::dstring;

fn void motion_accepts_heartbeats_and_bounded_pixel_deltas() @test
{
	int id;
	MoveInput[2] deltas;
	assert(shared::wire_decode_motion("1", &id, deltas[..]) == 0 && id == 1);
	assert(shared::wire_decode_motion("1 7 -5 3 0", &id, deltas[..]) == 2);
	assert(deltas[0].dx == 7 && deltas[0].dy == -5 && deltas[1].dx == 3);
	assert(shared::wire_decode_motion("1 8 0", &id, deltas[..]) < 0);
}

fn void delta_updates_reconstruct_movement_and_membership() @test
{
	WorldState previous = { .self_id = 1, .count = 2 };
	previous.boxes[0] = { 1, 70, 80, shared::box_color(1) };
	previous.boxes[1] = { 2, 175, 80, shared::box_color(2) };
	WorldState world = previous;
	world.boxes[0].x += 5;
	world.boxes[0].y -= 2;
	world.boxes[1] = { 3, 280, 80, shared::box_color(3) };

	DString encoded = {};
	shared::wire_encode_update(&world, &previous, 5, false, &encoded);
	String body = encoded.str_view();
	assert(body.starts_with("D 1 5\n- 2\nM 1 5 -2\n+ 3 280 80 "));

	long ack;
	assert(shared::wire_decode_update(body, &previous, &ack));
	assert(ack == 5 && previous.count == 2);
	assert(previous.boxes[0].x == 75 && previous.boxes[0].y == 78);
	assert(previous.box_index(2) == -1 && previous.box_index(3) >= 0);

	assert(!shared::wire_decode_update("D 1 6\nM 1 2 0\nM 2 1 0\n", &previous, &ack));
	assert(previous.boxes[0].x == 75 && ack == 5);
}

fn void coordinate_checkpoints_replace_the_delta_baseline() @test
{
	WorldState previous = { .self_id = 1, .count = 1 };
	previous.boxes[0] = { 1, 70, 80, shared::box_color(1) };
	WorldState world = previous;
	world.boxes[0].x = 200;
	DString encoded = {};
	shared::wire_encode_update(&world, &previous, 60, true, &encoded);
	assert(encoded.str_view().starts_with("S 1 60\n+ 1 200 80 "));

	long ack;
	assert(shared::wire_decode_update(encoded.str_view(), &previous, &ack));
	assert(ack == 60 && previous.boxes[0].x == 200);
}
