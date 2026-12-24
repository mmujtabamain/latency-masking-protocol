package com.mmujtabamain.lmpmc.client;

import com.mmujtabamain.lmpmc.LmpMc;
import com.mmujtabamain.lmpmc.client.config.ModConfig;
import me.shedaniel.autoconfig.AutoConfig;
import me.shedaniel.autoconfig.serializer.Toml4jConfigSerializer;
import net.fabricmc.api.ClientModInitializer;

public class LmpMcClient implements ClientModInitializer
{
    @Override
    public void onInitializeClient()
    {
        LmpMc.LOGGER.info("LMP MC initializing ...");

        // Cloth Config (AutoConfig). Its screen is exposed through Mod Menu — see ModMenuIntegration.
        AutoConfig.register(ModConfig.class, Toml4jConfigSerializer::new);

        // Read-only client outgoing capture seam; native core intake drains on the client thread.
        ClientCapture.init();

        // TODO: register your events, HUD renderers, mixins, particles, etc. here.
    }
}
