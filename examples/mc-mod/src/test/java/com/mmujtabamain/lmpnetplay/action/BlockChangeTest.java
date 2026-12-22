package com.mmujtabamain.lmpnetplay.action;

import static org.junit.jupiter.api.Assertions.*;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

class BlockChangeTest {
	private final Action action = new Action(1, 2, 3, 4, 5, 6, 7, 255);
	private final BlockChange edit = new BlockChange(-123456789L, 1536, 0);

	@Test void unchangedTickStaysCompatible() {
		assertArrayEquals(action.encode(), BlockChange.encode(action, List.of()));
		assertTrue(BlockChange.decode(action.encode()).isEmpty());
	}

	@Test void roundTripAtElementLimit() {
		var edits = Collections.nCopies(BlockChange.LIMIT, edit);
		byte[] bytes = BlockChange.encode(action, edits);
		assertTrue(bytes.length <= 127);
		assertEquals(action, Action.decode(bytes));
		assertEquals(edits, BlockChange.decode(bytes));
		assertThrows(IllegalArgumentException.class, () ->
			BlockChange.encode(action, Collections.nCopies(BlockChange.LIMIT + 1, edit)));
	}

	@Test void partialOrOversizeElementsAreRejected() {
		for (int size : new int[]{39, 41, 55, 127, 136}) {
			assertNull(Action.decode(new byte[size]));
			assertTrue(BlockChange.decode(new byte[size]).isEmpty());
		}
	}
}
