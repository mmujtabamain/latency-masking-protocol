package com.mmujtabamain.lmpnetplay.lmp;

import java.util.HashMap;
import java.util.Map;

/**
 * Decides when a publisher's sequence may be covered (spec 7.2): only once the server's own state
 * for that publisher was evaluated for broadcast. Receiving an action is not enough, because the
 * application may broadcast less often than it ticks (Minecraft: players every second tick).
 */
public final class CoverageGate {
	/** Told which sequence a publisher's broadcast state now includes. */
	public interface Sink {
		void covered(int publisher, long sequence);
	}

	private final Map<Integer, Long> received = new HashMap<>();
	private final Map<Integer, Long> evaluated = new HashMap<>();
	private final Map<Integer, Long> covered = new HashMap<>();

	/** The publisher's action {@code sequence} was applied to the server's state. */
	public void received(int publisher, long sequence) {
		received.merge(publisher, sequence, Math::max);
	}

	/** The publisher's state is being broadcast now, with everything received so far. */
	public void broadcast(int publisher) {
		Long sequence = received.get(publisher);
		if (sequence != null) evaluated.put(publisher, sequence);
	}

	/** Reports each publisher's newly covered sequence once. Call after the broadcasts were sent. */
	public void drain(Sink sink) {
		evaluated.forEach((publisher, sequence) -> {
			Long before = covered.get(publisher);
			if (before != null && before >= sequence) return;
			covered.put(publisher, sequence);
			sink.covered(publisher, sequence);
		});
		evaluated.clear();
	}

	public void remove(int publisher) {
		received.remove(publisher);
		evaluated.remove(publisher);
		covered.remove(publisher);
	}

	public void clear() {
		received.clear();
		evaluated.clear();
		covered.clear();
	}
}
