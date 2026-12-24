package com.mmujtabamain.lmpmc.capture;

/**
 * Immutable capture of one packet crossing a connection seam.
 *
 * Every snapshot is built on the hook thread from primitive/immutable copies only. No packet,
 * buffer, collection or other Minecraft-owned reference is retained past the hook, so a snapshot
 * can safely cross from a Netty thread to the capture worker and then to the owner thread.
 */
public sealed interface PacketSnapshot
    permits PacketSnapshot.Generic, PacketSnapshot.CustomPayload, PacketSnapshot.MovePlayer,
        PacketSnapshot.MoveVehicle, PacketSnapshot.PlayerInput, PacketSnapshot.UseItemOn,
        PacketSnapshot.UseItem, PacketSnapshot.PlayerAction, PacketSnapshot.Interact,
        PacketSnapshot.Attack, PacketSnapshot.PlayerCommand, PacketSnapshot.AcceptTeleportation
{
    long connectionId();

    long sequence();

    WireFlow flow();

    String packetTypeId();

    /** Fallback for packets that need no type-specific fields yet. */
    record Generic(long connectionId, long sequence, WireFlow flow, String packetTypeId)
        implements PacketSnapshot { }

    record CustomPayload(long connectionId, long sequence, WireFlow flow, String packetTypeId,
        String payloadTypeId) implements PacketSnapshot { }

    record MovePlayer(long connectionId, long sequence, WireFlow flow, String packetTypeId,
        boolean hasPosition, boolean hasRotation, double x, double y, double z, float yRot, float xRot,
        boolean onGround, boolean horizontalCollision) implements PacketSnapshot { }

    record MoveVehicle(long connectionId, long sequence, WireFlow flow, String packetTypeId,
        double x, double y, double z, float yRot, float xRot, boolean onGround)
        implements PacketSnapshot { }

    record PlayerInput(long connectionId, long sequence, WireFlow flow, String packetTypeId,
        boolean forward, boolean backward, boolean left, boolean right, boolean jump, boolean shift,
        boolean sprint) implements PacketSnapshot { }

    record UseItemOn(long connectionId, long sequence, WireFlow flow, String packetTypeId,
        int handId, long blockPos, int directionId, double hitX, double hitY, double hitZ,
        boolean inside, boolean worldBorderHit, int actionSequence) implements PacketSnapshot { }

    record UseItem(long connectionId, long sequence, WireFlow flow, String packetTypeId,
        int handId, int actionSequence, float yRot, float xRot) implements PacketSnapshot { }

    record PlayerAction(long connectionId, long sequence, WireFlow flow, String packetTypeId,
        long blockPos, int directionId, String action, int actionSequence)
        implements PacketSnapshot { }

    record Interact(long connectionId, long sequence, WireFlow flow, String packetTypeId,
        int entityId, int handId, double hitX, double hitY, double hitZ,
        boolean usingSecondaryAction) implements PacketSnapshot { }

    record Attack(long connectionId, long sequence, WireFlow flow, String packetTypeId, int entityId)
        implements PacketSnapshot { }

    record PlayerCommand(long connectionId, long sequence, WireFlow flow, String packetTypeId,
        int entityId, String action, int data) implements PacketSnapshot { }

    record AcceptTeleportation(long connectionId, long sequence, WireFlow flow, String packetTypeId,
        int teleportId, double x, double y, double z, float yRot, float xRot)
        implements PacketSnapshot { }
}
