package com.mmujtabamain.lmpnetplay.config;

import com.mmujtabamain.lmpnetplay.LmpNetplay;
import com.mmujtabamain.lmpnetplay.lmp.Lmp;
import com.mmujtabamain.lmpnetplay.lmp.LmpConfig;
import me.fzzyhmstrs.fzzy_config.config.Config;
import me.fzzyhmstrs.fzzy_config.validation.number.ValidatedInt;
import net.minecraft.resources.Identifier;

/**
 * This client's settings (config/lmp-netplay/client.toml): the Mod Menu screen or
 * {@code /config client <setting> [value]}. Read every tick, so changes apply at once.
 */
public class ClientConfig extends Config {
	public ClientConfig() {
		super(Identifier.fromNamespaceAndPath(LmpNetplay.MOD_ID, "client"));
	}

	/**
	 * How other players' movement reaches you: SERVER (LMP off), RELAY, MESH, RANDOM or
	 * ADAPTIVE (LMP, the default). Changes apply at once, without rejoining.
	 */
	public Mode mode = Mode.ADAPTIVE;

	/** The overlay: LMP mode, routes, links and lead. */
	public boolean showOverlay = true;

	/** In the overlay, one line per nearby player saying how its movement arrives: direct, relay or server. */
	public boolean showUpdatePaths = true;

	/** Port for incoming direct links (0: any free port). Applies when you next join a server. */
	@ValidatedInt.Restrict(min = 0, max = 65535)
	public int peerPort = 0;

	/** Routes this client publishes on at most. */
	@ValidatedInt.Restrict(min = 0, max = 16)
	public int outgoingRoutes = 4;

	/** Routes this client receives on at most. */
	@ValidatedInt.Restrict(min = 0, max = 16)
	public int incomingRoutes = 4;

	/** Direct links kept open at most. */
	@ValidatedInt.Restrict(min = 1, max = 32)
	public int physicalLinks = 8;

	/** A direct action not confirmed by the server within this is dropped. */
	@ValidatedInt.Restrict(min = 100, max = 10000)
	public int previewExpiryMs = 1000;

	/** Spacing between the probes that measure a direct link. */
	@ValidatedInt.Restrict(min = 10, max = 1000)
	public int probeSpacingMs = 100;

	/** A link that carried nothing useful this long is closed. */
	@ValidatedInt.Restrict(min = 5, max = 600)
	public int idleLinkSeconds = 30;

	/** Seconds between this client's LMP stats lines in the log (0: never). */
	@ValidatedInt.Restrict(min = 0, max = 3600)
	public int logIntervalSeconds = 10;

	/**
	 * Network simulation: everything this client sends (to the server and over direct links) is
	 * held this long first, at the network layer.
	 */
	@ValidatedInt.Restrict(min = 0, max = 5000)
	public int simulatedSendDelayMs = 0;

	/** Network simulation: a random extra 0..jitter ms on each packet this client sends, order kept. */
	@ValidatedInt.Restrict(min = 0, max = 2000)
	public int simulatedSendJitterMs = 0;

	public void applyTo(LmpConfig c) {
		c.outgoingCap = outgoingRoutes;
		c.incomingCap = incomingRoutes;
		c.physicalCap = physicalLinks;
		c.expiry = previewExpiryMs * Lmp.MS;
		c.probeSpacing = probeSpacingMs * Lmp.MS;
		c.idleDemote = idleLinkSeconds * Lmp.SEC;
	}
}
