package com.mmujtabamain.lmpnetplay.config;

import com.mmujtabamain.lmpnetplay.LmpNetplay;
import com.mmujtabamain.lmpnetplay.lmp.Lmp;
import com.mmujtabamain.lmpnetplay.lmp.LmpConfig;
import me.fzzyhmstrs.fzzy_config.config.Config;
import me.fzzyhmstrs.fzzy_config.validation.number.ValidatedInt;
import net.minecraft.resources.Identifier;

/**
 * Server settings (config/lmp-netplay/server.toml). Synced to clients by Fzzy Config, editable
 * by operators from the Mod Menu screen or with {@code /config server <setting> [value]}.
 * Every value is read again each server tick, so changes apply at once.
 */
public class ServerConfig extends Config {
	public ServerConfig() {
		super(Identifier.fromNamespaceAndPath(LmpNetplay.MOD_ID, "server"));
	}

	/** LMP on for this server. Off: no introductions or routes; players see vanilla movement only. */
	public boolean enabled = true;

	/** The server relay: forward each action to relay-mode players as it arrives. */
	public boolean relay = true;

	/** The advertised wait between receiving a player's action and other players seeing it (spec 9.4). */
	@ValidatedInt.Restrict(min = 0, max = 1000)
	public int serverWaitMs = 50;

	/** Saving a direct route must offer before it is granted (spec 8). */
	@ValidatedInt.Restrict(min = 0, max = 1000)
	public int enterSavingMs = 10;

	/** The server's own cap on routes a player may publish on. */
	@ValidatedInt.Restrict(min = 0, max = 16)
	public int outgoingRoutes = 4;

	/** The server's own cap on routes a player may receive on. */
	@ValidatedInt.Restrict(min = 0, max = 16)
	public int incomingRoutes = 4;

	/** Introductions a player may have in flight at once. */
	@ValidatedInt.Restrict(min = 1, max = 8)
	public int probeBudget = 2;

	/** How long a pair has to measure its direct path. */
	@ValidatedInt.Restrict(min = 500, max = 30000)
	public int probeTimeoutMs = 3000;

	/** A route lapses this long after its last renewal. */
	@ValidatedInt.Restrict(min = 5, max = 600)
	public int leaseSeconds = 30;

	/** A measured direct path is measured again after this long. */
	@ValidatedInt.Restrict(min = 5, max = 600)
	public int remeasureSeconds = 30;

	/** Seconds between the server's LMP summary lines in the log (0: never). */
	@ValidatedInt.Restrict(min = 0, max = 3600)
	public int logIntervalSeconds = 10;

	/**
	 * Network simulation: every packet from each player is held this long before the server
	 * reads it (a slow server, at the network layer). Advertised to clients as processing delay.
	 */
	@ValidatedInt.Restrict(min = 0, max = 5000)
	public int simulatedProcessingDelayMs = 0;

	/** Network simulation: everything the server sends to each player is held this long. */
	@ValidatedInt.Restrict(min = 0, max = 5000)
	public int simulatedSendDelayMs = 0;

	/** Network simulation: a random extra 0..jitter ms on each packet the server sends, order kept. */
	@ValidatedInt.Restrict(min = 0, max = 2000)
	public int simulatedSendJitterMs = 0;

	/** Copies the protocol settings into the core's live config. */
	public void applyTo(LmpConfig c) {
		c.enterSaving = enterSavingMs * Lmp.MS;
		c.outgoingCap = outgoingRoutes;
		c.incomingCap = incomingRoutes;
		c.probeBudget = probeBudget;
		c.probeTimeout = probeTimeoutMs * Lmp.MS;
		c.lease = leaseSeconds * Lmp.SEC;
		c.staleMeasurement = remeasureSeconds * Lmp.SEC;
	}
}
