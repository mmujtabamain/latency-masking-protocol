module test_client_prediction;

import game;
import shared;
import std::time;

fn void prediction_and_replay_use_the_same_step_at_walls() @test
{
	Prediction prediction = { .position = { 978, 100 } };
	Clock at = (Clock)time::sec(1).to_nano();
	assert(prediction.push({ 1, 0 }, at));
	assert(prediction.position.x == 979);
	assert(prediction.push({ -1, 0 }, at + shared::TICK));
	assert(prediction.position.x == 975.5f);
	prediction.reconcile({ 979, 100 }, 1);
	assert(prediction.position.x == 975.5f);
	prediction.reconcile({ 975.5f, 100 }, 2);
	assert(prediction.position.x == 975.5f);
}

fn void delayed_commands_include_recent_unconfirmed_history() @test
{
	Prediction prediction = { .position = { 100, 100 } };
	Clock at = (Clock)time::sec(1).to_nano();
	assert(prediction.push({ 1, 0 }, at + time::ms(100)));
	assert(prediction.push({}, at + time::ms(33)));
	assert(prediction.position.x == 103.5f);
	MoveInput[shared::INPUT_HISTORY] batch;
	long newest;
	assert(prediction.batch(0, at + time::ms(99), batch[..], &newest) == 0);
	assert(prediction.batch(0, at + time::ms(100), batch[..], &newest) == 2);
	assert(newest == 2 && batch[0].dx == 1 && batch[1].dx == 0);
	prediction.reconcile({ 103.5f, 100 }, 1);
	assert(prediction.push({ -1, 0 }, at + time::ms(110)));
	assert(prediction.batch(2, at + time::ms(110), batch[..], &newest) == 2);
	assert(newest == 3 && batch[0].dx == 0 && batch[1].dx == -1);
}

fn void prediction_history_wraps_without_losing_new_commands() @test
{
	Prediction prediction = { .position = { 100, 100 } };
	Clock now = (Clock)0;
	for (int i = 0; i < game::PENDING; i++) assert(prediction.push({}, now));
	assert(!prediction.push({}, now));
	prediction.reconcile({ 100, 100 }, game::PENDING);
	assert(prediction.push({ 0, -1 }, now));
	assert(prediction.position.y == 96.5f);
}

fn void remote_interpolation_uses_ticks_and_ids_across_packet_loss() @test
{
	SnapshotHistory history;
	WorldState state = { .tick = 2, .count = 2 };
	state.boxes[0] = { 1, 100, 100, 1, 0 };
	state.boxes[1] = { 2, 200, 200, 1, 0 };
	Clock start = (Clock)time::sec(1).to_nano();
	history.record(&state, start);
	state.tick = 6;
	state.boxes[1] = state.boxes[0];
	state.boxes[0] = { 2, 214, 200, 1, 0 };
	history.record(&state, start + 4 * shared::TICK);
	assert(history.sample(&state.boxes[0], start + 6 * shared::TICK).x == 207);
	assert(history.sample(&state.boxes[0], start + 10 * shared::TICK).x == 214);
}
