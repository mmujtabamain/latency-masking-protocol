module shared;

import enet;
import std::io;

// Scheduled network impairment for trials. A spec reads
//     <host>[:<port>][@<start ms>]=<delay ms>[/<jitter ms>[/<loss %>]]
// where host is upstream, peer or server; port selects one destination (0 or absent: every
// destination without a rule of its own). Entries apply in start order, each replacing the
// rule for its host and port, so a ramp or a mid-run outage is a list of specs.

enum ImpairHost : char
{
	UPSTREAM,
	PEER,
	SERVER,
}

struct ImpairStep
{
	ImpairHost host;
	int port;
	long start_us;
	uint delay_us;
	uint jitter_us;
	uint loss_ppm;
	bool applied;
}

const int MAX_IMPAIR_STEPS = 64;

struct Impairments
{
	ImpairStep[MAX_IMPAIR_STEPS] steps;
	int count;
}

fn bool parse_number(String text, double* out)
{
	if (!text.len) return false;
	*out = text.to_double() ?? -1;
	return *out >= 0;
}

fn bool Impairments.add(&self, String spec)
{
	if (self.count == MAX_IMPAIR_STEPS) return false;
	sz eq = spec.index_of_char('=') ?? spec.len;
	if (eq == spec.len) return false;
	String target = spec[:eq];
	String values = spec[eq + 1..];
	ImpairStep step;
	sz at = target.index_of_char('@') ?? target.len;
	if (at < target.len)
	{
		double start;
		if (!parse_number(target[at + 1..], &start)) return false;
		step.start_us = (long)(start * 1000);
		target = target[:at];
	}
	sz colon = target.index_of_char(':') ?? target.len;
	if (colon < target.len)
	{
		step.port = target[colon + 1..].to_int() ?? -1;
		if (step.port < 0 || step.port > 65535) return false;
		target = target[:colon];
	}
	switch (target)
	{
		case "upstream": step.host = ImpairHost.UPSTREAM;
		case "peer": step.host = ImpairHost.PEER;
		case "server": step.host = ImpairHost.SERVER;
		default: return false;
	}
	double[3] parts;
	int n;
	while (values.len && n < 3)
	{
		sz slash = values.index_of_char('/') ?? values.len;
		if (!parse_number(values[:slash], &parts[n++])) return false;
		values = slash < values.len ? values[slash + 1..] : "";
	}
	if (!n || values.len || parts[2] > 100) return false;
	step.delay_us = (uint)(parts[0] * 1000);
	step.jitter_us = (uint)(parts[1] * 1000);
	step.loss_ppm = (uint)(parts[2] * 10_000);
	self.steps[self.count++] = step;
	return true;
}

// Applies every step whose start has passed for `host`; elapsed is microseconds since the trial began.
fn void Impairments.apply(&self, ImpairHost host, enet::Host* target, long elapsed, Trace* trace = null)
{
	if (!target.is_open()) return;
	for (int i = 0; i < self.count; i++)
	{
		ImpairStep* s = &self.steps[i];
		if (s.applied || s.host != host || s.start_us > elapsed) continue;
		s.applied = true;
		if (!target.impair(s.port, s.delay_us, s.jitter_us, s.loss_ppm))
		{
			io::eprintn("Impairment table is full.");
			continue;
		}
		if (trace) trace.event(now_us(), "impair", "\"host\":%d,\"port\":%d,\"delay_us\":%d,\"jitter_us\":%d,\"loss_ppm\":%d",
			(int)host, s.port, s.delay_us, s.jitter_us, s.loss_ppm);
	}
}
