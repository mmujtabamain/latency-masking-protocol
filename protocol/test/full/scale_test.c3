module lmp_test_scale;

import lmp;
import lmp_full;
import std::core::mem;

// Large synthetic membership: 10,000 sessions. Sampling never scans sessions: draws stay within
// 4q per request, memberships cost O(1) to add and remove, and results are bounded by the
// candidate limit for small groups, skewed groups and one global group alike.

const int SESSIONS = 10_000;

fn void run_population(int groups, bool skewed, bool global)
{
	Index index;
	index.init();
	defer index.free();
	Rng rng = { 99 };
	for (int s = 0; s < SESSIONS; s++)
	{
		ulong g;
		if (global)
		{
			g = 1;
		}
		else if (skewed)
		{
			// Half of all sessions share group 1; the rest spread over the others.
			g = s % 2 == 0 ? 1 : 2 + (ulong)rng.below((long)(groups - 1));
		}
		else
		{
			g = 1 + (ulong)rng.below((long)groups);
		}
		assert(index.add(s, g, lmp::ROLE_PUBLISH));
		assert(index.add(s, g, lmp::ROLE_SUBSCRIBE));
	}
	lmp_full::SampleStats stats;
	int[8] out;
	ulong[8] picked;
	int[] none = {};
	long found;
	for (int s = 0; s < SESSIONS; s += 7)
	{
		long before = stats.draws;
		int n = lmp_full::sample(&index, &rng, s, 8, 8, none, null, null, out[..], picked[..], &stats);
		assert(stats.draws - before <= 32, "session %d took %d draws", s, stats.draws - before);
		for (int i = 0; i < n; i++)
		{
			assert(out[i] != s);
			assert(index.shared_group(s, out[i]) != 0, "candidate %d is not relevant to %d", out[i], s);
		}
		found += n;
	}
	assert(found > 0);
	// Departures are O(memberships) and keep the index consistent.
	for (int s = 0; s < SESSIONS; s += 2) index.remove_session(s);
	for (int s = 1; s < SESSIONS; s += 50)
	{
		int n = lmp_full::sample(&index, &rng, s, 8, 8, none, null, null, out[..], picked[..], null);
		for (int i = 0; i < n; i++) assert(out[i] % 2 == 1, "a departed session was proposed");
	}
}

fn void ten_thousand_sessions_in_uniform_small_groups() @test
{
	run_population(1000, false, false);
}

fn void ten_thousand_sessions_in_skewed_groups() @test
{
	run_population(500, true, false);
}

fn void ten_thousand_sessions_in_one_global_group() @test
{
	run_population(1, false, true);
}

// One popular publisher: many subscribers, yet it receives at most its candidate limit.
fn void a_popular_publisher_gets_a_bounded_candidate_set() @test
{
	Index index;
	index.init();
	defer index.free();
	assert(index.add(0, 7, lmp::ROLE_PUBLISH));
	for (int s = 1; s < SESSIONS; s++) assert(index.add(s, 7, lmp::ROLE_SUBSCRIBE));
	Rng rng = { 3 };
	int[8] out;
	ulong[8] picked;
	int[] none = {};
	lmp_full::SampleStats stats;
	int n = lmp_full::sample(&index, &rng, 0, 8, 8, none, null, null, out[..], picked[..], &stats);
	assert(n == 8 && stats.draws <= 32);
	// Subscribers never become candidates for each other through a shared subscription.
	assert(lmp_full::sample(&index, &rng, 5, 8, 8, none, null, null, out[..], picked[..], null) == 0);
}

fn void membership_limits_are_enforced_per_session() @test
{
	Index index;
	index.init();
	defer index.free();
	for (ulong g = 1; g <= lmp::MAX_GROUPS_PER_SESSION; g++) assert(index.add(0, g, lmp::ROLE_SUBSCRIBE));
	assert(index.add(0, 1000, lmp::ROLE_SUBSCRIBE) == 0);
	assert(index.add(0, 1000, lmp::ROLE_PUBLISH) != 0);
	// A repeated grant issues a fresh generation.
	ulong first = index.generation(0, 1, lmp::ROLE_SUBSCRIBE);
	assert(index.add(0, 1, lmp::ROLE_SUBSCRIBE) > first);
}
