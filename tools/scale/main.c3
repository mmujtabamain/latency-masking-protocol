module scale;

import lmp;
import lmp_full;
import std::io;
import std::time;
import std::time::clock;
import std::core::mem;

// Discovery scale harness: the in-memory membership index and bounded sampler with stub
// endpoints, at 10 to 10,000 sessions, beyond the 32-player demo world (which is not resized).
// Each line of output is one JSON record per population and distribution.

enum Shape
{
	UNIFORM,             // small groups of about eight
	SKEWED,              // half of all sessions in one group, the rest spread
	POPULAR_PUBLISHER,   // one publisher, everyone else subscribes to it
	POPULAR_SUBSCRIBER,  // one subscriber follows 64 groups that everyone else publishes in
	GLOBAL,              // one group, everyone publishes and subscribes
}

fn String Shape.name(self)
{
	switch (self)
	{
		case UNIFORM: return "uniform";
		case SKEWED: return "skewed";
		case POPULAR_PUBLISHER: return "popular_publisher";
		case POPULAR_SUBSCRIBER: return "popular_subscriber";
		case GLOBAL: return "global";
	}
}

fn void populate(Index* index, Rng* rng, int n, Shape shape)
{
	switch (shape)
	{
		case UNIFORM:
			long groups = n / 8 > 0 ? n / 8 : 1;
			for (int s = 0; s < n; s++)
			{
				ulong g = 1 + (ulong)rng.below(groups);
				(void)index.add(s, g, lmp::ROLE_PUBLISH);
				(void)index.add(s, g, lmp::ROLE_SUBSCRIBE);
			}
		case SKEWED:
			long rest = n / 16 > 1 ? n / 16 : 1;
			for (int s = 0; s < n; s++)
			{
				ulong g = s % 2 == 0 ? 1 : 2 + (ulong)rng.below(rest);
				(void)index.add(s, g, lmp::ROLE_PUBLISH);
				(void)index.add(s, g, lmp::ROLE_SUBSCRIBE);
			}
		case POPULAR_PUBLISHER:
			(void)index.add(0, 7, lmp::ROLE_PUBLISH);
			for (int s = 1; s < n; s++) (void)index.add(s, 7, lmp::ROLE_SUBSCRIBE);
		case POPULAR_SUBSCRIBER:
			for (ulong g = 1; g <= lmp::MAX_GROUPS_PER_SESSION; g++) (void)index.add(0, g, lmp::ROLE_SUBSCRIBE);
			for (int s = 1; s < n; s++) (void)index.add(s, 1 + (ulong)rng.below(lmp::MAX_GROUPS_PER_SESSION), lmp::ROLE_PUBLISH);
		case GLOBAL:
			for (int s = 0; s < n; s++)
			{
				(void)index.add(s, 1, lmp::ROLE_PUBLISH);
				(void)index.add(s, 1, lmp::ROLE_SUBSCRIBE);
			}
	}
}

fn void run(int n, Shape shape, int requested, ulong seed)
{
	Index index;
	index.init();
	defer index.free();
	Rng rng = { seed };
	Clock built = clock::now();
	populate(&index, &rng, n, shape);
	long build_us = (long)(clock::now() - built) / 1000;
	long memberships;
	for (int s = 0; s < n; s++) memberships += index.of(s).len();
	lmp_full::SampleStats stats;
	int[lmp::MAX_LIST / 2] out;
	ulong[lmp::MAX_LIST / 2] groups;
	int[] none = {};
	long requests;
	long found;
	long full;
	long empty;
	long max_draws;
	long candidate_bytes;
	int stride = n > 2000 ? n / 2000 : 1;
	Clock started = clock::now();
	for (int s = 0; s < n; s += stride)
	{
		long before = stats.draws;
		int k = lmp_full::sample(&index, &rng, s, requested, requested, none, null, null, out[..], groups[..], &stats);
		if (stats.draws - before == 0 && k == 0) continue; // not a publisher
		requests++;
		found += k;
		if (k == requested) full++;
		if (k == 0) empty++;
		if (stats.draws - before > max_draws) max_draws = stats.draws - before;
		// Control bytes of the reply the server would send: the candidate list.
		Msg reply = lmp::msg(MsgType.CANDIDATES, 1);
		for (int i = 0; i < k; i++)
		{
			reply.list[reply.list_len++] = (ulong)out[i] + 1;
			reply.list[reply.list_len++] = groups[i];
		}
		char[lmp::PACKET_CEILING] bytes;
		candidate_bytes += lmp::encode(&reply, bytes[..]);
	}
	long elapsed_us = (long)(clock::now() - started) / 1000;
	// Departure cost: removing every session is O(memberships).
	Clock departing = clock::now();
	for (int s = 0; s < n; s++) index.remove_session(s);
	long depart_us = (long)(clock::now() - departing) / 1000;
	io::printfn("{\"sessions\":%d,\"shape\":\"%s\",\"requested\":%d,\"memberships\":%d,\"build_us\":%d,\"requests\":%d,\"mean_found\":%.2f,\"full_share\":%.3f,\"empty_share\":%.3f,\"mean_draws\":%.2f,\"max_draws\":%d,\"rejected\":%d,\"empty_group_draws\":%d,\"us_per_request\":%.2f,\"reply_bytes\":%.1f,\"depart_us\":%d}",
		n, shape.name(), requested, memberships, build_us, requests, requests ? (double)found / requests : 0,
		requests ? (double)full / requests : 0, requests ? (double)empty / requests : 0,
		requests ? (double)stats.draws / requests : 0, max_draws, stats.rejected, stats.empty_groups,
		requests ? (double)elapsed_us / requests : 0, requests ? (double)candidate_bytes / requests : 0, depart_us);
}

fn int main(String[] args)
{
	int[4] populations = { 10, 100, 1000, 10_000 };
	Shape[5] shapes = { Shape.UNIFORM, Shape.SKEWED, Shape.POPULAR_PUBLISHER, Shape.POPULAR_SUBSCRIBER, Shape.GLOBAL };
	int requested = 8;
	if (args.len == 2) requested = args[1].to_int() ?? 8;
	if (requested < 1 || requested > lmp::MAX_LIST / 2)
	{
		io::eprintfn("usage: scale [candidates 1..%d]", lmp::MAX_LIST / 2);
		return 1;
	}
	foreach (n : populations)
	{
		foreach (shape : shapes) run(n, shape, requested, (ulong)n * 31 + (ulong)shape.ordinal);
	}
	return 0;
}
