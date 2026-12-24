package com.mmujtabamain.lmpnetplay.action;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Map;
import org.junit.jupiter.api.Test;

/** Settling a whole action: what was shown early against what the real server sends. */
class ResultsTest {
	private final Results<Integer, String, String> r = new Results<>();

	@Test
	void theSameEventsAreNotPlayedAgainInAnyOrder() {
		r.event(1, "particles");
		r.event(1, "sound");
		r.arriving(1);
		assertTrue(r.seen("sound"));
		assertTrue(r.seen("particles"));
		assertFalse(r.seen("sound"), "a second one is a new sound");
		assertEquals(2, r.matched);
	}

	@Test
	void anEventThatWasNotShownIsPlayed() {
		r.event(1, "sound");
		r.arriving(1);
		assertFalse(r.seen("particles"));
	}

	@Test
	void twoOfTheSameAreTwo() {
		r.event(1, "swing");
		r.event(1, "swing");
		r.arriving(1);
		assertTrue(r.seen("swing") && r.seen("swing"));
		assertFalse(r.seen("swing"));
	}

	@Test
	void beforeTheServerStartsOnAnActionNothingIsMatched() {
		r.event(1, "sound");
		assertFalse(r.seen("sound"), "someone else's sound");
		r.arriving(1);
		assertTrue(r.seen("sound"));
	}

	@Test
	void anUnmatchedEventDoesNotSwallowALaterOne() {
		r.event(1, "sound");
		r.arriving(1);
		r.finish(1);
		assertFalse(r.seen("sound"));
		assertTrue(r.isEmpty());
	}

	@Test
	void anAgreedBlockStays() {
		r.place(1, "a", "air", "stone");
		assertEquals("stone", r.truth("a", "stone"));
		assertEquals(Map.of("a", "stone"), r.finish(1));
		assertEquals(0, r.corrected);
		assertNull(r.truth("a", "air"), "afterwards the server's updates are applied as usual");
	}

	@Test
	void aRefusedBlockIsPutBack() {
		r.place(1, "a", "air", "stone");
		assertEquals(Map.of("a", "air"), r.finish(1));
		assertEquals(1, r.corrected);
	}

	@Test
	void aDifferentBlockIsTheServers() {
		r.place(1, "a", "air", "stone");
		r.truth("a", "dirt");
		assertEquals(Map.of("a", "dirt"), r.finish(1));
	}

	@Test
	void anOlderAnswerDoesNotUndoANewerAction() {
		r.place(1, "a", "air", "stone");
		r.place(2, "a", "stone", "air"); // placed, then broken again
		assertEquals("air", r.truth("a", "stone"), "the first answer arrives: no flicker");
		assertEquals(Map.of("a", "air"), r.finish(1));
		assertEquals("air", r.truth("a", "air"));
		assertEquals(Map.of("a", "air"), r.finish(2));
		assertEquals(0, r.corrected);
	}

	@Test
	void aRefusedSecondActionLeavesTheFirst() {
		r.place(1, "a", "air", "stone");
		r.place(2, "a", "stone", "air");
		r.truth("a", "stone");
		r.finish(1);
		assertEquals(Map.of("a", "stone"), r.finish(2));
	}

	@Test
	void twoPlayersOnOneBlockEndWithTheServersOrder() {
		r.place(1, "a", "air", "stone");
		r.place(2, "a", "stone", "dirt");
		r.truth("a", "dirt"); // the server took the second player first and refused the other
		assertEquals(Map.of("a", "dirt"), r.finish(2));
		assertTrue(r.finish(1).isEmpty(), "nothing left to correct");
	}

	@Test
	void actingThereYourselfGivesBackTheServersBlock() {
		r.place(1, "a", "air", "stone");
		assertEquals("air", r.release("a"));
		assertTrue(r.finish(1).isEmpty());
		assertNull(r.release("a"));
	}
}
