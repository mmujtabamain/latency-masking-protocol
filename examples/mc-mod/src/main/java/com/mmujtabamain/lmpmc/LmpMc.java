package com.mmujtabamain.lmpmc;

import com.mmujtabamain.lmpmc.capture.mc.ServerCapture;
import com.mmujtabamain.lmpmc.lmp.LmpPayload;
import com.mmujtabamain.lmpmc.lmp.LmpSeqPayload;
import com.mmujtabamain.lmpmc.lmp.ServerDelayPayload;
import com.mmujtabamain.lmpmc.lmp.MovementResult;
import com.mmujtabamain.lmpmc.server.ConfigCommand;
import com.mmujtabamain.lmpmc.server.ServerLmp;
import com.mmujtabamain.lmpmc.server.ServerSettingsHolder;
import net.fabricmc.api.ModInitializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class LmpMc implements ModInitializer
{
    public static final String MOD_ID = "lmp-mc";

    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    @Override
    public void onInitialize()
    {
        // Runs on dedicated and integrated servers. Register the typed LMP payload in both play
        // directions so capture sees its bytes instead of a DiscardedPayload.
        LmpPayload.register();
        LmpSeqPayload.register();
        ServerDelayPayload.register();
        MovementResult.register();
        ServerSettingsHolder.init();
        ConfigCommand.registerServer();
        // Wire the read-only server capture lifecycle and minimal server coordination.
        ServerCapture.register();
        ServerLmp.register();
    }
}
