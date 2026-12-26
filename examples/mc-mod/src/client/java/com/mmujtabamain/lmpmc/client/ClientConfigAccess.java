package com.mmujtabamain.lmpmc.client;

import net.minecraft.client.gui.screens.Screen;

/** Public client-only config bridge for Mod Menu without a hard compile-time Cloth Config ref. */
public final class ClientConfigAccess
{
    private ClientConfigAccess() { }

    public static Screen createConfigScreen(Screen parent)
    {
        return ClientConfig.createScreen(parent);
    }
}
