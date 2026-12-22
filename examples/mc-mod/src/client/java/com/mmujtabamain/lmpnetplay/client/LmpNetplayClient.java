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
        LmpNetplay.LOGGER.info("LMP Netplay client initializing");
        AutoConfig.register(ModConfig.class, Toml4jConfigSerializer::new);
        ClientSide.init();
        Overlay.init();
    }
}
