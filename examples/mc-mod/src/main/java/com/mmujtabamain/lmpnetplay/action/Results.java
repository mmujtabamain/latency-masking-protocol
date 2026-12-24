package com.mmujtabamain.lmpnetplay.action;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * What was shown early for each operation, until the real server's results have replaced it.
 * Free of Minecraft: {@code O} is an operation, {@code P} a place, {@code S} its state.
 *
 * <p>Events (sounds, particles, swings) are matched: one that was shown is skipped once when the
 * server sends the same. Places are not matched but overruled: the server's state is what remains
 * when the last operation that touched a place is finished.
 */
public final class Results<O, P, S> {
	private static final class Place<O, S> {
		S truth;
		boolean answered; // the server's state changed since the last finish
		final Map<O, S> guesses = new LinkedHashMap<>();

		S shown() {
			S top = truth;
			for (S s : guesses.values()) top = s;
			return top;
		}
	}

	private final Map<O, List<String>> shown = new LinkedHashMap<>();
	private final Set<O> arriving = new HashSet<>();
	private final Map<P, Place<O, S>> places = new HashMap<>();
	public long matched, corrected;

	/** An event of this operation was shown. */
	public void event(O operation, String key) {
		shown.computeIfAbsent(operation, k -> new ArrayList<>()).add(key);
	}

	/** This operation shows {@code guess} at a place that so far had {@code now}. */
	public void place(O operation, P at, S now, S guess) {
		Place<O, S> p = places.computeIfAbsent(at, k -> {
			Place<O, S> fresh = new Place<>();
			fresh.truth = now;
			return fresh;
		});
		p.guesses.remove(operation); // the newest guess is on top
		p.guesses.put(operation, guess);
	}

	/** The server accepted the operation: its results arrive from now on. */
	public void arriving(O operation) {
		arriving.add(operation);
	}

	/** The server sent an event. Whether it was already shown, and so must not be played again. */
	public boolean seen(String key) {
		if (key == null || arriving.isEmpty()) return false;
		for (O o : arriving) {
			List<String> keys = shown.get(o);
			if (keys != null && keys.remove(key)) {
				matched++;
				return true;
			}
		}
		return false;
	}

	/** Whether any result could still be matched: lets callers skip building keys. */
	public boolean waiting() {
		return !arriving.isEmpty();
	}

	/**
	 * The server sent a place's state. Returns what to show there: its state, or a newer guess that
	 * it has not answered yet. Null when nothing was guessed there: the caller just applies it.
	 */
	public S truth(P at, S state) {
		Place<O, S> p = places.get(at);
		if (p == null) return null;
		p.truth = state;
		p.answered = true;
		return p.shown();
	}

	/** Events of this operation that were shown and that the server has not sent. */
	public List<String> unmatched(O operation) {
		return shown.getOrDefault(operation, List.of());
	}

	/** What the server last said of every place that shows a guess. */
	public Map<P, S> truths() {
		Map<P, S> all = new HashMap<>();
		places.forEach((at, p) -> all.put(at, p.truth));
		return all;
	}

	/** All results of the operation arrived, or none will. Returns what each place it touched must show now. */
	public Map<P, S> finish(O operation) {
		arriving.remove(operation);
		shown.remove(operation);
		Map<P, S> now = new LinkedHashMap<>();
		places.entrySet().removeIf(e -> {
			S before = e.getValue().shown();
			if (!e.getValue().guesses.containsKey(operation)) return false;
			if (e.getValue().answered) {
				// The server changed this place by now: guesses older than this one began from a state that is gone.
				var older = e.getValue().guesses.keySet().iterator();
				while (!older.next().equals(operation)) older.remove();
				e.getValue().answered = false;
			}
			e.getValue().guesses.remove(operation);
			S after = e.getValue().shown();
			if (!before.equals(after)) corrected++;
			now.put(e.getKey(), after);
			return e.getValue().guesses.isEmpty();
		});
		return now;
	}

	/** Forgets a place, because the player acts there themselves. Returns the server's state, or null. */
	public S release(P at) {
		Place<O, S> p = places.remove(at);
		return p == null ? null : p.truth;
	}

	public void forget(java.util.function.Predicate<P> gone) {
		places.keySet().removeIf(gone);
	}

	public void clear() {
		shown.clear();
		arriving.clear();
		places.clear();
	}

	public boolean isEmpty() {
		return shown.isEmpty() && arriving.isEmpty() && places.isEmpty();
	}
}
