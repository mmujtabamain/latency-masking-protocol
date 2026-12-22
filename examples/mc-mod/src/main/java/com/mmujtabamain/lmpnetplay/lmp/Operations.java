package com.mmujtabamain.lmpnetplay.lmp;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.TreeMap;

/**
 * The receiving half of LMP's decided operations (spec 7.1, 9.8), for any kind of action: each
 * operation of a publisher is shown at most once and settled at most once, whichever of the
 * preview (direct or relayed) and the server's decision arrives first. Knows nothing about what
 * an operation means: that is the {@link Handler}'s.
 */
public final class Operations {
	public enum Outcome { ACCEPTED, REJECTED, EXPIRED }

	/** What the application plugs in. */
	public interface Handler {
		/** Shows a preview now. Returns whether it became visible. */
		boolean show(long publisher, long sequence, byte[] payload);

		/**
		 * The operation is settled. {@code shown}: its preview was visible. For ACCEPTED the
		 * server's own result follows next on the same ordered path, and a shown one must not be
		 * played again.
		 */
		void settle(long publisher, long sequence, Outcome outcome, boolean shown);
	}

	/** Unsettled operations kept per publisher; more are not shown early. */
	public static final int LIMIT = 32;

	private record Pending(boolean shown, long deadline) {}

	private static final class Publisher {
		final TreeMap<Long, Pending> pending = new TreeMap<>();
		long settled; // every sequence up to this one is done: a watermark, so nothing replays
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
		boolean visible = handler.show(publisher, sequence, payload);
		if (visible) shown++;
		p.pending.put(sequence, new Pending(visible, now + expiry));
	}

	/** The server's decision. It decides a publisher's operations in order, each once. */
	void decided(long publisher, long sequence, boolean accept) {
		Publisher p = publishers.computeIfAbsent(publisher, k -> new Publisher());
		if (sequence <= p.settled) {
			duplicates++;
			return;
		}
		// Anything older was passed over by the server: it will get no decision any more.
		while (!p.pending.isEmpty() && p.pending.firstKey() < sequence) {
			Map.Entry<Long, Pending> old = p.pending.pollFirstEntry();
			expired++;
			handler.settle(publisher, old.getKey(), Outcome.EXPIRED, old.getValue().shown);
		}
		Pending own = p.pending.remove(sequence);
		p.settled = sequence;
		if (accept) accepted++;
		else rejected++;
		handler.settle(publisher, sequence, accept ? Outcome.ACCEPTED : Outcome.REJECTED, own != null && own.shown);
	}

	void service(long now) {
		publishers.forEach((id, p) -> {
			for (Iterator<Map.Entry<Long, Pending>> it = p.pending.entrySet().iterator(); it.hasNext(); ) {
				Map.Entry<Long, Pending> e = it.next();
				if (now < e.getValue().deadline) continue;
				it.remove();
				p.settled = Math.max(p.settled, e.getKey());
				expired++;
				handler.settle(id, e.getKey(), Outcome.EXPIRED, e.getValue().shown);
			}
		});
	}

	/** The publisher is no longer relevant: what is pending goes, the watermark stays. */
	void release(long publisher) {
		Publisher p = publishers.get(publisher);
		if (p == null) return;
		while (!p.pending.isEmpty()) {
			Map.Entry<Long, Pending> e = p.pending.pollFirstEntry();
			p.settled = Math.max(p.settled, e.getKey());
			expired++;
			handler.settle(publisher, e.getKey(), Outcome.EXPIRED, e.getValue().shown);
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
		return publishers.values().stream().mapToInt(p -> p.pending.size()).sum();
	}
}
