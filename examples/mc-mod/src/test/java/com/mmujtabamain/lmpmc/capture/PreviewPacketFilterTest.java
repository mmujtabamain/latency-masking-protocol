package com.mmujtabamain.lmpmc.capture;

import com.mmujtabamain.lmpmc.capture.CaptureObservation.Action;
import com.mmujtabamain.lmpmc.capture.mc.ClientPredictionObserver;
import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class PreviewPacketFilterTest
{
    private final List<Object> events = new ArrayList<>();
    private final ClientPredictionObserver predictions = new ClientPredictionObserver(events::add);
    private final PreviewPacketFilter filter = new PreviewPacketFilter(predictions::sent,
            events::add, () -> events.add("status"), events::add);

    @Test
    void onlySelectedSendsPublishAndBlockRequiresMatchingVanillaAction()
    {
        predictions.observeOutermostPredictedBlock(7, 42, 2, false);
        for (WireFlow flow : WireFlow.values())
            filter.accept(new PacketSnapshot.MovePlayer(1, 1, flow, "move", true, false,
                    1, 2, 3, 0, 0, false, false));
        assertEquals(1, events.size());
        assertEquals(WireFlow.SERVERBOUND, ((PacketSnapshot.MovePlayer) events.getFirst()).flow());
        for (int seq : new int[]{6, 7, 7})
            filter.accept(new PacketSnapshot.UseItem(1, seq, WireFlow.SERVERBOUND, "use", 1, seq, 0, 0));
        assertEquals(List.of(Action.USE_OFF, "status", new CaptureObservation.PredictedBlock(42, 2, 7),
                Action.USE_OFF, "status", Action.USE_OFF, "status"), events.subList(1, events.size()));
    }

    @Test
    void stationaryShiftTransitionsAndEachClickAreSeparateEvents()
    {
        for (boolean held : new boolean[]{false, true, true, false})
            filter.accept(new PacketSnapshot.PlayerInput(1, 1, WireFlow.SERVERBOUND, "input",
                    false, false, false, false, false, held, false));
        for (int i = 0; i < 2; i++)
            filter.accept(new PacketSnapshot.Punch(1, i + 2, WireFlow.SERVERBOUND, "punch"));
        assertEquals(List.of(Action.SNEAK, Action.STAND, Action.PUNCH, Action.PUNCH), events);
    }
}
