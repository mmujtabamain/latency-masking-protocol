package com.mmujtabamain.lmpnetplay.client;

import com.mmujtabamain.lmpnetplay.LmpNetplay;
import com.mmujtabamain.lmpnetplay.config.ClientConfig;
import me.fzzyhmstrs.fzzy_config.api.ConfigApiJava;
import me.fzzyhmstrs.fzzy_config.api.RegisterType;
import net.fabricmc.api.ClientModInitializer;

public class LmpNetplayClient implements ClientModInitializer
{
    @Override
    public void onInitializeClient()
    {
        LmpNetplay.LOGGER.info("LMP Netplay client initializing");
        ClientSide.config = ConfigApiJava.registerAndLoadConfig(ClientConfig::new, RegisterType.CLIENT);
        ClientSide.init();
        Overlay.init();
        ClientConfigCommand.register();
    }
}
