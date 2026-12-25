package com.mmujtabamain.lmpmc.client;

import com.mmujtabamain.lmpmc.LmpMc;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.loader.api.FabricLoader;

public class LmpMcClient implements ClientModInitializer
{
    @Override
    public void onInitializeClient()
    {
        LmpMc.LOGGER.info("LMP MC initializing ...");

        ClientSettingsHolder.init();

        // Cloth Config is optional at runtime (especially for dedicated servers); Mod Menu exposes
        // the config screen only when the dependency is present.
        if (FabricLoader.getInstance().isModLoaded("cloth-config"))
        {
            ClientConfig.register();
        }
        else
        {
            LmpMc.LOGGER.warn("Cloth Config is not installed; LMP MC client config screen is disabled");
        }

        // Read-only client capture seam; native core intake drains on the client thread.
        ClientCapture.init();
        ClientConfigCommand.register();
        ClientLmp.register();
        ClientHud.register();
        ServerHitboxRenderer.register();
        DemoWindowPlacement.register();
    }
}
