module game;

import enet;
import shared;
import std::time;
import std::time::clock;

// One upstream ENet association to the authoritative server. No GUI state lives here, so the
// interactive client, the headless bot and the release probe share the same transport path.
struct Connection
{
	enet::Host host;
	int id;
	long sent;
	long applied;
	long tick;
	Clock deadline;
}

fn bool Connection.open(Connection* self, String name, int port)
{
	self.deadline = clock::now() + time::ms(shared::CLIENT_TIMEOUT_MS);
	return self.host.open(name, port, 1, shared::CHANNELS, false, shared::PROTOCOL_VERSION);
}

fn void Connection.close(Connection* self)
{
	self.host.drop(0);
	self.host.close();
}

fn bool Connection.send(Connection* self, long sequence, MoveInput[] inputs)
{
	char[shared::INPUT_HEADER + shared::INPUT_HISTORY] bytes;
	int count = shared::encode_inputs(sequence, inputs, bytes[..]);
	if (!count || !self.host.send(0, shared::INPUT_CHANNEL, bytes[:count], false)) return false;
	self.sent = sequence;
	self.host.flush();
	return true;
}

enum ReceiveStatus
{
	WAITING,
	SNAPSHOT,
	FAILED,
}

fn ReceiveStatus Connection.receive(Connection* self, WorldState* world, uint timeout = 2)
{
	enet::Event event;
	int kind = self.host.poll(&event, timeout);
	if (kind < 0 || kind == enet::DISCONNECT || clock::now() > self.deadline) return ReceiveStatus.FAILED;
	if (kind != enet::RECEIVE) return ReceiveStatus.WAITING;
	// LMP control and preview traffic is not for the movement-only connection.
	if (event.channel > shared::SNAPSHOT_CHANNEL) return ReceiveStatus.WAITING;
	long ack;
	if (event.channel != shared::SNAPSHOT_CHANNEL ||
		!shared::decode_snapshot(event.bytes[:event.data], world, &ack) ||
		(self.id && self.id != world.self_id) || ack < self.applied || ack > self.sent) return ReceiveStatus.FAILED;
	if (world.tick <= self.tick) return ReceiveStatus.WAITING;
	self.tick = world.tick;
	self.id = world.self_id;
	self.applied = ack;
	self.deadline = clock::now() + time::ms(shared::CLIENT_TIMEOUT_MS);
	return ReceiveStatus.SNAPSHOT;
}

fn BoxState* local_box(WorldState* world)
{
	int index = world.box_index(world.self_id);
	return index < 0 ? null : &world.boxes[index];
}
