package com.mmujtabamain.lmpnetplay.client.config;

import com.mmujtabamain.lmpnetplay.LmpNetplay;
import me.shedaniel.autoconfig.AutoConfig;
import me.shedaniel.autoconfig.ConfigData;
import me.shedaniel.autoconfig.annotation.Config;
import me.shedaniel.autoconfig.annotation.ConfigEntry.Gui.Tooltip;

@Config(name = LmpNetplay.MOD_ID)
public final class ModConfig implements ConfigData
{
    /** Take part in LMP: show nearby players' actions early over direct links. Applies on the next join. */
    @Tooltip
    public boolean enabled = true;

    /** Show the overlay with each nearby player's path (direct or server). */
    @Tooltip
    public boolean showOverlay = true;

    /** Port for direct links from other players; 0 picks a free one. Applies on the next join. */
    @Tooltip
    public int peerPort = 0;

    public static ModConfig get() { return AutoConfig.getConfigHolder(ModConfig.class).getConfig(); }
}
