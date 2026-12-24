module enet @link(env::WIN32, "ws2_32", "winmm");

const int CONNECT = 1;
const int DISCONNECT = 2;
const int RECEIVE = 3;

struct Event
{
	int slot;
	int channel;
	uint data; // Connect data, disconnect reason, or received byte count.
	char[1200] bytes;
}

extern fn int enet_initialize();
extern fn void enet_deinitialize();
extern fn void enet_host_destroy(void* host);
extern fn void enet_host_flush(void* host);
extern fn void* lmp_open(char* name, usz length, int port, int peers, int channels, int server, uint version);
extern fn int lmp_poll(void* host, int* slot, int* channel, uint* data, char* buffer, usz capacity, uint timeout);
extern fn int lmp_send(void* host, int slot, int channel, char* bytes, usz length, int delivery);
extern fn void lmp_drop(void* host, int slot);
extern fn void* lmp_listen(int peers, int channels, int* port);
extern fn int lmp_connect(void* host, uint ipv4, int port, int channels, uint data);
extern fn int lmp_peer_address(void* host, int slot, uint* ipv4, int* port);
extern fn int lmp_peer_rtt(void* host, int slot, uint* rtt, uint* variance);
extern fn int lmp_peer_connected(void* host, int slot);
extern fn int lmp_wait(void* a, void* b, uint timeout);
extern fn int lmp_receive_delay(void* host, uint delay_us);
extern fn int lmp_impair(void* host, int port, uint delay_us, uint jitter_us, uint loss_ppm);
extern fn void lmp_impair_seed(ulong seed);
extern fn void lmp_impair_stats(ulong* dropped, ulong* delayed, ulong* overflow);
extern fn int lmp_impair_capacity(int capacity);
extern fn long lmp_impair_pump();
extern fn void lmp_host_traffic(void* host, uint* sent, uint* received, uint* packets_sent, uint* packets_received);

struct Traffic
{
	long sent;
	long received;
	long packets_sent;
	long packets_received;
}

const int UNRELIABLE_SEQUENCED = 0;
const int UNRELIABLE_UNSEQUENCED = 1;
const int RELIABLE = 2;

struct Host
{
	void* handle;
}

fn bool Host.open(Host* self, String name, int port, int peers, int channels, bool server, uint version)
{
	self.handle = lmp_open(name.ptr, name.len, port, peers, channels, (int)server, version);
	return self.handle != null;
}

fn int Host.poll(Host* self, Event* event, uint timeout = 0)
{
	return lmp_poll(self.handle, &event.slot, &event.channel, &event.data, &event.bytes[0], event.bytes.len, timeout);
}

fn bool Host.send(Host* self, int slot, int channel, char[] bytes, bool reliable)
{
	return lmp_send(self.handle, slot, channel, bytes.ptr, bytes.len, reliable ? RELIABLE : UNRELIABLE_SEQUENCED) == 0;
}

fn bool Host.deliver(Host* self, int slot, int channel, char[] bytes, int delivery)
{
	return lmp_send(self.handle, slot, channel, bytes.ptr, bytes.len, delivery) == 0;
}

// Binds a host to an ephemeral port on every interface and reports the port.
fn bool Host.listen(Host* self, int peers, int channels, int* port)
{
	self.handle = lmp_listen(peers, channels, port);
	return self.handle != null;
}

// Starts a connection from this host; returns the slot or -1.
fn int Host.connect(Host* self, uint ipv4, int port, int channels, uint data)
{
	return lmp_connect(self.handle, ipv4, port, channels, data);
}

fn bool Host.address(Host* self, int slot, uint* ipv4, int* port) => lmp_peer_address(self.handle, slot, ipv4, port) == 0;

fn bool Host.rtt(Host* self, int slot, uint* rtt, uint* variance) => lmp_peer_rtt(self.handle, slot, rtt, variance) == 0;

fn bool Host.connected(Host* self, int slot) => lmp_peer_connected(self.handle, slot) != 0;

fn bool Host.is_open(Host* self) => self.handle != null;

// Adds the host's transport totals since the last call (bytes with headers, UDP datagrams).
fn void Host.add_traffic(Host* self, Traffic* total)
{
	if (!self.handle) return;
	uint sent;
	uint received;
	uint packets_sent;
	uint packets_received;
	lmp_host_traffic(self.handle, &sent, &received, &packets_sent, &packets_received);
	total.sent += sent;
	total.received += received;
	total.packets_sent += packets_sent;
	total.packets_received += packets_received;
}

// Seeded delay, jitter and loss beneath ENet for datagrams this host sends to `port` (0: all).
fn bool Host.receive_delay(Host* self, uint delay_us)
	=> self.handle != null && lmp_receive_delay(self.handle, delay_us) == 0;

fn bool Host.impair(Host* self, int port, uint delay_us, uint jitter_us, uint loss_ppm)
	=> self.handle != null && lmp_impair(self.handle, port, delay_us, jitter_us, loss_ppm) == 0;

// Waits until either host has datagrams or the timeout passes. `other` may be closed.
fn void wait(Host* a, Host* other, uint timeout)
{
	(void)lmp_wait(a.handle, other && other.handle ? other.handle : null, timeout);
}

fn void Host.flush(Host* self) => enet_host_flush(self.handle);
fn void Host.drop(Host* self, int slot) => lmp_drop(self.handle, slot);
fn void Host.close(Host* self)
{
	if (self.handle) enet_host_destroy(self.handle);
	self.handle = null;
}
