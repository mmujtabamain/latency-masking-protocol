package com.mmujtabamain.lmpnetplay.action;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

class PredictionTest {
	@Test void quantizedConfirmationAndCorrection() {
		Action action = new Action(1, 2, 3, 359, 0, 0, 0, 0);
		assertTrue(action.matches(1.0002, 2, 3, 0, 0, 1.0 / 4096, 360f / 256));
		assertFalse(action.matches(1, 2.1, 3, 0, 0, 1.0 / 4096, 360f / 256));
		assertFalse(action.matches(1, 2, 3, 5, 0, 1.0 / 4096, 360f / 256));
	}

	@Test void oneEchoPerPredictionEvenAtCounterWrap() {
		SwingTracker t = new SwingTracker();
		assertFalse(t.preview(1, 255, 0, 1, 100));
		assertTrue(t.preview(2, 0, 0, 2, 100));
		assertFalse(t.preview(2, 0, 0, 3, 100));
		assertTrue(t.consumeEcho(1, 4, 100));
		assertFalse(t.consumeEcho(1, 5, 100));
		assertFalse(t.preview(3, 1, 1, 6, 100));
	}

	@Test void settledVanillaSwingCannotHideTheNextPrediction() {
		SwingTracker t = new SwingTracker();
		t.preview(1, 0, 0, 1, 100);
		assertFalse(t.consumeEcho(0, 2, 100));
		assertTrue(t.preview(2, 1, 1, 3, 100));
	}

	@Test void coverageAndExpiryReleaseVanilla() {
		for (boolean covered : new boolean[]{true, false}) {
			SwingTracker t = new SwingTracker();
			t.preview(1, 0, 0, 1, 100);
			t.preview(2, 1, 0, 2, 100);
			assertFalse(t.consumeEcho(covered ? 2 : 0, covered ? 3 : 102, 100));
		}
	}
}
