package com.mmujtabamain.lmpmc.capture;

import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import static org.junit.jupiter.api.Assertions.*;

class PreviewPacketFilterTest
{
    @Test
    void onlySelectedSendsPublishAndBlockRequiresMatchingVanillaAction()
    {
        var events = new ArrayList<Object>();
        var predictions = new com.mmujtabamain.lmpmc.capture.mc.ClientPredictionObserver(events::add);
        var filter = new PreviewPacketFilter(predictions::sent);
        var block = new CaptureObservation.PredictedBlock(42, 2, 7);
        predictions.observeOutermostPredictedBlock(7, 42, 2, false);
        for (WireFlow flow : WireFlow.values())
        {
            var move = new PacketSnapshot.MovePlayer(1, 1, flow, "move", true, false,
                    1, 2, 3, 0, 0, false, false);
            filter.accept(move, events::add, () -> fail());
        }
        assertEquals(1, events.size());
        assertEquals(WireFlow.SERVERBOUND, ((PacketSnapshot.MovePlayer) events.getFirst()).flow());
        for (int seq : new int[]{6, 7, 7})
            filter.accept(new PacketSnapshot.UseItem(1, seq, WireFlow.SERVERBOUND, "use", 0, seq, 0, 0),
                    events::add, () -> events.add("status"));
        assertEquals(java.util.List.of("status", block, "status", "status"), events.subList(1, events.size()));
    }
}
