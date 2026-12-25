package com.mmujtabamain.lmpmc;

import com.mmujtabamain.lmpmc.capture.mc.ServerCapture;
import com.mmujtabamain.lmpmc.lmp.LmpPayload;
import com.mmujtabamain.lmpmc.lmp.LmpSeqPayload;
import net.fabricmc.fabric.impl.networking.PayloadTypeRegistryImpl;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LmpMcEntrypointTest
{
    @Test
    void mainEntrypointRegistersPayloadInBothPlayDirectionsAndServerLifecycle()
    {
        LmpMc entrypoint = new LmpMc();
        entrypoint.onInitialize();

        assertTrue(ServerCapture.isRegistered());
        assertNotNull(PayloadTypeRegistryImpl.SERVERBOUND_PLAY.get(LmpPayload.ID));
        assertNotNull(PayloadTypeRegistryImpl.CLIENTBOUND_PLAY.get(LmpPayload.ID));
        assertNotNull(PayloadTypeRegistryImpl.SERVERBOUND_PLAY.get(LmpSeqPayload.ID));
        assertNotNull(PayloadTypeRegistryImpl.CLIENTBOUND_PLAY.get(LmpSeqPayload.ID));

        // Repeated initialization must stay idempotent.
        entrypoint.onInitialize();
    }
}
