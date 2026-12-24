module server;

import shared;
import std::time;

// Capacity covers the entire configurable processing delay plus packet history.
const int QUEUE_SIZE = shared::TICK_RATE * shared::MAX_DELAY_MS / 1000 + 2 * shared::INPUT_HISTORY;

struct Command
{
	long sequence;
	MoveInput direction;
	Clock due;
}

struct Commands
{
	Command[QUEUE_SIZE] queue;
	int head;
	int count;
	long received;
	long applied;
	double wait_us; // smoothed time from a command becoming due to its consumption
}

fn bool Commands.receive(Commands* self, char[] bytes, Clock due)
{
	MoveInput[shared::INPUT_HISTORY] inputs;
	long sequence;
	int count = shared::decode_inputs(bytes, inputs[..], &sequence);
	if (!count) return false;
	foreach (i, direction : inputs[:count])
	{
		long number = sequence - count + 1 + i;
		if (number <= self.received) continue;
		if (self.count == QUEUE_SIZE) return false;
		int tail = (self.head + self.count) % QUEUE_SIZE;
		self.queue[tail] = { number, direction, due };
		self.received = number;
		self.count++;
	}
	return true;
}

fn MoveInput Commands.consume(Commands* self, Clock now)
{
	if (!self.count || self.queue[self.head].due > now) return {};
	// After a stall, discard obsolete history instead of accelerating the player.
	while (self.count > shared::INPUT_HISTORY &&
		self.queue[(self.head + shared::INPUT_HISTORY) % QUEUE_SIZE].due <= now)
	{
		self.head = (self.head + 1) % QUEUE_SIZE;
		self.count--;
	}
	// Acknowledge ready idle samples without queuing a new keypress behind them.
	while (self.count && self.queue[self.head].due <= now)
	{
		Command command = self.queue[self.head];
		self.head = (self.head + 1) % QUEUE_SIZE;
		self.count--;
		self.applied = command.sequence;
		double waited = (double)(now - command.due) / 1000.0;
		self.wait_us += 0.05 * (waited - self.wait_us);
		if (command.direction.dx || command.direction.dy) return command.direction;
	}
	return {};
}
