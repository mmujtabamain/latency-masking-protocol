package com.mmujtabamain.lmpmc.preview;

import com.mmujtabamain.lmpmc.preview.PreviewElements.EncodedStack;
import com.mmujtabamain.lmpmc.preview.PreviewElements.Hand;
import com.mmujtabamain.lmpmc.preview.PreviewEnvironment.MovementState;
import com.mmujtabamain.lmpmc.preview.PreviewEnvironment.StatusState;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;

/** Pure in-memory fake of the Minecraft-facing preview adapter for policy tests. */
final class FakePreviewEnvironment implements PreviewEnvironment
{
    int localPlayerEntityId = 1;
    final Set<Integer> wrongLevelPublishers = new HashSet<>();
    final Map<Integer, Integer> publisherEntities = new HashMap<>();
    final Set<Long> unloadedBlocks = new HashSet<>();
    final Set<Integer> invalidStateIds = new HashSet<>();
    final Set<Integer> blockEntityStates = new HashSet<>();
    Predicate<byte[]> stackValidator = bytes -> true;

    final Map<Integer, MovementState> confirmedMovement = new HashMap<>();
    final Map<Integer, StatusState> confirmedStatus = new HashMap<>();
    final Map<Long, Integer> confirmedBlocks = new HashMap<>();

    final Map<Integer, MovementState> displayMovement = new HashMap<>();
    final Map<Integer, Integer> displayLivingFlags = new HashMap<>();
    final Map<Integer, byte[]> displayMainHand = new HashMap<>();
    final Map<Integer, byte[]> displayOffHand = new HashMap<>();
    final Map<Long, Integer> displayBlocks = new HashMap<>();

    final List<MovementState> appliedMovement = new ArrayList<>();
    final List<MovementState> restoredMovement = new ArrayList<>();
    final List<MovementState> authoritativeMovement = new ArrayList<>();
    final List<Integer> appliedLiving = new ArrayList<>();
    final List<Integer> restoredLiving = new ArrayList<>();
    final List<HandCall> appliedHands = new ArrayList<>();
    final List<HandCall> restoredHands = new ArrayList<>();
    final List<BlockCall> appliedBlocks = new ArrayList<>();
    final List<BlockCall> restoredBlocks = new ArrayList<>();
    final List<BlockCall> authoritativeBlocks = new ArrayList<>();

    String failOn;
    int interpolationCalls;

    record BlockCall(long blockPos, int stateId)
    {
    }

    record HandCall(Hand hand, byte[] bytes)
    {
        @Override
        public boolean equals(Object other)
        {
            return other instanceof HandCall call && call.hand == hand
                && Arrays.equals(call.bytes, bytes);
        }

        @Override
        public int hashCode()
        {
            return 31 * hand.hashCode() + Arrays.hashCode(bytes);
        }
    }

    void addRemotePlayer(int publisherId, int entityId, MovementState movement, StatusState status)
    {
        publisherEntities.put(publisherId, entityId);
        confirmedMovement.put(entityId, movement);
        displayMovement.put(entityId, movement);
        confirmedStatus.put(entityId, status);
        displayLivingFlags.put(entityId, status.livingFlags());
        displayMainHand.put(entityId, status.mainHand().bytes());
        displayOffHand.put(entityId, status.offHand().bytes());
    }

    void setConfirmedMovement(int entityId, MovementState movement)
    {
        confirmedMovement.put(entityId, movement);
        displayMovement.put(entityId, movement);
    }

    void setConfirmedStatus(int entityId, StatusState status)
    {
        confirmedStatus.put(entityId, status);
        displayLivingFlags.put(entityId, status.livingFlags());
        displayMainHand.put(entityId, status.mainHand().bytes());
        displayOffHand.put(entityId, status.offHand().bytes());
    }

    /** Simulates the vanilla handler applying an authoritative packet when no preview was active. */
    void simulateVanillaMovement(int entityId, MovementState state)
    {
        displayMovement.put(entityId, state);
        confirmedMovement.put(entityId, state);
    }

    /** Simulates the vanilla handler applying an authoritative block update with no active preview. */
    void simulateVanillaBlock(long blockPos, int stateId)
    {
        displayBlocks.put(blockPos, stateId);
        confirmedBlocks.put(blockPos, stateId);
    }

    void setBlock(long blockPos, int stateId)
    {
        confirmedBlocks.put(blockPos, stateId);
        displayBlocks.put(blockPos, stateId);
    }

    private void maybeFail(String operation)
    {
        if (operation.equals(failOn))
        {
            throw new IllegalStateException("injected failure: " + operation);
        }
    }

    @Override
    public int localPlayerEntityId()
    {
        return localPlayerEntityId;
    }

    @Override
    public boolean isPublisherInCurrentLevel(int publisherId)
    {
        return !wrongLevelPublishers.contains(publisherId);
    }

    @Override
    public int resolveRemotePlayerEntity(int publisherId)
    {
        return publisherEntities.getOrDefault(publisherId, -1);
    }

    @Override
    public boolean isBlockLoaded(long blockPos)
    {
        return !unloadedBlocks.contains(blockPos);
    }

    @Override
    public boolean isValidBlockStateId(int stateId)
    {
        return stateId >= 0 && !invalidStateIds.contains(stateId);
    }

    @Override
    public boolean isBlockEntityState(int stateId)
    {
        return blockEntityStates.contains(stateId);
    }

    @Override
    public boolean isValidEncodedStack(byte[] encodedStack)
    {
        maybeFail("isValidEncodedStack");
        return stackValidator.test(encodedStack);
    }

    @Override
    public MovementState confirmedMovement(int entityId)
    {
        maybeFail("confirmedMovement");
        return confirmedMovement.get(entityId);
    }

    @Override
    public StatusState confirmedStatus(int entityId)
    {
        maybeFail("confirmedStatus");
        return confirmedStatus.get(entityId);
    }

    @Override
    public int confirmedBlockState(long blockPos)
    {
        maybeFail("confirmedBlock");
        return confirmedBlocks.getOrDefault(blockPos, -1);
    }

    @Override
    public void applyMovementDirect(int entityId, MovementState state)
    {
        maybeFail("applyMovement");
        appliedMovement.add(state);
        displayMovement.put(entityId, state);
    }

    @Override
    public void applyMovementPoseDirect(int entityId, MovementState state)
    {
        maybeFail("applyMovementPose");
        MovementState current = displayMovement.get(entityId);
        if (current == null) displayMovement.put(entityId, state);
        else displayMovement.put(entityId, new MovementState(current.x(), current.y(),
            current.z(), current.yRot(), current.xRot(), state.headYaw(), state.flags()));
    }

    @Override
    public void restoreMovementDirect(int entityId, MovementState confirmedState)
    {
        maybeFail("restoreMovement");
        restoredMovement.add(confirmedState);
        displayMovement.put(entityId, confirmedState);
    }

    @Override
    public void applyMovementAuthoritativeDirect(int entityId, MovementState authoritativeState)
    {
        maybeFail("authoritativeMovement");
        authoritativeMovement.add(authoritativeState);
        displayMovement.put(entityId, authoritativeState);
        confirmedMovement.put(entityId, authoritativeState);
    }

    @Override
    public void applyLivingFlagsDirect(int entityId, int livingFlags)
    {
        maybeFail("applyLiving");
        appliedLiving.add(livingFlags);
        displayLivingFlags.put(entityId, livingFlags);
    }

    @Override
    public void restoreLivingFlagsDirect(int entityId, int confirmedLivingFlags)
    {
        maybeFail("restoreLiving");
        restoredLiving.add(confirmedLivingFlags);
        displayLivingFlags.put(entityId, confirmedLivingFlags);
    }

    @Override
    public void applyHandDirect(int entityId, Hand hand, byte[] encodedStack)
    {
        maybeFail(hand == Hand.MAIN_HAND ? "applyMain" : "applyOff");
        appliedHands.add(new HandCall(hand, encodedStack.clone()));
        if (hand == Hand.MAIN_HAND)
        {
            displayMainHand.put(entityId, encodedStack.clone());
        }
        else
        {
            displayOffHand.put(entityId, encodedStack.clone());
        }
    }

    @Override
    public void restoreHandDirect(int entityId, Hand hand, byte[] confirmedEncodedStack)
    {
        maybeFail(hand == Hand.MAIN_HAND ? "restoreMain" : "restoreOff");
        restoredHands.add(new HandCall(hand, confirmedEncodedStack.clone()));
        if (hand == Hand.MAIN_HAND)
        {
            displayMainHand.put(entityId, confirmedEncodedStack.clone());
        }
        else
        {
            displayOffHand.put(entityId, confirmedEncodedStack.clone());
        }
    }

    @Override
    public void applyBlockDirect(long blockPos, int stateId)
    {
        maybeFail("applyBlock");
        appliedBlocks.add(new BlockCall(blockPos, stateId));
        displayBlocks.put(blockPos, stateId);
    }

    @Override
    public void restoreBlockDirect(long blockPos, int confirmedStateId)
    {
        maybeFail("restoreBlock");
        restoredBlocks.add(new BlockCall(blockPos, confirmedStateId));
        displayBlocks.put(blockPos, confirmedStateId);
    }

    @Override
    public void applyBlockAuthoritativeDirect(long blockPos, int newStateId)
    {
        maybeFail("authoritativeBlock");
        authoritativeBlocks.add(new BlockCall(blockPos, newStateId));
        displayBlocks.put(blockPos, newStateId);
        confirmedBlocks.put(blockPos, newStateId);
    }

    static EncodedStack stack(int... bytes)
    {
        byte[] value = new byte[bytes.length];
        for (int i = 0; i < bytes.length; i++)
        {
            value[i] = (byte) bytes[i];
        }
        return EncodedStack.ofPreview(value);
    }

    static byte[] bytes(int... values)
    {
        byte[] result = new byte[values.length];
        for (int i = 0; i < values.length; i++)
        {
            result[i] = (byte) values[i];
        }
        return result;
    }

    static HandCall handCall(Hand hand, byte[] bytes)
    {
        return new HandCall(hand, bytes.clone());
    }
}
