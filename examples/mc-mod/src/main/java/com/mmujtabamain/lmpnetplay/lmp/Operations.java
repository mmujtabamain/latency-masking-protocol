package com.mmujtabamain.lmpnetplay.lmp;

import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * The receiving half of LMP's decided operations (spec 7.1, 9.8), for any kind of action: each
 * operation of a publisher is shown at most once and settled at most once, whichever of the
 * preview (direct or relayed) and the server's decision arrives first, and completed once the
 * server's results are all there. Knows nothing about what
 * an operation means: that is the {@link Handler}'s.
 */
public final class Operations {
	public enum Outcome { ACCEPTED, REJECTED, EXPIRED }

	/** What the application plugs in. */
	public interface Handler {
		/** A preview to show now. Whether it becomes visible is the application's to remember. */
		void preview(long publisher, long sequence, byte[] payload);

		/**
		 * The server's decision, or none in time. After ACCEPTED its results arrive on the same
		 * ordered path until {@link #complete}: what was already shown must not be played again.
		 * After REJECTED and EXPIRED no result follows, and {@link #complete} is not called.
		 */
		void settle(long publisher, long sequence, Outcome outcome);

		/** Every result of an accepted operation has arrived: the server's state stands. */
		void complete(long publisher, long sequence);
	}

	/** Unsettled operations kept per publisher; more are not shown early. */
	public static final int LIMIT = 32;

	private static final class Publisher {
		final TreeMap<Long, Long> pending = new TreeMap<>();   // previewed, undecided: sequence to deadline
		final TreeMap<Long, Long> arriving = new TreeMap<>();  // accepted, results not complete
		long settled; // every sequence up to this one is decided: a watermark, so nothing replays
	}

	private final Map<Long, Publisher> publishers = new HashMap<>();
	private final Handler handler;
	private final long expiry;
	public long shown, duplicates, late, dropped, accepted, rejected, expired;

	public Operations(Handler handler, long expiry) {
		this.handler = handler;
		this.expiry = expiry;
	}

	void preview(long publisher, long sequence, byte[] payload, long now) {
		if (sequence <= 0 || payload.length == 0) return;
		Publisher p = publishers.computeIfAbsent(publisher, k -> new Publisher());
		if (sequence <= p.settled) {
			late++;
			return;
		}
		if (p.pending.containsKey(sequence)) {
			duplicates++;
			return;
		}
		if (p.pending.size() >= LIMIT) {
			dropped++;
			return;
		}
		shown++;
		p.pending.put(sequence, now + expiry);
		handler.preview(publisher, sequence, payload);
	}

	/** The server's decision. It decides a publisher's operations in order, each once. */
	void decided(long publisher, long sequence, boolean accept, long now) {
		Publisher p = publishers.computeIfAbsent(publisher, k -> new Publisher());
		if (sequence <= p.settled) {
			duplicates++;
			return;
		}
		// Anything older was passed over by the server: it will get no decision any more.
		while (!p.pending.isEmpty() && p.pending.firstKey() < sequence) expire(publisher, p.pending.pollFirstEntry().getKey());
		boolean previewed = p.pending.remove(sequence) != null;
		p.settled = sequence;
		if (accept) accepted++;
		else rejected++;
		if (accept && previewed) p.arriving.put(sequence, now + expiry);
		handler.settle(publisher, sequence, accept ? Outcome.ACCEPTED : Outcome.REJECTED);
	}

	/** COVERAGE of the operation stream: all results up to {@code sequence} were sent before this. */
	void completed(long publisher, long sequence) {
		Publisher p = publishers.get(publisher);
		if (p == null) return;
		while (!p.arriving.isEmpty() && p.arriving.firstKey() <= sequence) handler.complete(publisher, p.arriving.pollFirstEntry().getKey());
	}

	private void expire(long publisher, long sequence) {
		expired++;
		handler.settle(publisher, sequence, Outcome.EXPIRED);
	}

	void service(long now) {
		publishers.forEach((id, p) -> {
			while (!p.arriving.isEmpty() && now >= p.arriving.firstEntry().getValue()) handler.complete(id, p.arriving.pollFirstEntry().getKey());
			while (!p.pending.isEmpty() && now >= p.pending.firstEntry().getValue()) {
				long sequence = p.pending.pollFirstEntry().getKey();
				p.settled = Math.max(p.settled, sequence);
				expire(id, sequence);
			}
		});
	}

	/** The publisher is no longer relevant: what is pending goes, the watermark stays. */
	void release(long publisher) {
		Publisher p = publishers.get(publisher);
		if (p == null) return;
		while (!p.arriving.isEmpty()) handler.complete(publisher, p.arriving.pollFirstEntry().getKey());
		while (!p.pending.isEmpty()) {
			long sequence = p.pending.pollFirstEntry().getKey();
			p.settled = Math.max(p.settled, sequence);
			expire(publisher, sequence);
		}
	}

	void releaseAll() {
		for (long id : publishers.keySet().toArray(Long[]::new)) release(id);
	}

	/** The publisher's session ended. */
	void forget(long publisher) {
		release(publisher);
		publishers.remove(publisher);
	}

	public int pending() {
		return publishers.values().stream().mapToInt(p -> p.pending.size() + p.arriving.size()).sum();
	}
}
