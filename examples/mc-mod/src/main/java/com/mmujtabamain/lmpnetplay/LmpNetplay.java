package com.mmujtabamain.lmpnetplay;

import com.mmujtabamain.lmpnetplay.net.ActionSequencePayload;
import com.mmujtabamain.lmpnetplay.net.LmpPayload;
import com.mmujtabamain.lmpnetplay.config.ConfigCommand;
import com.mmujtabamain.lmpnetplay.config.ServerConfig;
import com.mmujtabamain.lmpnetplay.server.ServerSide;
import me.fzzyhmstrs.fzzy_config.api.ConfigApiJava;
import me.fzzyhmstrs.fzzy_config.api.RegisterType;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Common entrypoint: payload types for both sides, and the server adapter. */
public final class LmpNetplay implements ModInitializer
{
    public static final String MOD_ID = "lmp-netplay";

    public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

    @Override
    public void onInitialize()
    {
        PayloadTypeRegistry.serverboundPlay().register(LmpPayload.TYPE, LmpPayload.CODEC);
        PayloadTypeRegistry.clientboundPlay().register(LmpPayload.TYPE, LmpPayload.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(ActionSequencePayload.TYPE, ActionSequencePayload.CODEC);
        ServerSide.config = ConfigApiJava.registerAndLoadConfig(ServerConfig::new, RegisterType.BOTH);
        ServerSide.init();
        ConfigCommand.registerServer();
    }
}
