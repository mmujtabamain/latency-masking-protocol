package com.mmujtabamain.lmpnetplay.client;

/** Local inputs the action element carries that the player entity does not keep. */
public final class LocalActions {
	private LocalActions() {}

	public static void swung() {
		ClientSide.swings++;
	}
}
