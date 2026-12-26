package com.mmujtabamain.lmpmc.client;

import com.mmujtabamain.lmpmc.client.config.ModConfig;
import net.minecraft.client.gui.screens.Screen;

/** Isolates the optional Cloth Config classes from the client entrypoint on bare clients. */
final class ClientConfig
{
    private ClientConfig() { }

    static void register()
    {
        // Persistence is owned by ClientSettingsHolder (config/lmp-mc/client.json); the Cloth
        // Config screen is built on demand by Mod Menu when Cloth Config is present.
    }

    static Screen createScreen(Screen parent)
    {
        return ModConfig.createScreen(parent);
    }
}
