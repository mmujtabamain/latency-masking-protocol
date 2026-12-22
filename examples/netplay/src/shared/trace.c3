module shared;

import std::io;
import std::time;
import std::time::clock;

// Structured JSON-lines traces on the machine's monotonic clock. CLOCK_MONOTONIC is shared by
// every process on one machine, so traces from a server and several bots line up without
// clock synchronisation. Across machines only receiver-local differences are meaningful.
struct Trace
{
	File file;
	bool open;
	String role;
	int run;
}

fn long now_us() => (long)clock::now() / 1000;

fn long clock_us(Clock at) => (long)at / 1000;

fn bool Trace.start(Trace* self, String path, String role)
{
	if (!path.len) return true;
	File? file = file::open(path, "w");
	if (catch file) return false;
	self.file = file;
	self.open = true;
	self.role = role;
	return true;
}

fn void Trace.stop(Trace* self)
{
	if (!self.open) return;
	(void)self.file.close();
	self.open = false;
}

// Every record starts with the monotonic time in microseconds and the event name; the caller
// supplies the remaining JSON members, already formatted.
fn void Trace.event(Trace* self, long at_us, String name, String format = "", args...)
{
	if (!self.open) return;
	if (format.len)
	{
		(void)io::fprintf(&self.file, "{\"t\":%d,\"ev\":\"%s\",", at_us, name);
		(void)io::fprintf(&self.file, format, ...args);
		(void)io::fprintn(&self.file, "}");
	}
	else
	{
		(void)io::fprintfn(&self.file, "{\"t\":%d,\"ev\":\"%s\"}", at_us, name);
	}
}

fn void Trace.flush(Trace* self)
{
	if (self.open) (void)self.file.flush();
}
