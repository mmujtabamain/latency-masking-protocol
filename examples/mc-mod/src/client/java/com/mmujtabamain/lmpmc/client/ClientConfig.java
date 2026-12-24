package com.mmujtabamain.lmpmc.client;

import com.mmujtabamain.lmpmc.client.config.ModConfig;
import me.shedaniel.autoconfig.AutoConfig;
import me.shedaniel.autoconfig.AutoConfigClient;
import me.shedaniel.autoconfig.serializer.Toml4jConfigSerializer;
import net.minecraft.client.gui.screens.Screen;

/** Isolates the optional Cloth Config classes from the client entrypoint on bare clients. */
final class ClientConfig
{
    private ClientConfig() { }

    static void register()
    {
        AutoConfig.register(ModConfig.class, Toml4jConfigSerializer::new);
    }

    static Screen createScreen(Screen parent)
    {
        return AutoConfigClient.getConfigScreen(ModConfig.class, parent).get();
    }
}
