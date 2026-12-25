package com.mmujtabamain.lmpmc.capture;

import java.util.LinkedHashMap;
import java.util.function.Consumer;

/** Owner-thread selection of vanilla sends that have a peer preview representation. */
public final class PreviewPacketFilter
{
    private final LinkedHashMap<Integer, CaptureObservation.PredictedBlock> blocks = new LinkedHashMap<>();
    private final Consumer<CaptureObservation> publish;

    public PreviewPacketFilter(Consumer<CaptureObservation> publish)
    {
        this.publish = publish;
    }

    // Vanilla predicts inside the action before sending its packet. The capture worker
    // can deliver the send later. Never associate the next arbitrary send with a block.
    public void predicted(CaptureObservation observation)
    {
        if (observation instanceof CaptureObservation.PredictedBlock block)
        {
            blocks.put(block.sequence(), block);
            if (blocks.size() > 64) blocks.pollFirstEntry();
        }
    }

    public void reset()
    {
        blocks.clear();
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
        var block = blocks.remove(sequence);
        if (block != null) publish.accept(block);
        status.run();
    }
}
