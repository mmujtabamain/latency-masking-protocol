package com.mmujtabamain.lmpmc;

import com.mmujtabamain.lmpmc.capture.mc.ServerCapture;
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
        // Runs on dedicated and integrated servers; wire the read-only server capture lifecycle.
        ServerCapture.register();
    }
}
