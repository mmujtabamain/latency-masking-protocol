package com.mmujtabamain.lmpnetplay.action;

import java.util.ArrayDeque;

/** Matches ordered vanilla swings with the same player's preview stream. */
public final class SwingTracker {
	private record Pending(long sequence, long deadline) {}
	private final ArrayDeque<Pending> previews = new ArrayDeque<>();
	private long lastSequence;
	private int counter;
	private long vanillaUntil, vanillaCoverage;

	public boolean preview(long sequence, int swings, long coverage, long now, long expiry) {
		if (sequence <= lastSequence || sequence <= coverage) return false;
		// After a gap the change may belong to an already settled action.
		boolean changed = lastSequence > 0 && lastSequence + 1 == sequence && counter != swings;
		lastSequence = sequence;
		counter = swings;
		if (!changed) return false;
		if (vanillaUntil > now && vanillaCoverage == coverage) {
			vanillaUntil = 0;
			return false;
		}
		prune(coverage, now);
		previews.addLast(new Pending(sequence, now + expiry));
		return true;
	}

	public boolean consumeEcho(long coverage, long now, long expiry) {
		prune(coverage, now);
		if (previews.pollFirst() != null) return true;
		// Vanilla can win the race, especially with a server relay.
		vanillaCoverage = coverage;
		vanillaUntil = now + expiry;
		return false;
	}

	private void prune(long coverage, long now) {
		while (!previews.isEmpty() && (previews.peek().sequence <= coverage || previews.peek().deadline <= now))
			previews.removeFirst();
	}
}
