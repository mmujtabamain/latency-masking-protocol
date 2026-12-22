package com.mmujtabamain.lmpnetplay.action;

/**
 * The kinds of Minecraft actions that go through LMP as decided operations (spec 10.4): the first
 * payload byte. A new kind needs a rule on the client ({@code ClientOperations}: how its preview
 * is shown and which vanilla result it stands for) and a scope on the server (while vanilla handles it).
 */
public final class Kind {
	private Kind() {}

	/** The arm swing of vanilla's punch packet: an attack, a miss or digging. No further payload. */
	public static final int PUNCH = 1;
}
