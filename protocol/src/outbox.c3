module lmp;

import std::core::mem;

// Encoded messages waiting for the transport adapter. A connection handle is chosen by the
// adapter: on a client, UPSTREAM is the server and peers use other handles.
const int UPSTREAM = 0;

struct Out
{
	int conn;
	int channel;
	int length;
	char[PACKET_CEILING] bytes;
}

struct Outbox
{
	Out* items;
	int capacity;
	int head;
	int count;
	long dropped;
}

fn void Outbox.init(&self, int capacity)
{
	self.items = mem::new_array(Out, capacity).ptr;
	self.capacity = capacity;
	self.head = 0;
	self.count = 0;
}

fn void Outbox.free(&self)
{
	if (self.items) mem::free(self.items);
	self.items = null;
}

fn int Outbox.space(&self) => self.capacity - self.count;

fn bool Outbox.push(&self, int conn, Msg* m)
{
	if (self.count == self.capacity)
	{
		self.dropped++;
		return false;
	}
	Out* out = &self.items[(self.head + self.count) % self.capacity];
	int length = encode(m, out.bytes[..]);
	if (!length)
	{
		self.dropped++;
		return false;
	}
	out.conn = conn;
	out.channel = msg_channel(m.type);
	out.length = length;
	self.count++;
	return true;
}

// Removes and returns the oldest message, or null.
fn Out* Outbox.pop(&self)
{
	if (!self.count) return null;
	Out* out = &self.items[self.head];
	self.head = (self.head + 1) % self.capacity;
	self.count--;
	return out;
}
