package com.mmujtabamain.lmpnetplay.config;

import com.mmujtabamain.lmpnetplay.lmp.Lmp;

/** How this client receives other players' movement: the netplay example's modes (docs/lmp.md). */
public enum Mode {
	/** LMP off: vanilla entity updates only. */
	SERVER(0),
	/** The server forwards each player's action as it arrives; vanilla updates confirm it. */
	RELAY(Lmp.MODE_RELAY),
	/** Direct previews from every reachable nearby player, whether faster or not. */
	MESH(Lmp.MODE_PEERS | Lmp.MODE_MESH),
	/** Direct previews from nearby players within the route caps, whether faster or not. */
	RANDOM(Lmp.MODE_PEERS | Lmp.MODE_RANDOM),
	/** Direct previews where the direct path is measurably faster (LMP, the default). */
	ADAPTIVE(Lmp.MODE_PEERS);

	/** The HELLO mode bits (spec 4.1, 9.7). */
	public final int bits;

	Mode(int bits) {
		this.bits = bits;
	}
}
