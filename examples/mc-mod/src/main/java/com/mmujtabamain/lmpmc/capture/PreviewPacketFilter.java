package com.mmujtabamain.lmpmc.capture;

import com.mmujtabamain.lmpmc.capture.CaptureObservation.Action;
import com.mmujtabamain.lmpmc.capture.PacketSnapshot.*;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/** Registration table for vanilla packet events. One send can produce several preview effects. */
public final class PreviewPacketFilter
{
    private final Map<Class<?>, Consumer<PacketSnapshot>> routes = new HashMap<>();
    private final Consumer<CaptureObservation> publish;
    private boolean shift;

    public PreviewPacketFilter(IntConsumer block, Consumer<MovePlayer> movement,
                               Runnable status, Consumer<CaptureObservation> publish)
    {
        this.publish = publish;
        register(MovePlayer.class, movement);
        register(PlayerInput.class, this::input);
        // Minecraft sends Punch for left clicks, including after attack and dig.
        register(Punch.class, packet -> publish.accept(Action.PUNCH));
        register(UseItemOn.class, packet -> block.accept(packet.actionSequence()));
        register(UseItem.class, packet -> block.accept(packet.actionSequence()));
        register(PlayerAction.class, packet -> block.accept(packet.actionSequence()));
        register(UseItemOn.class, packet -> interact(packet.handId()));
        register(UseItem.class, packet -> interact(packet.handId()));
        register(Interact.class, packet -> interact(packet.handId()));
        for (var type : java.util.List.of(UseItemOn.class, UseItem.class, PlayerAction.class,
                SetCarriedItem.class, Interact.class))
            register(type, packet -> status.run());
    }

    private <T extends PacketSnapshot> void register(Class<T> type, Consumer<T> handler)
    {
        routes.merge(type, packet -> handler.accept(type.cast(packet)), Consumer::andThen);
    }

    private void input(PlayerInput input)
    {
        if (shift == input.shift()) return;
        shift = input.shift();
        publish.accept(shift ? Action.SNEAK : Action.STAND);
    }

    private void interact(int hand)
    {
        publish.accept(hand == 1 ? Action.USE_OFF : Action.USE_MAIN);
    }

    public void reset() { shift = false; }

    public void accept(PacketSnapshot packet)
    {
        if (packet.flow() != WireFlow.SERVERBOUND) return;
        var handler = routes.get(packet.getClass());
        if (handler != null) handler.accept(packet);
    }
}
