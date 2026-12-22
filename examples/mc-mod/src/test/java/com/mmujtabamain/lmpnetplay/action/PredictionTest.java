package com.mmujtabamain.lmpnetplay.action;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

class PredictionTest {
	@Test void quantizedConfirmationAndCorrection() {
		Action action = new Action(1, 2, 3, 359, 0, 0, 0);
		assertTrue(action.matches(1.0002, 2, 3, 0, 0, 1.0 / 4096, 360f / 256));
		assertFalse(action.matches(1, 2.1, 3, 0, 0, 1.0 / 4096, 360f / 256));
		assertFalse(action.matches(1, 2, 3, 5, 0, 1.0 / 4096, 360f / 256));
	}
}
