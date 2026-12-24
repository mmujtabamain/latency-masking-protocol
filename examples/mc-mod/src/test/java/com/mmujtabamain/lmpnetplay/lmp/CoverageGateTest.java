package com.mmujtabamain.lmpnetplay.lmp;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class CoverageGateTest {
	private final CoverageGate gate = new CoverageGate();

	private List<String> tick() {
		List<String> out = new ArrayList<>();
		gate.drain((publisher, sequence) -> out.add(publisher + ":" + sequence));
		return out;
	}

	@Test
	void aTickThatDoesNotBroadcastCoversNothing() {
		gate.received(1, 5);
		assertEquals(List.of(), tick(), "the viewers were not sent this state yet");
		gate.received(1, 6);
		gate.broadcast(1);
		assertEquals(List.of("1:6"), tick(), "the broadcast includes both");
		gate.broadcast(1);
		assertEquals(List.of(), tick(), "covered once");
	}

	@Test
	void anActionAfterTheBroadcastWaitsForTheNextOne() {
		gate.received(1, 5);
		gate.broadcast(1);
		gate.received(1, 6);
		assertEquals(List.of("1:5"), tick());
		gate.broadcast(1);
		assertEquals(List.of("1:6"), tick());
	}

	@Test
	void publishersAreSeparateAndForgottenWhenTheyLeave() {
		gate.received(1, 5);
		gate.received(2, 9);
		gate.broadcast(2);
		assertEquals(List.of("2:9"), tick());
		gate.broadcast(1);
		gate.remove(1);
		assertEquals(List.of(), tick());
		gate.received(1, 1);
		gate.broadcast(1);
		assertEquals(List.of("1:1"), tick(), "a new player with the same id starts over");
	}
}
