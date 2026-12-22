module lmp;

import std::core::mem;

// Deterministic in-memory datagram network and fake clock for tests and the scale harness.
// Endpoints are small integers. Every directed link has a seeded delay, jitter and loss profile.
// Reliable channels never lose packets and keep per-link, per-channel order; unreliable ones may
// lose, duplicate and reorder them, exactly as a hostile-but-honest network would.

struct Rng
{
	ulong state;
}

fn ulong Rng.next(&self)
{
	self.state += 0x9E3779B97F4A7C15;
	ulong z = self.state;
	z = (z ^ (z >> 30)) * 0xBF58476D1CE4E5B9;
	z = (z ^ (z >> 27)) * 0x94D049BB133111EB;
	return z ^ (z >> 31);
}

fn long Rng.below(&self, long n) => n <= 0 ? 0 : (long)(self.next() % (ulong)n);
fn double Rng.unit(&self) => (double)(self.next() >> 11) / (double)(1ul << 53);

struct LinkProfile
{
	long delay;
	long jitter;
	double loss;
	double duplicate;
	bool down;
}

struct SimPacket
{
	long due;
	ulong order;
	int from;
	int to;
	int channel;
	int length;
	char[PACKET_CEILING] bytes;
}

const int SIM_ENDPOINTS = 64;
const int SIM_CHANNELS = 8;

struct SimNet
{
	Rng rng;
	long now;
	ulong order;
	SimPacket* packets;
	int capacity;
	int count;
	LinkProfile[SIM_ENDPOINTS][SIM_ENDPOINTS] links;
	long[SIM_ENDPOINTS][SIM_ENDPOINTS][SIM_CHANNELS] last_due;
	long sent;
	long delivered;
	long lost;
	long bytes;
}

fn void SimNet.init(&self, ulong seed, int capacity = 65536)
{
	*self = { .rng = { seed }, .capacity = capacity };
	self.packets = mem::new_array(SimPacket, capacity).ptr;
}

fn void SimNet.free(&self)
{
	if (self.packets) mem::free(self.packets);
	self.packets = null;
}

fn void SimNet.set(&self, int from, int to, LinkProfile profile) => self.links[from][to] = profile;

fn void SimNet.set_both(&self, int a, int b, LinkProfile profile)
{
	self.links[a][b] = profile;
	self.links[b][a] = profile;
}

fn void SimNet.queue(&self, int from, int to, int channel, char[] bytes, long due)
{
	if (self.count == self.capacity || bytes.len > PACKET_CEILING) return;
	SimPacket* p = &self.packets[self.count++];
	p.due = due;
	p.order = ++self.order;
	p.from = from;
	p.to = to;
	p.channel = channel;
	p.length = (int)bytes.len;
	if (bytes.len) p.bytes[:bytes.len] = bytes[..];
}

fn void SimNet.send(&self, int from, int to, int channel, char[] bytes)
{
	LinkProfile* link = &self.links[from][to];
	self.sent++;
	self.bytes += bytes.len;
	if (link.down) return;
	bool reliable = channel_delivery(channel) == Delivery.RELIABLE;
	if (!reliable && link.loss > 0 && self.rng.unit() < link.loss)
	{
		self.lost++;
		return;
	}
	long due = self.now + link.delay + (link.jitter ? self.rng.below(link.jitter + 1) : 0);
	if (reliable || channel_delivery(channel) == Delivery.UNRELIABLE_SEQUENCED)
	{
		long* last = &self.last_due[from][to][channel];
		if (due < *last) due = *last;
		*last = due;
	}
	self.queue(from, to, channel, bytes, due);
	if (!reliable && link.duplicate > 0 && self.rng.unit() < link.duplicate)
	{
		self.queue(from, to, channel, bytes, due + self.rng.below(link.jitter + 1));
	}
}

// Takes the next packet due at or before `until`, ordered by due time then send order.
fn bool SimNet.next(&self, long until, SimPacket* out)
{
	int best = -1;
	for (int i = 0; i < self.count; i++)
	{
		SimPacket* p = &self.packets[i];
		if (p.due > until) continue;
		if (best < 0 || p.due < self.packets[best].due ||
			(p.due == self.packets[best].due && p.order < self.packets[best].order)) best = i;
	}
	if (best < 0) return false;
	*out = self.packets[best];
	self.packets[best] = self.packets[--self.count];
	if (out.due > self.now) self.now = out.due;
	self.delivered++;
	return true;
}

fn bool SimNet.idle(&self) => self.count == 0;
