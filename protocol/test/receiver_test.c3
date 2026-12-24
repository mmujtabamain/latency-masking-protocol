module lmp_test_receiver;

import lmp;
import std::core::mem;

// Records receiver events so tests can assert what the application was told.
struct Recorder
{
	Event[64] events;
	int count;
}

fn void record(void* context, Event* e)
{
	Recorder* r = (Recorder*)context;
	if (r.count < r.events.len)
	{
		r.events[r.count] = *e;
		r.events[r.count].payload = {};
		r.count++;
	}
}

fn int Recorder.count_of(&self, EventType type)
{
	int n;
	for (int i = 0; i < self.count; i++) if (self.events[i].type == type) n++;
	return n;
}

fn Event* Recorder.last(&self) => &self.events[self.count - 1];

const ulong STREAM = 9;
const ulong A = 100;
const ulong B = 200;

fn StreamRx* ready_stream(Recorder* r, Policy policy = Policy.SPECULATIVE)
{
	StreamRx* rx = mem::new(StreamRx);
	rx.init(STREAM, policy, lmp::SEC, null, { &record, r });
	ulong[2] sessions = { A, B };
	ulong[2] through = { 0, 0 };
	rx.install_baseline(0, sessions[..], through[..], 0);
	r.count = 0;
	return rx;
}

fn void free_stream(StreamRx* rx)
{
	rx.free();
	mem::free(rx);
}

fn OpId op(ulong session, ulong sequence) => { session, STREAM, sequence };

// Trace 1: preview then identical canonical commits once.
fn void identical_canonical_commits_its_preview_once() @test
{
	Recorder r;
	StreamRx* rx = ready_stream(&r);
	defer free_stream(rx);
	char[2] bytes = { 4, 2 };
	assert(rx.on_preview(op(A, 1), bytes[..], 1, 10));
	rx.on_canonical(1, Outcome.ACCEPTED, op(A, 1), bytes[..], 50);
	assert(r.count == 2 && r.events[1].type == EventType.DELIVER && r.events[1].matched && !r.events[1].changed);
	assert(r.events[1].lead == 40);
	assert(rx.pending_count == 0 && rx.metrics.matched == 1);
	// A late copy of the preview is suppressed.
	assert(!rx.on_preview(op(A, 1), bytes[..], 1, 60));
	assert(rx.metrics.late == 1);
}

fn void canonical_first_then_preview_is_suppressed() @test
{
	Recorder r;
	StreamRx* rx = ready_stream(&r);
	defer free_stream(rx);
	char[1] bytes = { 1 };
	rx.on_canonical(1, Outcome.ACCEPTED, op(A, 1), bytes[..], 5);
	assert(r.count == 1 && !r.events[0].matched);
	assert(!rx.on_preview(op(A, 1), bytes[..], 1, 6));
	assert(rx.pending_count == 0);
}

fn void changed_bytes_replace_the_preview() @test
{
	Recorder r;
	StreamRx* rx = ready_stream(&r);
	defer free_stream(rx);
	char[1] preview = { 1 };
	char[2] canonical = { 1, 1 };
	assert(rx.on_preview(op(A, 1), preview[..], 1, 0));
	rx.on_canonical(1, Outcome.TRANSFORMED, op(A, 1), canonical[..], 5);
	assert(r.last().type == EventType.DELIVER && r.last().changed && r.last().outcome == Outcome.TRANSFORMED);
	assert(rx.metrics.corrected == 1 && rx.pending_count == 0);
}

fn void rejection_removes_the_pending_entry() @test
{
	Recorder r;
	StreamRx* rx = ready_stream(&r);
	defer free_stream(rx);
	char[1] bytes = { 3 };
	assert(rx.on_preview(op(A, 1), bytes[..], 1, 0));
	rx.on_reject(op(A, 1), 5);
	assert(r.last().type == EventType.REJECT && r.last().matched);
	assert(rx.pending_count == 0 && rx.publishers[0].through == 1);
	assert(!rx.on_preview(op(A, 1), bytes[..], 1, 6));
}

fn void duplicates_never_extend_the_deadline_and_conflicts_await_the_server() @test
{
	Recorder r;
	StreamRx* rx = ready_stream(&r);
	defer free_stream(rx);
	char[1] bytes = { 3 };
	char[1] other = { 4 };
	assert(rx.on_preview(op(A, 1), bytes[..], 1, 0));
	assert(!rx.on_preview(op(A, 1), bytes[..], 1, 900_000));
	assert(!rx.on_preview(op(A, 1), other[..], 1, 900_000));
	assert(rx.metrics.duplicates == 1 && rx.metrics.conflicts == 1);
	int slot = rx.find(op(A, 1));
	assert(rx.pending[slot].deadline == lmp::SEC && rx.pending[slot].payload[0] == 3);
}

// Trace 2: B:7 appears before A:43 but the server commits A first.
fn void canonical_order_wins_over_arrival_order() @test
{
	Recorder r;
	StreamRx* rx = ready_stream(&r);
	defer free_stream(rx);
	char[1] a = { 'a' };
	char[1] b = { 'b' };
	assert(rx.on_preview(op(B, 1), b[..], 2, 0));
	assert(rx.on_preview(op(A, 1), a[..], 1, 1));
	int[8] order;
	assert(rx.pending_order(order[..]) == 2 && rx.pending[order[0]].id.session == B);
	rx.on_canonical(1, Outcome.ACCEPTED, op(A, 1), a[..], 5);
	rx.on_canonical(2, Outcome.ACCEPTED, op(B, 1), b[..], 6);
	assert(r.events[2].id.session == A && r.events[2].revision == 1);
	assert(r.events[3].id.session == B && r.events[3].revision == 2);
	assert(rx.pending_count == 0);
}

// Trace 3: an expired preview cannot be resurrected; a later acceptance still applies once.
fn void expired_preview_cannot_return_but_late_acceptance_applies() @test
{
	Recorder r;
	StreamRx* rx = ready_stream(&r);
	defer free_stream(rx);
	char[1] bytes = { 9 };
	assert(rx.on_preview(op(A, 1), bytes[..], 1, 0));
	rx.service(lmp::SEC);
	assert(r.last().type == EventType.EXPIRE && rx.pending_count == 0);
	assert(!rx.on_preview(op(A, 1), bytes[..], 1, lmp::SEC + 1));
	// The publisher is suspended until the server settles the expired sequence.
	assert(!rx.on_preview(op(A, 2), bytes[..], 1, lmp::SEC + 2));
	rx.on_canonical(1, Outcome.ACCEPTED, op(A, 1), bytes[..], lmp::SEC + 3);
	assert(r.last().type == EventType.DELIVER && !r.last().matched);
	assert(rx.on_preview(op(A, 2), bytes[..], 1, lmp::SEC + 4));
}

// Trace 4: an invented far-future operation never occupies state or moves a watermark.
fn void invented_operation_is_bounded_by_the_window() @test
{
	Recorder r;
	StreamRx* rx = ready_stream(&r);
	defer free_stream(rx);
	char[1] bytes = { 1 };
	assert(!rx.on_preview(op(A, 999), bytes[..], 1, 0));
	assert(rx.metrics.out_of_window == 1 && rx.pending_count == 0 && rx.publishers[0].through == 0);
	// Unknown publishers (no established coverage) are refused too.
	assert(!rx.on_preview(op(777, 1), bytes[..], 1, 0));
}

fn void revision_gap_suspends_and_baseline_restores() @test
{
	Recorder r;
	StreamRx* rx = ready_stream(&r);
	defer free_stream(rx);
	char[1] bytes = { 1 };
	rx.on_canonical(2, Outcome.ACCEPTED, op(A, 2), bytes[..], 0);
	assert(r.last().type == EventType.GAP && rx.recovering);
	assert(!rx.on_preview(op(B, 1), bytes[..], 2, 1));
	rx.on_canonical(3, Outcome.ACCEPTED, op(B, 1), bytes[..], 2);
	// Baseline at revision 1 covering A:1; buffered revisions 2 and 3 apply after it.
	ulong[2] sessions = { A, B };
	ulong[2] through = { 1, 0 };
	rx.install_baseline(1, sessions[..], through[..], 3);
	assert(!rx.recovering && rx.revision == 3);
	assert(rx.publisher(A, false).through == 2 && rx.publisher(B, false).through == 1);
}

fn void missing_revision_filled_in_order_drains_the_buffer() @test
{
	Recorder r;
	StreamRx* rx = ready_stream(&r);
	defer free_stream(rx);
	char[1] bytes = { 1 };
	rx.on_canonical(1, Outcome.ACCEPTED, op(A, 1), bytes[..], 0);
	rx.on_canonical(3, Outcome.ACCEPTED, op(A, 3), bytes[..], 0);
	rx.recovering = false; // recovery satisfied by retransmission in this case
	rx.on_canonical(2, Outcome.ACCEPTED, op(A, 2), bytes[..], 0);
	assert(rx.revision == 3 && rx.gap_count == 0);
}

fn void capacity_refuses_new_previews_and_keeps_confirmed_data() @test
{
	Recorder r;
	StreamRx* rx = ready_stream(&r);
	defer free_stream(rx);
	char[lmp::MAX_PAYLOAD] big;
	int stored;
	for (ulong i = 1; i <= 64; i++) if (rx.on_preview(op(A, i), big[..], 1, 0)) stored++;
	for (ulong i = 1; i <= 4; i++) if (rx.on_preview(op(B, i), big[..], 2, 0)) stored++;
	assert(stored == lmp::PENDING_BYTES_PER_STREAM / lmp::MAX_PAYLOAD);
	assert(rx.metrics.refused > 0 && rx.pending_bytes <= lmp::PENDING_BYTES_PER_STREAM);
}

fn void latest_state_supersedes_older_values() @test
{
	Recorder r;
	StreamRx* rx = ready_stream(&r, Policy.LATEST_STATE);
	defer free_stream(rx);
	char[1] one = { 1 };
	char[1] two = { 2 };
	assert(rx.on_preview(op(A, 1), one[..], 1, 0));
	assert(rx.on_preview(op(A, 2), two[..], 1, 1));
	assert(rx.pending_count == 1);
	assert(!rx.on_preview(op(A, 1), one[..], 1, 2));
	rx.on_canonical(5, Outcome.ACCEPTED, op(A, 2), two[..], 3);
	assert(rx.pending_count == 0 && rx.revision == 5);
	// An older revision is ignored.
	rx.on_canonical(4, Outcome.ACCEPTED, op(A, 1), one[..], 4);
	assert(rx.revision == 5);
}

fn void authoritative_streams_never_preview() @test
{
	Recorder r;
	StreamRx* rx = ready_stream(&r, Policy.AUTHORITATIVE);
	defer free_stream(rx);
	char[1] bytes = { 1 };
	assert(!rx.on_preview(op(A, 1), bytes[..], 1, 0));
}

fn void adaptive_expiry_follows_measured_leads() @test
{
	Recorder r;
	StreamRx* rx = ready_stream(&r);
	defer free_stream(rx);
	char[1] bytes = { 1 };
	for (ulong i = 1; i <= 8; i++)
	{
		long t = (long)i * 1000;
		assert(rx.on_preview(op(A, i), bytes[..], 1, t));
		rx.on_canonical(i, Outcome.ACCEPTED, op(A, i), bytes[..], t + 100_000);
	}
	assert(rx.expiry >= 250_000 && rx.expiry < lmp::SEC);
}

fn void coverage_window_tracks_contiguous_prefix() @test
{
	Coverage c = { .session = A, .known = true };
	assert(c.settle(2) && c.through == 0 && c.settled(2) && !c.settled(1));
	assert(c.settle(1) && c.through == 2);
	assert(!c.settle(2 + lmp::RESOLVED_WINDOW + 1));
	c.cover(10);
	assert(c.through == 10 && c.window == 0);
}

// COVERED: redundant batches store each sequence once; checkpoints settle everything covered.
fn void covered_batches_deduplicate_and_checkpoints_settle() @test
{
	Recorder r;
	CoveredRx rx;
	rx.init(STREAM, lmp::SEC, { &record, &r });
	defer rx.free();
	char[3] batch = { 5, 5, 3 };
	// No coverage yet: refused.
	assert(rx.on_batch(A, 3, 1, batch[..], 0) == 0);
	rx.on_checkpoint(A, 0, 0);
	assert(rx.on_batch(A, 3, 1, batch[..], 1) == 3);
	char[3] overlap = { 5, 3, 4 };
	assert(rx.on_batch(A, 4, 1, overlap[..], 2) == 1);
	assert(rx.contiguous(A) == 4 && rx.get(A, 4)[0] == 4);
	rx.on_checkpoint(A, 2, 3);
	assert(rx.contiguous(A) == 2 && rx.get(A, 2).len == 0 && rx.get(A, 3)[0] == 3);
	// Coverage past operations the server discarded still settles them.
	rx.on_checkpoint(A, 10, 4);
	assert(rx.contiguous(A) == 0 && rx.coverage(A) == 10);
	// Coverage never moves backwards.
	rx.on_checkpoint(A, 5, 5);
	assert(rx.coverage(A) == 10);
}

fn void covered_gap_stops_replay_until_filled() @test
{
	Recorder r;
	CoveredRx rx;
	rx.init(STREAM, lmp::SEC, { &record, &r });
	defer rx.free();
	rx.on_checkpoint(A, 0, 0);
	char[2] tail = { 1, 1 };
	assert(rx.on_batch(A, 5, 1, tail[..], 0) == 2);
	assert(rx.contiguous(A) == 0);
	char[3] head = { 2, 2, 2 };
	assert(rx.on_batch(A, 3, 1, head[..], 1) == 3);
	assert(rx.contiguous(A) == 5);
}

fn void direct_covered_profile_does_not_suspend_on_missing_checkpoints() @test
{
	Recorder r;
	CoveredRx rx;
	rx.init(STREAM, lmp::SEC, { &record, &r });
	rx.direct = true;
	defer rx.free();
	char[1] one = { 1 };
	assert(rx.on_batch(A, 1, 1, one[..], 0) == 1);
	// No checkpoint arrives for several expiry windows; direct preview keeps accepting.
	rx.service(3 * lmp::SEC);
	assert(rx.metrics.suspended == 0);
	assert(rx.on_batch(A, 2, 1, one[..], 3 * lmp::SEC + 1) == 1);
	assert(r.count_of(EventType.DISCARD) == 0);
	rx.on_checkpoint(A, 2, 3 * lmp::SEC + 2);
	assert(rx.metrics.suspended == 0);
}

fn void covered_expiry_and_missing_checkpoints_suspend() @test
{
	Recorder r;
	CoveredRx rx;
	rx.init(STREAM, lmp::SEC, { &record, &r });
	defer rx.free();
	rx.on_checkpoint(A, 0, 0);
	char[1] one = { 1 };
	assert(rx.on_batch(A, 1, 1, one[..], 0) == 1);
	rx.service(lmp::SEC + 1);
	assert(r.count_of(EventType.EXPIRE) == 1);
	// No checkpoint within the window: suspended until the next checkpoint.
	assert(rx.on_batch(A, 2, 1, one[..], lmp::SEC + 2) == 0);
	rx.on_checkpoint(A, 1, lmp::SEC + 3);
	assert(rx.on_batch(A, 2, 1, one[..], lmp::SEC + 4) == 1);
	// Invented far-future batches are out of window.
	assert(rx.on_batch(A, 100_000, 1, one[..], lmp::SEC + 5) == 0);
	assert(rx.metrics.out_of_window == 1);
	// Malformed element sizes are ignored.
	char[3] odd = { 1, 2, 3 };
	assert(rx.on_batch(A, 9, 2, odd[..], lmp::SEC + 6) == 0);
}

// Every permutation of two previews and their two canonical events ends with each operation
// applied once and no overlay left, recovering through a baseline when the order had a gap.
fn void all_permutations_of_preview_and_decision_converge() @test
{
	int[4] order = { 0, 1, 2, 3 };
	int permutations;
	while (true)
	{
		Recorder r;
		StreamRx* rx = ready_stream(&r);
		char[1] a = { 1 };
		char[1] b = { 2 };
		foreach (step : order)
		{
			switch (step)
			{
				case 0: (void)rx.on_preview(op(A, 1), a[..], 1, 0);
				case 1: (void)rx.on_preview(op(A, 2), b[..], 1, 0);
				case 2: rx.on_canonical(1, Outcome.ACCEPTED, op(A, 1), a[..], 1);
				case 3: rx.on_canonical(2, Outcome.ACCEPTED, op(A, 2), b[..], 1);
			}
		}
		if (rx.recovering)
		{
			ulong[1] sessions = { A };
			ulong[1] through = { 1 };
			// The server's baseline at revision 1 contains A:1 and settles it.
			rx.install_baseline(1, sessions[..], through[..], 2);
		}
		assert(rx.revision == 2 && rx.pending_count == 0, "permutation %d %d %d %d", order[0], order[1], order[2], order[3]);
		int delivered_a;
		int delivered_b;
		for (int i = 0; i < r.count; i++)
		{
			if (r.events[i].type != EventType.DELIVER) continue;
			if (r.events[i].id.sequence == 1) delivered_a++;
			if (r.events[i].id.sequence == 2) delivered_b++;
		}
		assert(delivered_a <= 1 && delivered_b == 1);
		free_stream(rx);
		permutations++;
		// Next lexicographic permutation.
		int i = 2;
		while (i >= 0 && order[i] > order[i + 1]) i--;
		if (i < 0) break;
		int j = 3;
		while (order[j] < order[i]) j--;
		@swap(order[i], order[j]);
		int lo = i + 1;
		int hi = 3;
		while (lo < hi)
		{
			@swap(order[lo], order[hi]);
			lo++;
			hi--;
		}
	}
	assert(permutations == 24);
}
