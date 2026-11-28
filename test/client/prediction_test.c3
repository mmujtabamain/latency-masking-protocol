module test_client_prediction;

import client;
import shared;
import std::time;

fn void acknowledged_batch_preserves_newer_inputs_and_camera_motion() @test
{
	Prediction prediction;
	Clock at = (Clock)time::sec(1).to_nano();
	int edge = shared::WORLD_WIDTH - shared::BOX_SIZE / 2;
	int step = shared::MOVE_STEP;
	prediction.reset(edge - step, 100, at);

	prediction.push({ step, 0 }, at);
	MoveInput[2] batch;
	int sent = prediction.copy_ready(batch[..], 0, at);
	assert(sent == 1 && batch[0].dx == step);

	// These steps were sampled after the request left the client.
	prediction.push({ step, 0 }, at + client::INPUT_INTERVAL);
	prediction.push({ -step, 0 }, at + 2 * client::INPUT_INTERVAL);
	Clock halfway = at + 2 * client::INPUT_INTERVAL + client::INPUT_INTERVAL / 2;
	Position before = prediction.position_at(halfway);
	assert(before.x > (float)(edge - step) && before.x < (float)edge);

	prediction.reconcile(edge, 100, sent, halfway);
	assert(prediction.count == 2 && prediction.x == edge - step);
	assert(prediction.position_at(halfway).x == before.x);
	assert(prediction.position_at(at + 3 * client::INPUT_INTERVAL).x == (float)(edge - step));
	assert(prediction.copy_ready(batch[..], 0, halfway) == 2);
	assert(batch[0].dx == step && batch[1].dx == -step);
}

fn void correction_interpolates_from_the_current_camera_position() @test
{
	Prediction prediction;
	Clock at = (Clock)time::sec(1).to_nano();
	prediction.reset(100, 100, at);
	prediction.push({ shared::MOVE_STEP, 0 }, at);
	Clock halfway = at + client::INPUT_INTERVAL / 2;
	Position before = prediction.position_at(halfway);
	assert(before.x > 100 && before.x < 100 + shared::MOVE_STEP);

	prediction.reconcile(100, 100, 1, halfway);
	assert(prediction.count == 0);
	assert(prediction.position_at(halfway).x == before.x);
	assert(prediction.position_at(halfway + client::INPUT_INTERVAL).x == 100);
	assert(prediction.needs_frame(halfway));
	assert(!prediction.needs_frame(halfway + client::INPUT_INTERVAL));
}

fn void release_eases_to_a_stop_and_sending_delay_preserves_delta_order() @test
{
	Prediction prediction;
	Clock at = (Clock)time::sec(1).to_nano();
	prediction.reset(100, 100, at);

	MoveInput velocity = { shared::MOVE_STEP, 0 };
	int[4] expected = { 5, 3, 1, 0 };
	foreach (step : expected)
	{
		velocity = client::ease_velocity(velocity, {});
		assert(velocity.dx == step);
	}

	prediction.push({ 3, 0 }, at, time::ms(100));
	prediction.push({ 1, 0 }, at + time::ms(33));
	assert(prediction.x == 104);
	MoveInput[2] batch;
	assert(prediction.copy_ready(batch[..], 0, at + time::ms(99)) == 0);
	assert(prediction.copy_ready(batch[..], 0, at + time::ms(100)) == 2);
	assert(batch[0].dx == 3 && batch[1].dx == 1);
	assert(prediction.copy_ready(batch[..], 1, at + time::ms(100)) == 1 && batch[0].dx == 1);
}
