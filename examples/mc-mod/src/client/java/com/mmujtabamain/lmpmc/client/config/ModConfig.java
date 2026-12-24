package com.mmujtabamain.lmpmc.client.config;

import com.mmujtabamain.lmpmc.LmpMc;
import me.shedaniel.autoconfig.AutoConfig;
import me.shedaniel.autoconfig.ConfigData;
import me.shedaniel.autoconfig.annotation.Config;
import me.shedaniel.autoconfig.annotation.ConfigEntry.Gui.Tooltip;

@Config(name = LmpMc.MOD_ID)
public final class ModConfig implements ConfigData
{
    // Example option. Add your own fields; the Cloth Config screen is generated from them.
    // Remember to add matching "text.autoconfig.lmp-mc.option.<field>" keys to the lang file.
    @Tooltip
    public boolean exampleToggle = true;

    public static ModConfig get() { return AutoConfig.getConfigHolder(ModConfig.class).getConfig(); }
}
