package com.mmujtabamain.lmpnetplay.config;

import com.mmujtabamain.lmpnetplay.LmpNetplay;
import me.fzzyhmstrs.fzzy_config.config.Config;
import me.fzzyhmstrs.fzzy_config.validation.number.ValidatedInt;
import net.minecraft.resources.Identifier;

/**
 * Server settings (config/lmp-netplay/server.toml), the netplay server's controls. Synced to
 * clients by Fzzy Config, editable by operators from the Mod Menu screen or with
 * {@code /config server <setting> [value]}. Read every tick, so changes apply at once.
 */
public class ServerConfig extends Config {
	public ServerConfig() {
		super(Identifier.fromNamespaceAndPath(LmpNetplay.MOD_ID, "server"));
	}

	/** Every packet from each player is held this long before the server reads it. */
	@ValidatedInt.Restrict(min = 0, max = 2000)
	public int processingDelayMs = 0;

	/** The server relay: forward each action as it arrives, before the server's tick, to players with LMP on. */
	public boolean relayEnabled = true;
}
