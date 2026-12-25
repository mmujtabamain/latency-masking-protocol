package com.mmujtabamain.lmpmc.capture;

import java.util.function.IntConsumer;
import java.util.function.Consumer;

/** Owner-thread selection of vanilla sends that have a peer preview representation. */
public final class PreviewPacketFilter
{
    private final IntConsumer sentAction;

    public PreviewPacketFilter(IntConsumer sentAction)
    {
        this.sentAction = sentAction;
    }

    public void accept(PacketSnapshot packet, Consumer<PacketSnapshot.MovePlayer> movement, Runnable status)
    {
        if (packet.flow() != WireFlow.SERVERBOUND) return;
        if (packet instanceof PacketSnapshot.MovePlayer move)
        {
            movement.accept(move);
            return;
        }
        int sequence = switch (packet)
        {
            case PacketSnapshot.UseItemOn use -> use.actionSequence();
            case PacketSnapshot.UseItem use -> use.actionSequence();
            case PacketSnapshot.PlayerAction action -> action.actionSequence();
            case PacketSnapshot.SetCarriedItem ignored -> 0;
            case PacketSnapshot.Interact ignored -> 0;
            default -> -1;
        };
        if (sequence < 0) return;
        if (sequence > 0) sentAction.accept(sequence);
        status.run();
    }
}
