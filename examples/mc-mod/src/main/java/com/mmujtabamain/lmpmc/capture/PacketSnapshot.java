package com.mmujtabamain.lmpmc.capture;

/**
 * Immutable capture of one packet crossing a connection seam.
 * <p>
 * Every snapshot is built on the hook thread from primitive/immutable copies only. No packet, buffer, collection or
 * other Minecraft-owned reference is retained past the hook, so a snapshot can safely cross from a Netty thread to the
 * capture worker and then to the owner thread.
 */
public sealed interface PacketSnapshot
        permits PacketSnapshot.Generic, PacketSnapshot.CustomPayload, PacketSnapshot.MovePlayer,
        PacketSnapshot.MoveVehicle, PacketSnapshot.PlayerInput, PacketSnapshot.UseItemOn,
        PacketSnapshot.UseItem, PacketSnapshot.PlayerAction, PacketSnapshot.Interact,
        PacketSnapshot.Attack, PacketSnapshot.PlayerCommand, PacketSnapshot.AcceptTeleportation,
        PacketSnapshot.Punch, PacketSnapshot.ChatCommand, PacketSnapshot.CommandSuggestion,
        PacketSnapshot.ClientCommand, PacketSnapshot.BlockUpdate, PacketSnapshot.SectionBlocksUpdate,
        PacketSnapshot.BlockChangedAck, PacketSnapshot.BlockDestruction, PacketSnapshot.BlockEvent,
        PacketSnapshot.LevelEvent, PacketSnapshot.LevelParticles, PacketSnapshot.Sound,
        PacketSnapshot.SoundEntity, PacketSnapshot.Explode, PacketSnapshot.Animate,
        PacketSnapshot.SetCarriedItem, PacketSnapshot.EntityPositionSync, PacketSnapshot.MoveEntity,
        PacketSnapshot.TeleportEntity, PacketSnapshot.RotateHead, PacketSnapshot.SetEntityData,
        PacketSnapshot.SetEquipment, PacketSnapshot.AddEntity, PacketSnapshot.RemoveEntities,
        PacketSnapshot.Respawn, PacketSnapshot.PlayerInfoUpdate, PacketSnapshot.PlayerInfoRemove,
        PacketSnapshot.PlayerPosition, PacketSnapshot.PlayerRotation, PacketSnapshot.SetHeldSlot,
        PacketSnapshot.SetEntityMotion
{
    PlayerIdentity playerIdentity();

    long connectionId();

    long sequence();

    WireFlow flow();

    String packetTypeId();

    /** Fallback for packets that need no type-specific fields yet. */
    record Generic(PlayerIdentity playerIdentity, long connectionId, long sequence, WireFlow flow,
                   String packetTypeId) implements PacketSnapshot
    {
        public Generic(long connectionId, long sequence, WireFlow flow, String packetTypeId)
        {
            this(PlayerIdentity.NONE, connectionId, sequence, flow, packetTypeId);
        }
    }

    record CustomPayload(PlayerIdentity playerIdentity, long connectionId, long sequence, WireFlow flow,
                         String packetTypeId, String payloadTypeId, OwnedBytes payloadBytes, boolean payloadTruncated)
            implements PacketSnapshot
    {
        public CustomPayload(long connectionId, long sequence, WireFlow flow, String packetTypeId,
                             String payloadTypeId)
        {
            this(
                    PlayerIdentity.NONE, connectionId, sequence, flow, packetTypeId, payloadTypeId,
                    OwnedBytes.EMPTY, false
            );
        }
    }

    record MovePlayer(PlayerIdentity playerIdentity, long connectionId, long sequence, WireFlow flow,
                      String packetTypeId, boolean hasPosition, boolean hasRotation, double x, double y, double z,
                      float yRot, float xRot, boolean onGround, boolean horizontalCollision)
            implements PacketSnapshot
    {
        public MovePlayer(long connectionId, long sequence, WireFlow flow, String packetTypeId,
                          boolean hasPosition, boolean hasRotation, double x, double y, double z, float yRot,
                          float xRot, boolean onGround, boolean horizontalCollision)
        {
            this(
                    PlayerIdentity.NONE, connectionId, sequence, flow, packetTypeId, hasPosition,
                    hasRotation, x, y, z, yRot, xRot, onGround, horizontalCollision
            );
        }
    }

    record MoveVehicle(PlayerIdentity playerIdentity, long connectionId, long sequence, WireFlow flow,
                       String packetTypeId, double x, double y, double z, float yRot, float xRot, boolean onGround,
                       int entityId) implements PacketSnapshot
    {
        /** Clientbound move-vehicle has no entity id on the wire; owner thread resolves it. */
        public static final int UNKNOWN_ENTITY_ID = -1;

        public MoveVehicle(PlayerIdentity playerIdentity, long connectionId, long sequence,
                           WireFlow flow, String packetTypeId, double x, double y, double z, float yRot,
                           float xRot, boolean onGround)
        {
            this(
                    playerIdentity, connectionId, sequence, flow, packetTypeId, x, y, z, yRot, xRot,
                    onGround, UNKNOWN_ENTITY_ID
            );
        }

        public MoveVehicle(long connectionId, long sequence, WireFlow flow, String packetTypeId,
                           double x, double y, double z, float yRot, float xRot, boolean onGround)
        {
            this(
                    PlayerIdentity.NONE, connectionId, sequence, flow, packetTypeId, x, y, z, yRot,
                    xRot, onGround, UNKNOWN_ENTITY_ID
            );
        }

        public MoveVehicle(long connectionId, long sequence, WireFlow flow, String packetTypeId,
                           double x, double y, double z, float yRot, float xRot, boolean onGround, int entityId)
        {
            this(
                    PlayerIdentity.NONE, connectionId, sequence, flow, packetTypeId, x, y, z, yRot,
                    xRot, onGround, entityId
            );
        }
    }

    record PlayerInput(PlayerIdentity playerIdentity, long connectionId, long sequence, WireFlow flow,
                       String packetTypeId, boolean forward, boolean backward, boolean left, boolean right,
                       boolean jump, boolean shift, boolean sprint) implements PacketSnapshot
    {
        public PlayerInput(long connectionId, long sequence, WireFlow flow, String packetTypeId,
                           boolean forward, boolean backward, boolean left, boolean right, boolean jump,
                           boolean shift, boolean sprint)
        {
            this(
                    PlayerIdentity.NONE, connectionId, sequence, flow, packetTypeId, forward, backward,
                    left, right, jump, shift, sprint
            );
        }
    }

    record UseItemOn(PlayerIdentity playerIdentity, long connectionId, long sequence, WireFlow flow,
                     String packetTypeId, int handId, long blockPos, int directionId, double hitX, double hitY,
                     double hitZ, boolean inside, boolean worldBorderHit, int actionSequence)
            implements PacketSnapshot
    {
        public UseItemOn(long connectionId, long sequence, WireFlow flow, String packetTypeId,
                         int handId, long blockPos, int directionId, double hitX, double hitY, double hitZ,
                         boolean inside, boolean worldBorderHit, int actionSequence)
        {
            this(
                    PlayerIdentity.NONE, connectionId, sequence, flow, packetTypeId, handId, blockPos,
                    directionId, hitX, hitY, hitZ, inside, worldBorderHit, actionSequence
            );
        }
    }

    record UseItem(PlayerIdentity playerIdentity, long connectionId, long sequence, WireFlow flow,
                   String packetTypeId, int handId, int actionSequence, float yRot, float xRot)
            implements PacketSnapshot
    {
        public UseItem(long connectionId, long sequence, WireFlow flow, String packetTypeId,
                       int handId, int actionSequence, float yRot, float xRot)
        {
            this(
                    PlayerIdentity.NONE, connectionId, sequence, flow, packetTypeId, handId,
                    actionSequence, yRot, xRot
            );
        }
    }

    record PlayerAction(PlayerIdentity playerIdentity, long connectionId, long sequence,
                        WireFlow flow, String packetTypeId, long blockPos, int directionId, String action,
                        int actionSequence) implements PacketSnapshot
    {
        public PlayerAction(long connectionId, long sequence, WireFlow flow, String packetTypeId,
                            long blockPos, int directionId, String action, int actionSequence)
        {
            this(
                    PlayerIdentity.NONE, connectionId, sequence, flow, packetTypeId, blockPos,
                    directionId, action, actionSequence
            );
        }
    }

    record Interact(PlayerIdentity playerIdentity, long connectionId, long sequence, WireFlow flow,
                    String packetTypeId, int entityId, int handId, double hitX, double hitY, double hitZ,
                    boolean usingSecondaryAction) implements PacketSnapshot
    {
        public Interact(long connectionId, long sequence, WireFlow flow, String packetTypeId,
                        int entityId, int handId, double hitX, double hitY, double hitZ,
                        boolean usingSecondaryAction)
        {
            this(
                    PlayerIdentity.NONE, connectionId, sequence, flow, packetTypeId, entityId, handId,
                    hitX, hitY, hitZ, usingSecondaryAction
            );
        }
    }

    record Attack(PlayerIdentity playerIdentity, long connectionId, long sequence, WireFlow flow,
                  String packetTypeId, int entityId) implements PacketSnapshot
    {
        public Attack(long connectionId, long sequence, WireFlow flow, String packetTypeId,
                      int entityId)
        {
            this(PlayerIdentity.NONE, connectionId, sequence, flow, packetTypeId, entityId);
        }
    }

    record PlayerCommand(PlayerIdentity playerIdentity, long connectionId, long sequence,
                         WireFlow flow, String packetTypeId, int entityId, String action, int data)
            implements PacketSnapshot
    {
        public PlayerCommand(long connectionId, long sequence, WireFlow flow, String packetTypeId,
                             int entityId, String action, int data)
        {
            this(
                    PlayerIdentity.NONE, connectionId, sequence, flow, packetTypeId, entityId, action,
                    data
            );
        }
    }

    record AcceptTeleportation(PlayerIdentity playerIdentity, long connectionId, long sequence,
                               WireFlow flow, String packetTypeId, int teleportId, double x, double y, double z,
                               float yRot, float xRot) implements PacketSnapshot
    {
        public AcceptTeleportation(long connectionId, long sequence, WireFlow flow,
                                   String packetTypeId, int teleportId, double x, double y, double z, float yRot,
                                   float xRot)
        {
            this(
                    PlayerIdentity.NONE, connectionId, sequence, flow, packetTypeId, teleportId, x, y,
                    z, yRot, xRot
            );
        }
    }

    record Punch(PlayerIdentity playerIdentity, long connectionId, long sequence, WireFlow flow,
                 String packetTypeId) implements PacketSnapshot
    {
        public Punch(long connectionId, long sequence, WireFlow flow, String packetTypeId)
        {
            this(PlayerIdentity.NONE, connectionId, sequence, flow, packetTypeId);
        }
    }

    record ChatCommand(PlayerIdentity playerIdentity, long connectionId, long sequence,
                       WireFlow flow, String packetTypeId, String command, boolean signed)
            implements PacketSnapshot
    {
        public ChatCommand(long connectionId, long sequence, WireFlow flow, String packetTypeId,
                           String command, boolean signed)
        {
            this(PlayerIdentity.NONE, connectionId, sequence, flow, packetTypeId, command, signed);
        }
    }

    record CommandSuggestion(PlayerIdentity playerIdentity, long connectionId, long sequence,
                             WireFlow flow, String packetTypeId, int transactionId, String command)
            implements PacketSnapshot
    {
        public CommandSuggestion(long connectionId, long sequence, WireFlow flow,
                                 String packetTypeId, int transactionId, String command)
        {
            this(
                    PlayerIdentity.NONE, connectionId, sequence, flow, packetTypeId, transactionId,
                    command
            );
        }
    }

    record ClientCommand(PlayerIdentity playerIdentity, long connectionId, long sequence,
                         WireFlow flow, String packetTypeId, String action) implements PacketSnapshot
    {
        public ClientCommand(long connectionId, long sequence, WireFlow flow, String packetTypeId,
                             String action)
        {
            this(PlayerIdentity.NONE, connectionId, sequence, flow, packetTypeId, action);
        }
    }

    record BlockUpdate(PlayerIdentity playerIdentity, long connectionId, long sequence,
                       WireFlow flow, String packetTypeId, long blockPos, int blockStateId)
            implements PacketSnapshot
    {
        public BlockUpdate(long connectionId, long sequence, WireFlow flow, String packetTypeId,
                           long blockPos, int blockStateId)
        {
            this(
                    PlayerIdentity.NONE, connectionId, sequence, flow, packetTypeId, blockPos,
                    blockStateId
            );
        }
    }

    record SectionBlocksUpdate(PlayerIdentity playerIdentity, long connectionId, long sequence,
                               WireFlow flow, String packetTypeId, BlockUpdateBatch updates) implements PacketSnapshot
    {
        public SectionBlocksUpdate(long connectionId, long sequence, WireFlow flow,
                                   String packetTypeId, BlockUpdateBatch updates)
        {
            this(PlayerIdentity.NONE, connectionId, sequence, flow, packetTypeId, updates);
        }
    }

    record BlockChangedAck(PlayerIdentity playerIdentity, long connectionId, long sequence,
                           WireFlow flow, String packetTypeId, int ackSequence) implements PacketSnapshot
    {
        public BlockChangedAck(long connectionId, long sequence, WireFlow flow, String packetTypeId,
                               int ackSequence)
        {
            this(PlayerIdentity.NONE, connectionId, sequence, flow, packetTypeId, ackSequence);
        }
    }

    record BlockDestruction(PlayerIdentity playerIdentity, long connectionId, long sequence,
                            WireFlow flow, String packetTypeId, int breakerEntityId, long blockPos, int progress)
            implements PacketSnapshot
    {
        public BlockDestruction(long connectionId, long sequence, WireFlow flow,
                                String packetTypeId, int breakerEntityId, long blockPos, int progress)
        {
            this(
                    PlayerIdentity.NONE, connectionId, sequence, flow, packetTypeId, breakerEntityId,
                    blockPos, progress
            );
        }
    }

    record BlockEvent(PlayerIdentity playerIdentity, long connectionId, long sequence,
                      WireFlow flow, String packetTypeId, long blockPos, int blockId, int b0, int b1)
            implements PacketSnapshot
    {
        public BlockEvent(long connectionId, long sequence, WireFlow flow, String packetTypeId,
                          long blockPos, int blockId, int b0, int b1)
        {
            this(
                    PlayerIdentity.NONE, connectionId, sequence, flow, packetTypeId, blockPos, blockId,
                    b0, b1
            );
        }
    }

    record LevelEvent(PlayerIdentity playerIdentity, long connectionId, long sequence,
                      WireFlow flow, String packetTypeId, int eventType, int data, long blockPos, boolean global)
            implements PacketSnapshot
    {
        public LevelEvent(long connectionId, long sequence, WireFlow flow, String packetTypeId,
                          int eventType, int data, long blockPos, boolean global)
        {
            this(
                    PlayerIdentity.NONE, connectionId, sequence, flow, packetTypeId, eventType, data,
                    blockPos, global
            );
        }
    }

    record LevelParticles(PlayerIdentity playerIdentity, long connectionId, long sequence,
                          WireFlow flow, String packetTypeId, String particleTypeId, boolean overrideLimiter,
                          boolean alwaysShow, double x, double y, double z, float xDist, float yDist, float zDist,
                          float xMaxSpeed, float yMaxSpeed, float zMaxSpeed, int count, String randomizationType)
            implements PacketSnapshot
    {
        public LevelParticles(long connectionId, long sequence, WireFlow flow, String packetTypeId,
                              String particleTypeId, boolean overrideLimiter, boolean alwaysShow, double x, double y,
                              double z, float xDist, float yDist, float zDist, float xMaxSpeed, float yMaxSpeed,
                              float zMaxSpeed, int count, String randomizationType)
        {
            this(
                    PlayerIdentity.NONE, connectionId, sequence, flow, packetTypeId, particleTypeId,
                    overrideLimiter, alwaysShow, x, y, z, xDist, yDist, zDist, xMaxSpeed, yMaxSpeed,
                    zMaxSpeed, count, randomizationType
            );
        }
    }

    record Sound(PlayerIdentity playerIdentity, long connectionId, long sequence, WireFlow flow,
                 String packetTypeId, String soundId, String source, double x, double y, double z,
                 float volume, float pitch, long seed) implements PacketSnapshot
    {
        public Sound(long connectionId, long sequence, WireFlow flow, String packetTypeId,
                     String soundId, String source, double x, double y, double z, float volume,
                     float pitch, long seed)
        {
            this(
                    PlayerIdentity.NONE, connectionId, sequence, flow, packetTypeId, soundId, source,
                    x, y, z, volume, pitch, seed
            );
        }
    }

    record SoundEntity(PlayerIdentity playerIdentity, long connectionId, long sequence,
                       WireFlow flow, String packetTypeId, String soundId, String source, int entityId,
                       float volume, float pitch, long seed) implements PacketSnapshot
    {
        public SoundEntity(long connectionId, long sequence, WireFlow flow, String packetTypeId,
                           String soundId, String source, int entityId, float volume, float pitch, long seed)
        {
            this(
                    PlayerIdentity.NONE, connectionId, sequence, flow, packetTypeId, soundId, source,
                    entityId, volume, pitch, seed
            );
        }
    }

    record Explode(PlayerIdentity playerIdentity, long connectionId, long sequence, WireFlow flow,
                   String packetTypeId, double x, double y, double z, float radius, int blockCount,
                   String explosionParticleTypeId, String explosionSoundId) implements PacketSnapshot
    {
        public Explode(long connectionId, long sequence, WireFlow flow, String packetTypeId,
                       double x, double y, double z, float radius, int blockCount,
                       String explosionParticleTypeId, String explosionSoundId)
        {
            this(
                    PlayerIdentity.NONE, connectionId, sequence, flow, packetTypeId, x, y, z, radius,
                    blockCount, explosionParticleTypeId, explosionSoundId
            );
        }
    }

    record Animate(PlayerIdentity playerIdentity, long connectionId, long sequence, WireFlow flow,
                   String packetTypeId, int entityId, int action) implements PacketSnapshot
    {
        public Animate(long connectionId, long sequence, WireFlow flow, String packetTypeId,
                       int entityId, int action)
        {
            this(PlayerIdentity.NONE, connectionId, sequence, flow, packetTypeId, entityId, action);
        }
    }

    record SetCarriedItem(PlayerIdentity playerIdentity, long connectionId, long sequence,
                          WireFlow flow, String packetTypeId, int slot) implements PacketSnapshot
    {
        public SetCarriedItem(long connectionId, long sequence, WireFlow flow, String packetTypeId,
                              int slot)
        {
            this(PlayerIdentity.NONE, connectionId, sequence, flow, packetTypeId, slot);
        }
    }

    record EntityPositionSync(PlayerIdentity playerIdentity, long connectionId, long sequence,
                              WireFlow flow, String packetTypeId, int entityId, double x, double y, double z,
                              float yRot,
                              float xRot, float yHeadRot, boolean onGround, int stepCount, String pathType)
            implements PacketSnapshot
    {
        public EntityPositionSync(long connectionId, long sequence, WireFlow flow,
                                  String packetTypeId, int entityId, double x, double y, double z, float yRot,
                                  float xRot, float yHeadRot, boolean onGround, int stepCount, String pathType)
        {
            this(
                    PlayerIdentity.NONE, connectionId, sequence, flow, packetTypeId, entityId, x, y,
                    z, yRot, xRot, yHeadRot, onGround, stepCount, pathType
            );
        }
    }

    record MoveEntity(PlayerIdentity playerIdentity, long connectionId, long sequence,
                      WireFlow flow, String packetTypeId, int entityId, int stepCount, boolean hasDeltaX,
                      boolean hasDeltaZ, OwnedBytes deltaBytes, boolean deltaTruncated, float yRot, float xRot,
                      boolean onGround, boolean hasPosition, boolean hasRotation) implements PacketSnapshot
    {
        public MoveEntity(long connectionId, long sequence, WireFlow flow, String packetTypeId,
                          int entityId, int stepCount, boolean hasDeltaX, boolean hasDeltaZ,
                          OwnedBytes deltaBytes, boolean deltaTruncated, float yRot, float xRot,
                          boolean onGround, boolean hasPosition, boolean hasRotation)
        {
            this(
                    PlayerIdentity.NONE, connectionId, sequence, flow, packetTypeId, entityId,
                    stepCount, hasDeltaX, hasDeltaZ, deltaBytes, deltaTruncated, yRot, xRot, onGround,
                    hasPosition, hasRotation
            );
        }
    }

    record TeleportEntity(PlayerIdentity playerIdentity, long connectionId, long sequence,
                          WireFlow flow, String packetTypeId, int entityId, double x, double y, double z,
                          double deltaX, double deltaY, double deltaZ, float yRot, float xRot, int relativesMask,
                          boolean onGround) implements PacketSnapshot
    {
        public TeleportEntity(long connectionId, long sequence, WireFlow flow,
                              String packetTypeId, int entityId, double x, double y, double z, double deltaX,
                              double deltaY, double deltaZ, float yRot, float xRot, int relativesMask,
                              boolean onGround)
        {
            this(
                    PlayerIdentity.NONE, connectionId, sequence, flow, packetTypeId, entityId, x, y,
                    z, deltaX, deltaY, deltaZ, yRot, xRot, relativesMask, onGround
            );
        }
    }

    record RotateHead(PlayerIdentity playerIdentity, long connectionId, long sequence,
                      WireFlow flow, String packetTypeId, int entityId, float yHeadRot)
            implements PacketSnapshot
    {
        public RotateHead(long connectionId, long sequence, WireFlow flow, String packetTypeId,
                          int entityId, float yHeadRot)
        {
            this(
                    PlayerIdentity.NONE, connectionId, sequence, flow, packetTypeId, entityId,
                    yHeadRot
            );
        }
    }

    record SetEntityData(PlayerIdentity playerIdentity, long connectionId, long sequence,
                         WireFlow flow, String packetTypeId, int entityId, boolean hasSharedFlags,
                         byte sharedFlags, boolean hasPose, int poseId, boolean hasLivingFlags, byte livingFlags)
            implements PacketSnapshot
    {
        public SetEntityData(long connectionId, long sequence, WireFlow flow,
                             String packetTypeId, int entityId, boolean hasSharedFlags, byte sharedFlags,
                             boolean hasPose, int poseId, boolean hasLivingFlags, byte livingFlags)
        {
            this(
                    PlayerIdentity.NONE, connectionId, sequence, flow, packetTypeId, entityId,
                    hasSharedFlags, sharedFlags, hasPose, poseId, hasLivingFlags, livingFlags
            );
        }
    }

    record SetEquipment(PlayerIdentity playerIdentity, long connectionId, long sequence,
                        WireFlow flow, String packetTypeId, int entityId, EquipmentUpdateBatch updates)
            implements PacketSnapshot
    {
        public SetEquipment(long connectionId, long sequence, WireFlow flow,
                            String packetTypeId, int entityId, EquipmentUpdateBatch updates)
        {
            this(PlayerIdentity.NONE, connectionId, sequence, flow, packetTypeId, entityId, updates);
        }
    }

    record AddEntity(PlayerIdentity playerIdentity, long connectionId, long sequence,
                     WireFlow flow, String packetTypeId, int entityId, String uuid, String entityTypeId,
                     boolean player, double x, double y, double z, float yRot, float xRot, float yHeadRot)
            implements PacketSnapshot
    {
        public AddEntity(long connectionId, long sequence, WireFlow flow, String packetTypeId,
                         int entityId, String uuid, String entityTypeId, boolean player, double x, double y,
                         double z, float yRot, float xRot, float yHeadRot)
        {
            this(
                    PlayerIdentity.NONE, connectionId, sequence, flow, packetTypeId, entityId, uuid,
                    entityTypeId, player, x, y, z, yRot, xRot, yHeadRot
            );
        }
    }

    record RemoveEntities(PlayerIdentity playerIdentity, long connectionId, long sequence,
                          WireFlow flow, String packetTypeId, EntityIdBatch entityIds) implements PacketSnapshot
    {
        public RemoveEntities(long connectionId, long sequence, WireFlow flow,
                              String packetTypeId, EntityIdBatch entityIds)
        {
            this(PlayerIdentity.NONE, connectionId, sequence, flow, packetTypeId, entityIds);
        }
    }

    record Respawn(PlayerIdentity playerIdentity, long connectionId, long sequence,
                   WireFlow flow, String packetTypeId, String dimension, String dimensionType,
                   String gameType, String previousGameType, boolean flat, int portalCooldown,
                   int seaLevel, byte dataToKeep) implements PacketSnapshot
    {
        public Respawn(long connectionId, long sequence, WireFlow flow, String packetTypeId,
                       String dimension, String dimensionType, String gameType, String previousGameType,
                       boolean flat, int portalCooldown, int seaLevel, byte dataToKeep)
        {
            this(
                    PlayerIdentity.NONE, connectionId, sequence, flow, packetTypeId, dimension,
                    dimensionType, gameType, previousGameType, flat, portalCooldown, seaLevel,
                    dataToKeep
            );
        }
    }

    record PlayerInfoUpdate(PlayerIdentity playerIdentity, long connectionId, long sequence,
                            WireFlow flow, String packetTypeId, boolean addPlayer, PlayerInfoBatch entries)
            implements PacketSnapshot
    {
        public PlayerInfoUpdate(long connectionId, long sequence, WireFlow flow,
                                String packetTypeId, boolean addPlayer, PlayerInfoBatch entries)
        {
            this(
                    PlayerIdentity.NONE, connectionId, sequence, flow, packetTypeId, addPlayer,
                    entries
            );
        }
    }

    record PlayerInfoRemove(PlayerIdentity playerIdentity, long connectionId, long sequence,
                            WireFlow flow, String packetTypeId, OwnedStrings profileIds) implements PacketSnapshot
    {
        public PlayerInfoRemove(long connectionId, long sequence, WireFlow flow,
                                String packetTypeId, OwnedStrings profileIds)
        {
            this(PlayerIdentity.NONE, connectionId, sequence, flow, packetTypeId, profileIds);
        }
    }

    record PlayerPosition(PlayerIdentity playerIdentity, long connectionId, long sequence,
                          WireFlow flow, String packetTypeId, int entityId, double x, double y, double z,
                          float yRot, float xRot, int relativesMask) implements PacketSnapshot
    {
        public PlayerPosition(long connectionId, long sequence, WireFlow flow,
                              String packetTypeId, int entityId, double x, double y, double z, float yRot,
                              float xRot, int relativesMask)
        {
            this(
                    PlayerIdentity.NONE, connectionId, sequence, flow, packetTypeId, entityId, x, y,
                    z, yRot, xRot, relativesMask
            );
        }
    }

    record PlayerRotation(PlayerIdentity playerIdentity, long connectionId, long sequence,
                          WireFlow flow, String packetTypeId, float yRot, boolean relativeY, float xRot,
                          boolean relativeX) implements PacketSnapshot
    {
        public PlayerRotation(long connectionId, long sequence, WireFlow flow,
                              String packetTypeId, float yRot, boolean relativeY, float xRot, boolean relativeX)
        {
            this(
                    PlayerIdentity.NONE, connectionId, sequence, flow, packetTypeId, yRot, relativeY,
                    xRot, relativeX
            );
        }
    }

    record SetHeldSlot(PlayerIdentity playerIdentity, long connectionId, long sequence,
                       WireFlow flow, String packetTypeId, int slot) implements PacketSnapshot
    {
        public SetHeldSlot(long connectionId, long sequence, WireFlow flow, String packetTypeId,
                           int slot)
        {
            this(PlayerIdentity.NONE, connectionId, sequence, flow, packetTypeId, slot);
        }
    }

    record SetEntityMotion(PlayerIdentity playerIdentity, long connectionId, long sequence,
                           WireFlow flow, String packetTypeId, int entityId, double deltaX, double deltaY,
                           double deltaZ) implements PacketSnapshot
    {
        public SetEntityMotion(long connectionId, long sequence, WireFlow flow,
                               String packetTypeId, int entityId, double deltaX, double deltaY, double deltaZ)
        {
            this(
                    PlayerIdentity.NONE, connectionId, sequence, flow, packetTypeId, entityId,
                    deltaX, deltaY, deltaZ
            );
        }
    }
}
