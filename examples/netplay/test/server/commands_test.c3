module test_commands;

import server;
import shared;
import std::time;

fn void command_redundancy_recovers_loss_and_ignores_duplicates() @test
{
	Commands commands;
	Clock now = (Clock)time::sec(1).to_nano();
	MoveInput[3] inputs = { { 1, 0 }, { 0, -1 }, {} };
	char[shared::INPUT_HEADER + shared::INPUT_HISTORY] bytes;
	int size = shared::encode_inputs(3, inputs[..], bytes[..]);
	assert(commands.receive(bytes[:size], now));
	assert(commands.receive(bytes[:size], now));
	assert(commands.count == 3);
	assert(commands.consume(now).dx == 1 && commands.applied == 1);
	assert(commands.consume(now + shared::TICK).dy == -1 && commands.applied == 2);
	assert(commands.consume(now + 2 * shared::TICK).dy == 0 && commands.applied == 3);
	assert(commands.receive(bytes[:size], now));
	assert(commands.count == 0);
}

fn void processing_delay_and_missing_history_do_not_create_speed_bursts() @test
{
	Commands commands;
	Clock now = (Clock)time::sec(1).to_nano();
	MoveInput[2] inputs = { { 1, 0 }, { -1, 0 } };
	char[shared::INPUT_HEADER + shared::INPUT_HISTORY] bytes;
	int size = shared::encode_inputs(14, inputs[..], bytes[..]);
	assert(commands.receive(bytes[:size], now + shared::TICK));
	assert(commands.consume(now).dx == 0 && commands.applied == 0);
	assert(commands.consume(now + shared::TICK).dx == 1 && commands.applied == 13);
	assert(commands.consume(now + 2 * shared::TICK).dx == -1 && commands.applied == 14);
}

fn void idle_history_does_not_delay_a_keypress() @test
{
	Commands commands;
	Clock now = (Clock)time::sec(1).to_nano();
	MoveInput[3] inputs = { {}, {}, { 1, 0 } };
	char[shared::INPUT_HEADER + shared::INPUT_HISTORY] bytes;
	int size = shared::encode_inputs(3, inputs[..], bytes[..]);
	assert(commands.receive(bytes[:size], now));
	assert(commands.consume(now).dx == 1 && commands.applied == 3);
	assert(commands.consume(now + shared::TICK).dx == 0);
}
