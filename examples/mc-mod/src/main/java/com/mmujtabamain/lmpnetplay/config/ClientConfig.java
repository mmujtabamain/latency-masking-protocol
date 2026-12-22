package com.mmujtabamain.lmpnetplay.config;

import com.mmujtabamain.lmpnetplay.LmpNetplay;
import me.fzzyhmstrs.fzzy_config.config.Config;
import me.fzzyhmstrs.fzzy_config.validation.number.ValidatedInt;
import net.minecraft.resources.Identifier;

/**
 * This client's settings (config/lmp-netplay/client.toml), the netplay client's controls: the Mod
 * Menu screen or {@code /config client <setting> [value]}. Read every tick, so changes apply at once.
 */
public class ClientConfig extends Config {
	public ClientConfig() {
		super(Identifier.fromNamespaceAndPath(LmpNetplay.MOD_ID, "client"));
	}

	/** LMP on: nearby players' movement over direct links when faster. Off: the server only. */
	public boolean lmp = true;

	/** Everything this client sends (to the server and over direct links) is held this long first. */
	@ValidatedInt.Restrict(min = 0, max = 2000)
	public int sendingDelayMs = 0;

	/** Everything this client receives (from the server and over direct links) is held this long first. */
	@ValidatedInt.Restrict(min = 0, max = 2000)
	public int receivingDelayMs = 0;

	public boolean showServerHitboxes = false;
}
