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
extern fn int lmp_send(void* host, int slot, int channel, char* bytes, usz length, int reliable);
extern fn void lmp_drop(void* host, int slot);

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
	return lmp_send(self.handle, slot, channel, bytes.ptr, bytes.len, (int)reliable) == 0;
}

fn void Host.flush(Host* self) => enet_host_flush(self.handle);
fn void Host.drop(Host* self, int slot) => lmp_drop(self.handle, slot);
fn void Host.close(Host* self) => enet_host_destroy(self.handle);
