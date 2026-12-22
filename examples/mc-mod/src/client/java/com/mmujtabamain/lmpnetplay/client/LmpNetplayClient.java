package com.mmujtabamain.lmpnetplay.client;

import com.mmujtabamain.lmpnetplay.LmpNetplay;
import com.mmujtabamain.lmpnetplay.client.config.ModConfig;
import me.shedaniel.autoconfig.AutoConfig;
import me.shedaniel.autoconfig.serializer.Toml4jConfigSerializer;
import net.fabricmc.api.ClientModInitializer;

public class LmpNetplayClient implements ClientModInitializer
{
    @Override
    public void onInitializeClient()
    {
        LmpNetplay.LOGGER.info("LMP Netplay initializing ...");

        // Cloth Config (AutoConfig). Its screen is exposed through Mod Menu — see ModMenuIntegration.
        AutoConfig.register(ModConfig.class, Toml4jConfigSerializer::new);

        // TODO: register your events, HUD renderers, mixins, particles, etc. here.
    }
}
