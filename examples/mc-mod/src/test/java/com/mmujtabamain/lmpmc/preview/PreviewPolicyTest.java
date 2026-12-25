package com.mmujtabamain.lmpmc.preview;

import com.mmujtabamain.lmpmc.preview.PreviewElements.BlockElement;
import com.mmujtabamain.lmpmc.preview.PreviewElements.Hand;
import com.mmujtabamain.lmpmc.preview.PreviewElements.MovementElement;
import com.mmujtabamain.lmpmc.preview.PreviewElements.StatusElement;
import com.mmujtabamain.lmpmc.preview.PreviewEnvironment.AuthoritativeMovement;
import com.mmujtabamain.lmpmc.preview.PreviewEnvironment.MovementState;
import com.mmujtabamain.lmpmc.preview.PreviewEnvironment.StatusState;
import com.mmujtabamain.lmpmc.preview.PreviewMetrics.Counter;
import com.mmujtabamain.lmpmc.preview.PreviewPolicy.Outcome;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PreviewPolicyTest
{
    private static final int PUBLISHER = 7;
    private static final int OTHER_PUBLISHER = 8;
    private static final int ENTITY = 42;
    private static final int OTHER_ENTITY = 43;

    private static final MovementState CONFIRMED_MOVE =
            new MovementState(
                    1.0, 64.0, 2.0, 10.0F, 5.0F, 15.0F,
                    MovementElement.FLAG_ON_GROUND
            );
    private static final MovementState OTHER_CONFIRMED_MOVE =
            new MovementState(50.0, 70.0, -5.0, 90.0F, -10.0F, 95.0F, 0);
    private static final StatusState CONFIRMED_STATUS = new StatusState(
            0,
            FakePreviewEnvironment.stack(0), FakePreviewEnvironment.stack(0)
    );
    private static final StatusState OTHER_CONFIRMED_STATUS = new StatusState(
            0,
            FakePreviewEnvironment.stack(9), FakePreviewEnvironment.stack(9)
    );

    private FakePreviewEnvironment environment;
    private MutableClock clock;
    private PreviewPolicy policy;

    @BeforeEach
    void setUp()
    {
        environment = new FakePreviewEnvironment();
        clock = new MutableClock();
        policy = new PreviewPolicy(environment, clock, 1000L);
        environment.addRemotePlayer(PUBLISHER, ENTITY, CONFIRMED_MOVE, CONFIRMED_STATUS);
        environment.addRemotePlayer(
                OTHER_PUBLISHER, OTHER_ENTITY, OTHER_CONFIRMED_MOVE,
                OTHER_CONFIRMED_STATUS
        );
        environment.setBlock(100L, 10);
    }

    private static byte[] movementBytes(double x, double y, double z, float yRot, float xRot,
                                        float headYaw, int flags)
    {
        return PreviewElements.encodeMovement(
                new MovementElement(x, y, z, yRot, xRot, headYaw, flags));
    }

    private static byte[] blockBytes(long pos, int stateId)
    {
        return PreviewElements.encodeBlock(new BlockElement(pos, stateId));
    }

    private static byte[] statusBytes(int livingFlags, byte[] main, byte[] off)
    {
        return PreviewElements.encodeStatus(StatusElement.of(livingFlags, main, off));
    }

    private static AuthoritativeMovement fullMove(double x, double y, double z, float yRot,
                                                  float xRot, float headYaw, boolean onGround, int flags)
    {
        return new AuthoritativeMovement(
                true, x, y, z, true, yRot, xRot, true, headYaw, true,
                onGround, true, flags
        );
    }

    @Test
    void movementPreviewAppliesDirectlyAndCoverageRestoresConfirmed()
    {
        byte[] preview = movementBytes(
                1.5, 64.5, 2.5, 20.0F, 6.0F, 25.0F,
                MovementElement.FLAG_ON_GROUND | MovementElement.FLAG_SNEAKING
        );

        assertEquals(
                Outcome.APPLIED,
                policy.onPreview(PUBLISHER, PreviewElements.STREAM_MOVEMENT, 5, preview)
        );
        assertEquals(1, environment.appliedMovement.size());
        assertEquals(
                new MovementState(1.5, 64.5, 2.5, 20.0F, 6.0F, 25.0F, 3),
                environment.displayMovement.get(ENTITY)
        );
        assertTrue(policy.overlay().hasActiveMovement(ENTITY));
        assertEquals(5, policy.overlay().activeMovementSequence(ENTITY));
        assertEquals(1, policy.metrics().get(Counter.APPLIED_MOVEMENT));

        policy.onCoverage(PUBLISHER, PreviewElements.STREAM_MOVEMENT, 5);
        assertEquals(1, environment.restoredMovement.size());
        assertEquals(CONFIRMED_MOVE, environment.restoredMovement.get(0));
        assertEquals(CONFIRMED_MOVE, environment.displayMovement.get(ENTITY));
        assertFalse(policy.overlay().hasActiveMovement(ENTITY));
        assertEquals(1, policy.metrics().get(Counter.RESTORED_MOVEMENT));
        assertEquals(1, policy.metrics().get(Counter.RESTORED_BY_COVERAGE));
        assertEquals(0, environment.interpolationCalls);

        // A later sequence still works after coverage and restores again from the confirmed base.
        assertEquals(
                Outcome.APPLIED, policy.onPreview(
                        PUBLISHER,
                        PreviewElements.STREAM_MOVEMENT, 6, preview
                )
        );
        assertEquals(2, environment.appliedMovement.size());
    }

    @Test
    void coverageDoesNotRestoreUncoveredSequenceOrOtherPublisherOrStream()
    {
        byte[] preview = movementBytes(3.0, 64.0, 2.0, 10.0F, 5.0F, 15.0F, 1);
        byte[] otherPreview = movementBytes(50.0, 71.0, -5.0, 90.0F, -10.0F, 95.0F, 0);

        assertEquals(Outcome.APPLIED, policy.onPreview(PUBLISHER, 1, 5, preview));
        assertEquals(Outcome.APPLIED, policy.onPreview(OTHER_PUBLISHER, 1, 5, otherPreview));
        assertEquals(Outcome.APPLIED, policy.onPreview(PUBLISHER, 3, 5, blockBytes(100L, 20)));

        policy.onCoverage(PUBLISHER, 1, 4);
        assertTrue(policy.overlay().hasActiveMovement(ENTITY));
        assertEquals(3.0, environment.displayMovement.get(ENTITY).x());

        policy.onCoverage(PUBLISHER, 3, 5);
        assertEquals(10, environment.displayBlocks.get(100L));
        assertTrue(policy.overlay().hasActiveMovement(ENTITY));

        policy.onCoverage(OTHER_PUBLISHER, 1, 5);
        assertTrue(policy.overlay().hasActiveMovement(ENTITY));
        assertFalse(policy.overlay().hasActiveMovement(OTHER_ENTITY));

        policy.onCoverage(PUBLISHER, 1, 5);
        assertEquals(CONFIRMED_MOVE, environment.displayMovement.get(ENTITY));
        assertFalse(policy.overlay().hasActiveMovement(ENTITY));
        assertEquals(2, policy.metrics().get(Counter.RESTORED_MOVEMENT));
        assertEquals(1, policy.metrics().get(Counter.RESTORED_BLOCK));
    }

    @Test
    void authoritativeMovementReplacesDirectlyWithNoInterpolationOrGhostRestore()
    {
        assertEquals(
                Outcome.APPLIED, policy.onPreview(
                        PUBLISHER, 1, 5,
                        movementBytes(1.5, 64.5, 2.5, 20.0F, 6.0F, 25.0F, 3)
                )
        );
        AuthoritativeMovement authoritative =
                fullMove(9.0, 65.0, 3.0, -20.0F, 15.0F, 25.0F, false, MovementElement.FLAG_SPRINTING);

        assertTrue(policy.onAuthoritativeMovement(ENTITY, authoritative));
        MovementState expected = new MovementState(
                9.0, 65.0, 3.0, -20.0F, 15.0F, 25.0F,
                MovementElement.FLAG_SPRINTING
        );
        assertEquals(List.of(expected), environment.authoritativeMovement);
        assertEquals(expected, environment.displayMovement.get(ENTITY));
        assertFalse(policy.overlay().hasActiveMovement(ENTITY));
        assertEquals(1, policy.metrics().get(Counter.AUTHORITATIVE_MOVEMENT));
        assertEquals(1, policy.metrics().get(Counter.AUTHORITATIVE_REPLACEMENTS));
        assertEquals(0, environment.restoredMovement.size());

        // The next coverage only releases the barrier; it must not restore the old preview/confirmed.
        policy.onCoverage(PUBLISHER, 1, 5);
        assertEquals(0, environment.restoredMovement.size());
        assertEquals(expected, environment.displayMovement.get(ENTITY));
        assertEquals(0, environment.interpolationCalls);

        // A later preview applies over the new confirmed base and restores to the authoritative state.
        assertEquals(
                Outcome.APPLIED, policy.onPreview(
                        PUBLISHER, 1, 6,
                        movementBytes(9.5, 65.0, 3.0, -20.0F, 15.0F, 25.0F, 1)
                )
        );
        policy.onCoverage(PUBLISHER, 1, 6);
        assertEquals(expected, environment.displayMovement.get(ENTITY));
    }

    @Test
    void authoritativeMovementBarrierQueuesNewerPreviewAndDropsStalePending()
    {
        AuthoritativeMovement authoritative =
                fullMove(9.0, 65.0, 3.0, -20.0F, 15.0F, 25.0F, true, 1);
        assertFalse(policy.onAuthoritativeMovement(ENTITY, authoritative));
        MovementState authoritativeState = new MovementState(
                9.0, 65.0, 3.0, -20.0F, 15.0F,
                25.0F, 1
        );
        environment.simulateVanillaMovement(ENTITY, authoritativeState);
        assertEquals(authoritativeState, environment.displayMovement.get(ENTITY));

        // Preview arrives during the barrier: it must not overwrite the authoritative state yet.
        assertEquals(
                Outcome.QUEUED, policy.onPreview(
                        PUBLISHER, 1, 6,
                        movementBytes(9.5, 65.5, 3.0, -20.0F, 15.0F, 25.0F, 1)
                )
        );
        assertEquals(0, environment.appliedMovement.size());
        assertEquals(authoritativeState, environment.displayMovement.get(ENTITY));
        assertEquals(1, policy.metrics().get(Counter.QUEUED));

        // Coverage 5 is older than pending 6, so the barrier releases and the newer preview applies.
        policy.onCoverage(PUBLISHER, 1, 5);
        assertEquals(1, environment.appliedMovement.size());
        assertEquals(9.5, environment.displayMovement.get(ENTITY).x());
        assertTrue(policy.overlay().hasActiveMovement(ENTITY));

        // Authoritative update while active replaces directly and starts a new barrier.
        AuthoritativeMovement nextAuthoritative =
                fullMove(10.0, 65.0, 3.0, -20.0F, 15.0F, 25.0F, true, 1);
        assertTrue(policy.onAuthoritativeMovement(ENTITY, nextAuthoritative));
        assertEquals(10.0, environment.displayMovement.get(ENTITY).x());

        // Pending sequence covered by the next coverage is dropped without overwriting authority.
        assertEquals(
                Outcome.QUEUED, policy.onPreview(
                        PUBLISHER, 1, 7,
                        movementBytes(99.0, 65.0, 3.0, 0.0F, 0.0F, 0.0F, 1)
                )
        );
        policy.onCoverage(PUBLISHER, 1, 7);
        assertEquals(10.0, environment.displayMovement.get(ENTITY).x());
        assertEquals(1, environment.appliedMovement.size());
        assertEquals(1, policy.metrics().get(Counter.DROPPED_COVERED));

        // Barrier released; next sequence applies directly.
        assertEquals(
                Outcome.APPLIED, policy.onPreview(
                        PUBLISHER, 1, 8,
                        movementBytes(11.0, 65.0, 3.0, 0.0F, 0.0F, 0.0F, 1)
                )
        );
        assertEquals(11.0, environment.displayMovement.get(ENTITY).x());
    }

    @Test
    void modeChangeRestoresAllActivePreviewsAndClearsOverlay()
    {
        assertEquals(
                Outcome.APPLIED, policy.onPreview(
                        PUBLISHER, 1, 5,
                        movementBytes(1.5, 64.5, 2.5, 20.0F, 6.0F, 25.0F, 3)
                )
        );
        assertEquals(Outcome.APPLIED, policy.onPreview(PUBLISHER, 3, 5, blockBytes(100L, 20)));
        assertEquals(
                Outcome.APPLIED, policy.onPreview(
                        PUBLISHER, 4, 5,
                        statusBytes(
                                1, FakePreviewEnvironment.bytes(1, 2),
                                FakePreviewEnvironment.bytes(0)
                        )
                )
        );
        assertEquals(20, environment.displayBlocks.get(100L));
        assertEquals(1, environment.displayLivingFlags.get(ENTITY));

        policy.onModeChange();

        assertEquals(CONFIRMED_MOVE, environment.displayMovement.get(ENTITY));
        assertEquals(10, environment.displayBlocks.get(100L));
        assertEquals(0, environment.displayLivingFlags.get(ENTITY));
        assertFalse(policy.overlay().hasActiveMovement(ENTITY));
        assertTrue(policy.previewedBlockPositions().isEmpty());
        assertEquals(CONFIRMED_MOVE, environment.displayMovement.get(ENTITY));

        // A fresh preview after re-enable applies normally.
        assertEquals(
                Outcome.APPLIED, policy.onPreview(
                        PUBLISHER, 1, 6,
                        movementBytes(4.0, 64.0, 2.0, 10.0F, 5.0F, 15.0F, 1)
                )
        );
        assertEquals(4.0, environment.displayMovement.get(ENTITY).x());
    }

    @Test
    void coveredDuplicateAndLateSequencesAreSuppressed()
    {
        policy.onCoverage(PUBLISHER, 1, 5);
        byte[] covered = movementBytes(5.0, 64.0, 2.0, 0.0F, 0.0F, 0.0F, 1);
        assertEquals(Outcome.DROPPED_COVERED, policy.onPreview(PUBLISHER, 1, 5, covered));
        assertEquals(Outcome.DROPPED_COVERED, policy.onPreview(PUBLISHER, 1, 4, covered));
        assertEquals(0, environment.appliedMovement.size());

        byte[] preview = movementBytes(6.0, 64.0, 2.0, 0.0F, 0.0F, 0.0F, 1);
        assertEquals(Outcome.APPLIED, policy.onPreview(PUBLISHER, 1, 6, preview));
        assertEquals(Outcome.DROPPED_DUPLICATE, policy.onPreview(PUBLISHER, 1, 6, preview));
        assertEquals(Outcome.DROPPED_COVERED, policy.onPreview(PUBLISHER, 1, 5, preview));
        assertEquals(1, environment.appliedMovement.size());
        assertEquals(1, policy.metrics().get(Counter.DROPPED_DUPLICATE));

        // Same sequence on another publisher/stream is independent.
        assertEquals(
                Outcome.APPLIED, policy.onPreview(
                        OTHER_PUBLISHER, 1, 6,
                        movementBytes(50.0, 70.0, -5.0, 90.0F, -10.0F, 95.0F, 0)
                )
        );
        assertEquals(2, environment.appliedMovement.size());
    }

    @Test
    void staleServerPositionsAdvanceConfirmedBaseButKeepNewerPreviewDisplayed()
    {
        byte[] first = movementBytes(1.5, 64.5, 2.5, 20.0F, 6.0F, 25.0F, 3);
        byte[] second = movementBytes(2.5, 64.5, 2.5, 20.0F, 6.0F, 25.0F, 3);
        byte[] third = movementBytes(3.5, 64.5, 2.5, 20.0F, 6.0F, 25.0F, 3);
        assertEquals(Outcome.APPLIED, policy.onPreview(PUBLISHER, 1, 5, first));
        assertEquals(Outcome.APPLIED, policy.onPreview(PUBLISHER, 1, 6, second));
        assertEquals(Outcome.APPLIED, policy.onPreview(PUBLISHER, 1, 7, third));

        assertEquals(
                PreviewPolicy.AuthoritativeMovementDecision.STALE_KEPT_PREVIEW,
                policy.onAuthoritativeMovementChecked(
                        ENTITY,
                        fullMove(1.5, 64.5, 2.5, 20.0F, 6.0F, 25.0F, false, 3)
                )
        );
        assertEquals(3.5, environment.displayMovement.get(ENTITY).x());
        assertEquals(1.5, policy.confirmedMovementState(ENTITY).x());
        assertTrue(policy.overlay().hasActiveMovement(ENTITY));

        assertEquals(
                PreviewPolicy.AuthoritativeMovementDecision.STALE_KEPT_PREVIEW,
                policy.onAuthoritativeMovementChecked(
                        ENTITY,
                        fullMove(2.5, 64.5, 2.5, 20.0F, 6.0F, 25.0F, false, 3)
                )
        );
        assertEquals(3.5, environment.displayMovement.get(ENTITY).x());
        assertEquals(2.5, policy.confirmedMovementState(ENTITY).x());
        assertTrue(policy.overlay().hasActiveMovement(ENTITY));
        assertEquals(0, environment.authoritativeMovement.size());
        assertEquals(2, policy.metrics().get(Counter.STALE_AUTHORITATIVE_SKIPPED));

        // Quantized server rotation within tolerance matches active preview content -> confirm, no jump.
        assertEquals(
                PreviewPolicy.AuthoritativeMovementDecision.CONFIRMED_PREVIEW,
                policy.onAuthoritativeMovementChecked(
                        ENTITY,
                        fullMove(3.5, 64.5, 2.5, 21.0F, 6.0F, 25.0F, false, 3)
                )
        );
        assertEquals(3.5, environment.displayMovement.get(ENTITY).x());
        assertFalse(policy.overlay().hasActiveMovement(ENTITY));
        assertEquals(3.5, policy.confirmedMovementState(ENTITY).x());
        assertEquals(1, policy.metrics().get(Counter.AUTHORITATIVE_CONFIRMED));
        assertEquals(0, policy.metrics().get(Counter.AUTHORITATIVE_REPLACEMENTS));

        // Even when no preview is active, a changed authoritative position raises a barrier
        // until coverage so late stale previews cannot rewind it.
        AuthoritativeMovement moved = fullMove(12.0, 64.0, 2.0, 10.0F, 5.0F, 15.0F, true, 1);
        assertEquals(
                PreviewPolicy.AuthoritativeMovementDecision.PASS_THROUGH,
                policy.onAuthoritativeMovementChecked(ENTITY, moved)
        );
        environment.simulateVanillaMovement(
                ENTITY,
                new MovementState(12.0, 64.0, 2.0, 10.0F, 5.0F, 15.0F, 1)
        );
        assertEquals(
                Outcome.QUEUED, policy.onPreview(
                        PUBLISHER, 1, 20,
                        movementBytes(12.5, 64.0, 2.0, 10.0F, 5.0F, 15.0F, 1)
                )
        );
        policy.onCoverage(PUBLISHER, 1, 19);
        assertEquals(12.5, environment.displayMovement.get(ENTITY).x());
        policy.onCoverage(PUBLISHER, 1, 20);
        assertFalse(policy.overlay().hasActiveMovement(ENTITY));
        assertEquals(12.0, environment.displayMovement.get(ENTITY).x());

        // A stationary periodic sync with no overlay does not block the next preview after idle.
        assertEquals(
                PreviewPolicy.AuthoritativeMovementDecision.PASS_THROUGH,
                policy.onAuthoritativeMovementChecked(
                        ENTITY,
                        fullMove(12.0, 64.0, 2.0, 10.0F, 5.0F, 15.0F, true, 1)
                )
        );
        assertEquals(
                Outcome.APPLIED, policy.onPreview(
                        PUBLISHER, 1, 21,
                        movementBytes(13.0, 64.0, 2.0, 10.0F, 5.0F, 15.0F, 1)
                )
        );
        assertTrue(policy.overlay().hasActiveMovement(ENTITY));
    }

    @Test
    void rotationOnlyAuthoritativeMatchConfirmsInPlacePreviewWithoutSnap()
    {
        assertEquals(
                Outcome.APPLIED, policy.onPreview(
                        PUBLISHER, 1, 5,
                        movementBytes(1.0, 64.0, 2.0, 90.0F, 10.0F, 95.0F, 1)
                )
        );
        AuthoritativeMovement rotation = new AuthoritativeMovement(
                false, 0, 0, 0, true,
                91.0F, 10.0F, false, 0.0F, false, false, false, 0
        );
        assertEquals(
                PreviewPolicy.AuthoritativeMovementDecision.CONFIRMED_PREVIEW,
                policy.onAuthoritativeMovementChecked(ENTITY, rotation)
        );
        assertFalse(policy.overlay().hasActiveMovement(ENTITY));
        assertEquals(90.0F, environment.displayMovement.get(ENTITY).yRot());
        assertEquals(0, environment.authoritativeMovement.size());
        assertEquals(1, policy.metrics().get(Counter.AUTHORITATIVE_CONFIRMED));
    }

    @Test
    void correctionBackToPreviouslyConsumedPoseIsNotMistakenForStale()
    {
        byte[] first = movementBytes(1.5, 64.0, 2.0, 10.0F, 5.0F, 15.0F, 1);
        byte[] second = movementBytes(2.5, 64.0, 2.0, 10.0F, 5.0F, 15.0F, 1);
        assertEquals(Outcome.APPLIED, policy.onPreview(PUBLISHER, 1, 5, first));
        assertEquals(Outcome.APPLIED, policy.onPreview(PUBLISHER, 1, 6, second));
        assertEquals(
                PreviewPolicy.AuthoritativeMovementDecision.STALE_KEPT_PREVIEW,
                policy.onAuthoritativeMovementChecked(
                        ENTITY,
                        fullMove(1.5, 64.0, 2.0, 10.0F, 5.0F, 15.0F, true, 1)
                )
        );
        assertEquals(2.5, environment.displayMovement.get(ENTITY).x());
        // Returning to the already-consumed pose is a real correction, not a new prediction.
        assertEquals(
                PreviewPolicy.AuthoritativeMovementDecision.REPLACED,
                policy.onAuthoritativeMovementChecked(
                        ENTITY,
                        fullMove(1.5, 64.0, 2.0, 10.0F, 5.0F, 15.0F, true, 1)
                )
        );
        assertEquals(1.5, environment.displayMovement.get(ENTITY).x());
        assertEquals(
                List.of(new MovementState(1.5, 64.0, 2.0, 10.0F, 5.0F, 15.0F, 1)),
                environment.authoritativeMovement
        );
    }

    @Test
    void partialAuthoritativeMovementAndFlagsDoNotRewindActivePreviewPosition()
    {
        byte[] preview = movementBytes(1.5, 64.5, 2.5, 20.0F, 6.0F, 25.0F, 3);
        assertEquals(Outcome.APPLIED, policy.onPreview(PUBLISHER, 1, 5, preview));
        AuthoritativeMovement headOnly = new AuthoritativeMovement(
                false, 0, 0, 0, false, 0, 0,
                true, 22.0F, false, false, false, 0
        );
        assertTrue(policy.onAuthoritativeMovement(ENTITY, headOnly));
        // Head-only server update advances confirmed metadata, but location stays on the preview.
        MovementState expectedConfirmed = new MovementState(
                1.0, 64.0, 2.0, 10.0F, 5.0F, 22.0F,
                MovementElement.FLAG_ON_GROUND
        );
        assertEquals(
                new MovementState(1.5, 64.5, 2.5, 20.0F, 6.0F, 25.0F, 3),
                environment.displayMovement.get(ENTITY)
        );
        assertEquals(expectedConfirmed, policy.confirmedMovementState(ENTITY));
        assertEquals(0, environment.authoritativeMovement.size());

        policy.onCoverage(PUBLISHER, 1, 5);
        assertEquals(expectedConfirmed, environment.displayMovement.get(ENTITY));
        assertEquals(List.of(expectedConfirmed), environment.restoredMovement);

        assertEquals(
                Outcome.APPLIED, policy.onPreview(
                        PUBLISHER, 1, 6,
                        movementBytes(3.0, 64.0, 2.0, 10.0F, 5.0F, 22.0F, 1)
                )
        );
        assertTrue(policy.onAuthoritativeMovementFlags(
                ENTITY,
                MovementElement.FLAG_ON_GROUND | MovementElement.FLAG_SPRINTING
        ));
        assertEquals(3.0, environment.displayMovement.get(ENTITY).x());
        assertEquals(2, policy.metrics().get(Counter.STALE_AUTHORITATIVE_SKIPPED));
        policy.onCoverage(PUBLISHER, 1, 6);
        MovementState flagsState = new MovementState(
                1.0, 64.0, 2.0, 10.0F, 5.0F, 22.0F,
                MovementElement.FLAG_ON_GROUND | MovementElement.FLAG_SPRINTING
        );
        assertEquals(flagsState, environment.displayMovement.get(ENTITY));
        assertEquals(0, policy.metrics().get(Counter.AUTHORITATIVE_MOVEMENT));
    }

    @Test
    void blockPreviewReplacesAndRestoresConfirmedState()
    {
        assertEquals(Outcome.APPLIED, policy.onPreview(PUBLISHER, 3, 7, blockBytes(100L, 20)));
        assertEquals(20, environment.displayBlocks.get(100L));
        assertEquals(20, policy.blockStore().activeStateId(100L));
        assertEquals(1, policy.blockStore().size());

        assertEquals(Outcome.APPLIED, policy.onPreview(PUBLISHER, 3, 8, blockBytes(100L, 21)));
        assertEquals(21, environment.displayBlocks.get(100L));

        policy.onCoverage(PUBLISHER, 3, 7);
        assertEquals(21, environment.displayBlocks.get(100L));
        assertTrue(policy.blockStore().hasActivePreview(100L));

        policy.onCoverage(PUBLISHER, 3, 8);
        assertEquals(10, environment.displayBlocks.get(100L));
        assertEquals(
                List.of(new FakePreviewEnvironment.BlockCall(100L, 10)),
                environment.restoredBlocks
        );
        assertFalse(policy.blockStore().hasEntry(100L));
        assertEquals(1, policy.metrics().get(Counter.RESTORED_BLOCK));
    }

    @Test
    void blockAuthoritativeReplacementIsDirectAndNeverRestoresOldPreview()
    {
        assertEquals(Outcome.APPLIED, policy.onPreview(PUBLISHER, 3, 7, blockBytes(100L, 20)));
        assertTrue(policy.onAuthoritativeBlockUpdate(100L, 30));
        assertEquals(
                List.of(new FakePreviewEnvironment.BlockCall(100L, 30)),
                environment.authoritativeBlocks
        );
        assertEquals(30, environment.displayBlocks.get(100L));
        assertFalse(policy.blockStore().hasActivePreview(100L));
        assertEquals(1, policy.metrics().get(Counter.AUTHORITATIVE_BLOCK));

        policy.onCoverage(PUBLISHER, 3, 7);
        assertEquals(0, environment.restoredBlocks.size());
        assertEquals(30, environment.displayBlocks.get(100L));
        assertFalse(policy.blockStore().hasEntry(100L));

        // A barrier can defer a newer preview and then either drop or apply it on coverage.
        assertFalse(policy.onAuthoritativeBlockUpdate(200L, 31));
        environment.simulateVanillaBlock(200L, 31);
        assertEquals(Outcome.QUEUED, policy.onPreview(PUBLISHER, 3, 8, blockBytes(200L, 40)));
        policy.onCoverage(PUBLISHER, 3, 8);
        assertEquals(31, environment.displayBlocks.get(200L));
        assertEquals(1, policy.metrics().get(Counter.DROPPED_COVERED));

        assertFalse(policy.onAuthoritativeBlockUpdate(300L, 32));
        environment.simulateVanillaBlock(300L, 32);
        assertEquals(Outcome.QUEUED, policy.onPreview(PUBLISHER, 3, 9, blockBytes(300L, 41)));
        policy.onCoverage(PUBLISHER, 3, 8);
        assertEquals(41, environment.displayBlocks.get(300L));
        assertTrue(policy.blockStore().hasActivePreview(300L));
        policy.onCoverage(PUBLISHER, 3, 9);
        assertEquals(32, environment.displayBlocks.get(300L));
        assertEquals(
                List.of(new FakePreviewEnvironment.BlockCall(300L, 32)),
                environment.restoredBlocks
        );
    }

    @Test
    void blockPreviewRejectsUnloadedInvalidAndBlockEntityStates()
    {
        environment.unloadedBlocks.add(500L);
        assertEquals(
                Outcome.DROPPED_UNLOADED_CHUNK,
                policy.onPreview(PUBLISHER, 3, 1, blockBytes(500L, 20))
        );
        assertEquals(1, policy.metrics().get(Counter.DROPPED_UNLOADED_CHUNK));

        environment.invalidStateIds.add(21);
        assertEquals(
                Outcome.DROPPED_INVALID_STATE,
                policy.onPreview(PUBLISHER, 3, 2, blockBytes(100L, 21))
        );
        assertEquals(1, policy.metrics().get(Counter.DROPPED_INVALID_STATE));

        environment.blockEntityStates.add(22);
        assertEquals(
                Outcome.DROPPED_BLOCK_ENTITY,
                policy.onPreview(PUBLISHER, 3, 3, blockBytes(100L, 22))
        );
        assertEquals(1, policy.metrics().get(Counter.DROPPED_BLOCK_ENTITY));

        environment.setBlock(600L, 22);
        assertEquals(
                Outcome.DROPPED_BLOCK_ENTITY,
                policy.onPreview(PUBLISHER, 3, 4, blockBytes(600L, 20))
        );
        assertEquals(2, policy.metrics().get(Counter.DROPPED_BLOCK_ENTITY));

        assertEquals(0, environment.appliedBlocks.size());
        assertEquals(0, policy.blockStore().size());
        assertEquals(10, environment.displayBlocks.get(100L));
    }

    @Test
    void statusPreviewAppliesLivingAndHandsAndOmitsAbsentHands()
    {
        byte[] main = {3, 4};
        assertEquals(
                Outcome.APPLIED, policy.onPreview(
                        PUBLISHER, 4, 3,
                        statusBytes(StatusElement.LIVING_FLAG_USING, main, null)
                )
        );
        assertEquals(1, environment.displayLivingFlags.get(ENTITY));
        assertArrayEquals(main, environment.displayMainHand.get(ENTITY));
        assertArrayEquals(new byte[]{0}, environment.displayOffHand.get(ENTITY));
        assertEquals(
                List.of(new FakePreviewEnvironment.HandCall(Hand.MAIN_HAND, main)),
                environment.appliedHands
        );
        assertEquals(1, policy.metrics().get(Counter.APPLIED_STATUS));

        policy.onCoverage(PUBLISHER, 4, 3);
        assertEquals(0, environment.displayLivingFlags.get(ENTITY));
        assertArrayEquals(new byte[]{0}, environment.displayMainHand.get(ENTITY));
        assertArrayEquals(new byte[]{0}, environment.displayOffHand.get(ENTITY));
        assertEquals(
                List.of(new FakePreviewEnvironment.HandCall(
                        Hand.MAIN_HAND,
                        new byte[]{0}
                )), environment.restoredHands
        );
        assertEquals(2, policy.metrics().get(Counter.RESTORED_STATUS));
        assertFalse(policy.overlay().hasActiveStatus(ENTITY));

        // Empty hand stack is valid preview bytes (one-byte empty stack), omitted hand keeps prior.
        assertEquals(
                Outcome.APPLIED, policy.onPreview(
                        PUBLISHER, 4, 4,
                        statusBytes(0, new byte[]{0}, new byte[]{7, 8})
                )
        );
        assertEquals(0, environment.displayLivingFlags.get(ENTITY));
        assertArrayEquals(new byte[]{0}, environment.displayMainHand.get(ENTITY));
        assertArrayEquals(new byte[]{7, 8}, environment.displayOffHand.get(ENTITY));
    }

    @Test
    void statusAuthoritativeUpdatesArePerFieldAndBarrierUntilCoverage()
    {
        byte[] main = {3, 4};
        byte[] off = {5, 6};
        assertEquals(
                Outcome.APPLIED, policy.onPreview(
                        PUBLISHER, 4, 3,
                        statusBytes(1, main, off)
                )
        );

        assertTrue(policy.onAuthoritativeHand(ENTITY, Hand.MAIN_HAND, new byte[]{9, 9, 9}));
        assertArrayEquals(new byte[]{9, 9, 9}, environment.displayMainHand.get(ENTITY));
        assertArrayEquals(off, environment.displayOffHand.get(ENTITY));
        assertEquals(1, environment.displayLivingFlags.get(ENTITY));
        assertEquals(1, policy.metrics().get(Counter.AUTHORITATIVE_STATUS));

        // Main is authoritative now; living/off previews still exist until coverage.
        assertTrue(policy.overlay().hasActiveStatus(ENTITY));
        policy.onCoverage(PUBLISHER, 4, 3);
        assertEquals(0, environment.displayLivingFlags.get(ENTITY));
        assertArrayEquals(new byte[]{9, 9, 9}, environment.displayMainHand.get(ENTITY));
        assertArrayEquals(new byte[]{0}, environment.displayOffHand.get(ENTITY));
        assertEquals(
                List.of(new FakePreviewEnvironment.HandCall(
                        Hand.OFF_HAND,
                        new byte[]{0}
                )), environment.restoredHands
        );
        assertEquals(0, environment.interpolationCalls);

        // New main preview restores to the authoritative stack, not the original preview/confirmed.
        assertEquals(
                Outcome.APPLIED, policy.onPreview(
                        PUBLISHER, 4, 4,
                        statusBytes(0, new byte[]{4}, null)
                )
        );
        assertArrayEquals(new byte[]{4}, environment.displayMainHand.get(ENTITY));
        policy.onCoverage(PUBLISHER, 4, 4);
        assertArrayEquals(new byte[]{9, 9, 9}, environment.displayMainHand.get(ENTITY));

        // Living flags authoritative replacement also clears only its overlay and records new base.
        assertEquals(
                Outcome.APPLIED, policy.onPreview(
                        PUBLISHER, 4, 5,
                        statusBytes(2, null, null)
                )
        );
        assertEquals(2, environment.displayLivingFlags.get(ENTITY));
        assertTrue(policy.onAuthoritativeLivingFlags(ENTITY, 3));
        assertEquals(3, environment.displayLivingFlags.get(ENTITY));
        assertEquals(2, policy.metrics().get(Counter.AUTHORITATIVE_STATUS));
        policy.onCoverage(PUBLISHER, 4, 5);
        assertEquals(
                Outcome.APPLIED, policy.onPreview(
                        PUBLISHER, 4, 6,
                        statusBytes(1, null, null)
                )
        );
        policy.onCoverage(PUBLISHER, 4, 6);
        assertEquals(3, environment.displayLivingFlags.get(ENTITY));
    }

    @Test
    void statusInvalidStackAndApplyFailureRollBack()
    {
        environment.stackValidator = bytes -> bytes.length != 2 || bytes[0] != 0x7F;
        assertEquals(
                Outcome.DROPPED_INVALID_STACK, policy.onPreview(
                        PUBLISHER, 4, 1,
                        statusBytes(1, new byte[]{0x7F, 1}, null)
                )
        );
        assertEquals(1, policy.metrics().get(Counter.DROPPED_INVALID_STACK));
        assertEquals(0, environment.appliedLiving.size());

        environment.failOn = "applyMain";
        assertEquals(
                Outcome.DROPPED_FAILURE, policy.onPreview(
                        PUBLISHER, 4, 2,
                        statusBytes(1, new byte[]{3, 4}, new byte[]{5, 6})
                )
        );
        assertEquals(1, policy.metrics().get(Counter.FAILURES));
        assertEquals(0, environment.displayLivingFlags.get(ENTITY));
        assertArrayEquals(new byte[]{0}, environment.displayOffHand.get(ENTITY));
        assertFalse(policy.overlay().hasActiveStatus(ENTITY));

        environment.failOn = null;
        assertEquals(
                Outcome.APPLIED, policy.onPreview(
                        PUBLISHER, 4, 2,
                        statusBytes(1, new byte[]{3, 4}, new byte[]{5, 6})
                )
        );
        assertEquals(1, environment.displayLivingFlags.get(ENTITY));
    }

    @Test
    void explicitExpiryAndClockTtlRestoreConfirmedState()
    {
        assertEquals(
                Outcome.APPLIED, policy.onPreview(
                        PUBLISHER, 1, 5,
                        movementBytes(3.0, 64.0, 2.0, 0.0F, 0.0F, 0.0F, 1)
                )
        );
        assertEquals(Outcome.APPLIED, policy.onPreview(PUBLISHER, 3, 10, blockBytes(100L, 20)));

        policy.onExpire(PUBLISHER, 1, 4);
        assertTrue(policy.overlay().hasActiveMovement(ENTITY));
        policy.onExpire(PUBLISHER, 1, 5);
        assertEquals(CONFIRMED_MOVE, environment.displayMovement.get(ENTITY));
        assertEquals(1, policy.metrics().get(Counter.RESTORED_BY_EXPIRY));

        policy.onDiscard(PUBLISHER, 3);
        assertEquals(10, environment.displayBlocks.get(100L));
        assertFalse(policy.blockStore().hasEntry(100L));
        assertEquals(2, policy.metrics().get(Counter.RESTORED_BY_EXPIRY));

        // Pending previews expire too and are dropped without being applied.
        assertFalse(policy.onAuthoritativeBlockUpdate(200L, 31));
        environment.simulateVanillaBlock(200L, 31);
        assertEquals(Outcome.QUEUED, policy.onPreview(PUBLISHER, 3, 11, blockBytes(200L, 40)));
        policy.onExpire(PUBLISHER, 3, 11);
        assertEquals(31, environment.displayBlocks.get(200L));
        assertEquals(1, policy.metrics().get(Counter.DROPPED_EXPIRED));
        policy.onDiscard(PUBLISHER, 3);

        // Clock-driven expiry restores every active overlay directly.
        MutableClock ttlClock = new MutableClock();
        FakePreviewEnvironment ttlEnv = new FakePreviewEnvironment();
        ttlEnv.addRemotePlayer(PUBLISHER, ENTITY, CONFIRMED_MOVE, CONFIRMED_STATUS);
        ttlEnv.setBlock(100L, 10);
        PreviewPolicy ttlPolicy = new PreviewPolicy(ttlEnv, ttlClock, 1000L);
        assertEquals(
                Outcome.APPLIED, ttlPolicy.onPreview(
                        PUBLISHER, 1, 1,
                        movementBytes(3.0, 64.0, 2.0, 0.0F, 0.0F, 0.0F, 1)
                )
        );
        assertEquals(
                Outcome.APPLIED, ttlPolicy.onPreview(
                        PUBLISHER, 4, 1,
                        statusBytes(1, new byte[]{4}, new byte[]{5})
                )
        );
        assertEquals(
                Outcome.APPLIED, ttlPolicy.onPreview(
                        PUBLISHER, 3, 1,
                        blockBytes(100L, 20)
                )
        );
        ttlClock.now = 999L;
        ttlPolicy.tick();
        assertEquals(3.0, ttlEnv.displayMovement.get(ENTITY).x());
        assertEquals(1, ttlEnv.displayLivingFlags.get(ENTITY));
        assertEquals(20, ttlEnv.displayBlocks.get(100L));
        ttlClock.now = 1000L;
        ttlPolicy.tick();
        assertEquals(CONFIRMED_MOVE, ttlEnv.displayMovement.get(ENTITY));
        assertEquals(0, ttlEnv.displayLivingFlags.get(ENTITY));
        assertEquals(10, ttlEnv.displayBlocks.get(100L));
        assertEquals(5, ttlPolicy.metrics().get(Counter.RESTORED_BY_EXPIRY));
    }

    @Test
    void routeLossRevokeAndPeerLossRestoreOnlyThatPublisher()
    {
        environment.setBlock(200L, 11);
        assertEquals(
                Outcome.APPLIED, policy.onPreview(
                        PUBLISHER, 1, 5,
                        movementBytes(3.0, 64.0, 2.0, 0.0F, 0.0F, 0.0F, 1)
                )
        );
        assertEquals(
                Outcome.APPLIED, policy.onPreview(
                        PUBLISHER, 4, 5,
                        statusBytes(1, new byte[]{3}, new byte[]{5})
                )
        );
        assertEquals(Outcome.APPLIED, policy.onPreview(PUBLISHER, 3, 5, blockBytes(100L, 20)));
        assertEquals(
                Outcome.APPLIED, policy.onPreview(
                        OTHER_PUBLISHER, 1, 5,
                        movementBytes(60.0, 71.0, -5.0, 90.0F, -10.0F, 95.0F, 0)
                )
        );
        assertEquals(
                Outcome.APPLIED, policy.onPreview(
                        OTHER_PUBLISHER, 3, 5,
                        blockBytes(200L, 30)
                )
        );

        policy.onRouteLoss(PUBLISHER);
        assertEquals(CONFIRMED_MOVE, environment.displayMovement.get(ENTITY));
        assertEquals(0, environment.displayLivingFlags.get(ENTITY));
        assertArrayEquals(new byte[]{0}, environment.displayMainHand.get(ENTITY));
        assertArrayEquals(new byte[]{0}, environment.displayOffHand.get(ENTITY));
        assertEquals(10, environment.displayBlocks.get(100L));
        assertFalse(policy.overlay().hasActiveMovement(ENTITY));
        assertFalse(policy.overlay().hasActiveStatus(ENTITY));
        assertFalse(policy.blockStore().hasEntry(100L));
        assertEquals(5, policy.metrics().get(Counter.RESTORED_BY_REVOKE));

        // Other publisher's overlays are untouched.
        assertEquals(60.0, environment.displayMovement.get(OTHER_ENTITY).x());
        assertEquals(30, environment.displayBlocks.get(200L));
        assertTrue(policy.overlay().hasActiveMovement(OTHER_ENTITY));

        policy.onRevoke(OTHER_PUBLISHER);
        assertEquals(OTHER_CONFIRMED_MOVE, environment.displayMovement.get(OTHER_ENTITY));
        assertEquals(11, environment.displayBlocks.get(200L));
        assertEquals(7, policy.metrics().get(Counter.RESTORED_BY_REVOKE));

        // Peer link loss and grant transfer are route-loss aliases.
        assertEquals(
                Outcome.APPLIED, policy.onPreview(
                        OTHER_PUBLISHER, 1, 6,
                        movementBytes(61.0, 71.0, -5.0, 90.0F, -10.0F, 95.0F, 0)
                )
        );
        policy.onPeerLinkLoss(OTHER_PUBLISHER);
        assertEquals(OTHER_CONFIRMED_MOVE, environment.displayMovement.get(OTHER_ENTITY));
        assertEquals(
                Outcome.APPLIED, policy.onPreview(
                        OTHER_PUBLISHER, 1, 7,
                        movementBytes(62.0, 71.0, -5.0, 90.0F, -10.0F, 95.0F, 0)
                )
        );
        policy.onGrantTransfer(OTHER_PUBLISHER);
        assertEquals(OTHER_CONFIRMED_MOVE, environment.displayMovement.get(OTHER_ENTITY));
    }

    @Test
    void lifecycleResetsRestoreAllAndSessionResetClearsSequences()
    {
        assertEquals(
                Outcome.APPLIED, policy.onPreview(
                        PUBLISHER, 1, 5,
                        movementBytes(3.0, 64.0, 2.0, 0.0F, 0.0F, 0.0F, 1)
                )
        );
        assertEquals(
                Outcome.APPLIED, policy.onPreview(
                        PUBLISHER, 4, 5,
                        statusBytes(1, new byte[]{4}, new byte[]{5})
                )
        );
        assertEquals(Outcome.APPLIED, policy.onPreview(PUBLISHER, 3, 5, blockBytes(100L, 20)));

        policy.onModeChange();
        assertEquals(CONFIRMED_MOVE, environment.displayMovement.get(ENTITY));
        assertEquals(0, environment.displayLivingFlags.get(ENTITY));
        assertEquals(10, environment.displayBlocks.get(100L));
        assertEquals(0, policy.overlay().playerCount());
        assertEquals(0, policy.blockStore().size());
        assertEquals(3, policy.overlay().streamCount());
        assertEquals(5, policy.metrics().get(Counter.RESTORED_BY_RESET));

        // Sequence tracking survives a mode change; a repeated sequence is still suppressed.
        assertEquals(
                Outcome.DROPPED_DUPLICATE, policy.onPreview(
                        PUBLISHER, 1, 5,
                        movementBytes(4.0, 64.0, 2.0, 0.0F, 0.0F, 0.0F, 1)
                )
        );
        assertEquals(
                Outcome.APPLIED, policy.onPreview(
                        PUBLISHER, 1, 6,
                        movementBytes(4.0, 64.0, 2.0, 0.0F, 0.0F, 0.0F, 1)
                )
        );
        policy.onServerPause();
        assertEquals(CONFIRMED_MOVE, environment.displayMovement.get(ENTITY));
        assertEquals(6, policy.metrics().get(Counter.RESTORED_BY_RESET));

        // Respawn/session reset clears sequences, so sequence 1 is accepted again.
        assertEquals(
                Outcome.APPLIED, policy.onPreview(
                        PUBLISHER, 1, 7,
                        movementBytes(5.0, 64.0, 2.0, 0.0F, 0.0F, 0.0F, 1)
                )
        );
        policy.onRespawn();
        assertEquals(CONFIRMED_MOVE, environment.displayMovement.get(ENTITY));
        assertEquals(0, policy.overlay().playerCount());
        assertEquals(0, policy.overlay().streamCount());
        assertEquals(0, policy.blockStore().size());
        assertEquals(
                Outcome.APPLIED, policy.onPreview(
                        PUBLISHER, 1, 1,
                        movementBytes(6.0, 64.0, 2.0, 0.0F, 0.0F, 0.0F, 1)
                )
        );
        policy.onDimensionChange();
        assertEquals(CONFIRMED_MOVE, environment.displayMovement.get(ENTITY));
        assertEquals(0, policy.overlay().streamCount());
        assertEquals(
                Outcome.APPLIED, policy.onPreview(
                        PUBLISHER, 1, 1,
                        movementBytes(7.0, 64.0, 2.0, 0.0F, 0.0F, 0.0F, 1)
                )
        );
        policy.onLevelUnload();
        assertEquals(CONFIRMED_MOVE, environment.displayMovement.get(ENTITY));
        assertEquals(0, policy.overlay().streamCount());
        assertEquals(
                Outcome.APPLIED, policy.onPreview(
                        PUBLISHER, 1, 1,
                        movementBytes(8.0, 64.0, 2.0, 0.0F, 0.0F, 0.0F, 1)
                )
        );
        policy.onDisconnect();
        assertEquals(CONFIRMED_MOVE, environment.displayMovement.get(ENTITY));
        assertEquals(0, policy.overlay().streamCount());
        assertEquals(
                Outcome.APPLIED, policy.onPreview(
                        PUBLISHER, 1, 1,
                        movementBytes(9.0, 64.0, 2.0, 0.0F, 0.0F, 0.0F, 1)
                )
        );
        policy.onSessionReset();
        assertEquals(CONFIRMED_MOVE, environment.displayMovement.get(ENTITY));
        assertEquals(0, policy.overlay().playerCount());
        assertEquals(0, policy.overlay().streamCount());
    }

    @Test
    void entityRemovalAndChunkUnloadRestoreAndDropEntries()
    {
        assertEquals(
                Outcome.APPLIED, policy.onPreview(
                        PUBLISHER, 1, 5,
                        movementBytes(3.0, 64.0, 2.0, 0.0F, 0.0F, 0.0F, 1)
                )
        );
        assertEquals(
                Outcome.APPLIED, policy.onPreview(
                        PUBLISHER, 4, 5,
                        statusBytes(1, new byte[]{4}, new byte[]{5})
                )
        );
        assertEquals(Outcome.APPLIED, policy.onPreview(PUBLISHER, 3, 5, blockBytes(100L, 20)));

        policy.onEntityRemoved(ENTITY);
        assertEquals(CONFIRMED_MOVE, environment.displayMovement.get(ENTITY));
        assertEquals(0, environment.displayLivingFlags.get(ENTITY));
        assertEquals(20, environment.displayBlocks.get(100L));
        assertFalse(policy.overlay().hasPlayer(ENTITY));

        policy.onBlocksUnloaded(List.of(100L));
        assertEquals(10, environment.displayBlocks.get(100L));
        assertFalse(policy.blockStore().hasEntry(100L));
        assertEquals(1, policy.metrics().get(Counter.RESTORED_BLOCK));
    }

    @Test
    void wrongLevelLocalPlayerMissingTargetAndMalformedElementsAreRejected()
    {
        environment.wrongLevelPublishers.add(PUBLISHER);
        assertEquals(
                Outcome.DROPPED_WRONG_LEVEL, policy.onPreview(
                        PUBLISHER, 1, 1,
                        movementBytes(3.0, 64.0, 2.0, 0.0F, 0.0F, 0.0F, 1)
                )
        );
        assertEquals(
                Outcome.DROPPED_WRONG_LEVEL, policy.onPreview(
                        PUBLISHER, 3, 1,
                        blockBytes(100L, 20)
                )
        );
        environment.wrongLevelPublishers.remove(PUBLISHER);

        environment.publisherEntities.put(9, environment.localPlayerEntityId);
        assertEquals(
                Outcome.DROPPED_LOCAL_PLAYER, policy.onPreview(
                        9, 1, 1,
                        movementBytes(3.0, 64.0, 2.0, 0.0F, 0.0F, 0.0F, 1)
                )
        );
        assertEquals(
                Outcome.DROPPED_LOCAL_PLAYER, policy.onPreview(
                        9, 4, 1,
                        statusBytes(1, new byte[]{1}, null)
                )
        );

        assertEquals(
                Outcome.DROPPED_NO_TARGET, policy.onPreview(
                        55, 1, 1,
                        movementBytes(3.0, 64.0, 2.0, 0.0F, 0.0F, 0.0F, 1)
                )
        );

        byte[] nonFinite = movementBytes(0.0, 0.0, 0.0, 0.0F, 0.0F, 0.0F, 0);
        ByteBuffer buf = ByteBuffer.wrap(nonFinite).order(ByteOrder.BIG_ENDIAN);
        buf.putDouble(0, Double.NaN);
        assertEquals(Outcome.DROPPED_INVALID, policy.onPreview(PUBLISHER, 1, 2, nonFinite));
        assertEquals(
                Outcome.DROPPED_INVALID, policy.onPreview(
                        PUBLISHER, 2, 2,
                        movementBytes(0.0, 0.0, 0.0, 0.0F, 0.0F, 0.0F, 0)
                )
        );
        assertEquals(Outcome.DROPPED_INVALID, policy.onPreview(PUBLISHER, 1, 2, new byte[8]));
        assertEquals(Outcome.DROPPED_INVALID, policy.onPreview(PUBLISHER, 1, 2, null));

        assertEquals(0, environment.appliedMovement.size());
        assertEquals(0, environment.appliedBlocks.size());
        assertEquals(0, environment.appliedLiving.size());
        assertEquals(2, policy.metrics().get(Counter.DROPPED_WRONG_LEVEL));
        assertEquals(2, policy.metrics().get(Counter.DROPPED_LOCAL_PLAYER));
        assertEquals(1, policy.metrics().get(Counter.DROPPED_NO_TARGET));
    }

    @Test
    void blockOverlayBoundsDropNewestAndNeverEvictConfirmedState()
    {
        for (int i = 0; i < BlockPreviewStore.MAX_BLOCK_ENTRIES; i++)
        {
            environment.setBlock(i, 5);
            assertEquals(
                    Outcome.APPLIED, policy.onPreview(
                            PUBLISHER, 3, i + 1,
                            blockBytes(i, 100 + i)
                    )
            );
        }
        assertEquals(BlockPreviewStore.MAX_BLOCK_ENTRIES, policy.blockStore().size());

        environment.setBlock(9999L, 7);
        assertEquals(
                Outcome.DROPPED_BOUNDS, policy.onPreview(
                        PUBLISHER, 3, 1000,
                        blockBytes(9999L, 200)
                )
        );
        assertEquals(BlockPreviewStore.MAX_BLOCK_ENTRIES, policy.blockStore().size());
        assertEquals(1, policy.metrics().get(Counter.DROPPED_BLOCK_BOUNDS));
        assertEquals(7, environment.displayBlocks.get(9999L));

        policy.onCoverage(PUBLISHER, 3, 1000);
        assertEquals(
                BlockPreviewStore.MAX_BLOCK_ENTRIES,
                environment.restoredBlocks.size()
        );
        assertEquals(0, policy.blockStore().size());
        for (int i = 0; i < BlockPreviewStore.MAX_BLOCK_ENTRIES; i++)
        {
            assertEquals(5, environment.displayBlocks.get((long) i));
        }
        assertEquals(7, environment.confirmedBlocks.get(9999L));
    }

    @Test
    void playerOverlayBoundsDropNewestPreview()
    {
        int firstEntity = 100;
        for (int i = 0; i < RemotePreviewOverlay.MAX_PLAYER_ENTRIES; i++)
        {
            int entityId = firstEntity + i;
            environment.publisherEntities.put(PUBLISHER, entityId);
            environment.addRemotePlayer(PUBLISHER, entityId, CONFIRMED_MOVE, CONFIRMED_STATUS);
            assertEquals(
                    Outcome.APPLIED, policy.onPreview(
                            PUBLISHER, 1, i + 1,
                            movementBytes(1.0 + i, 64.0, 2.0, 0.0F, 0.0F, 0.0F, 1)
                    )
            );
        }
        assertEquals(
                RemotePreviewOverlay.MAX_PLAYER_ENTRIES,
                policy.overlay().playerCount()
        );

        int rejectedEntity = firstEntity + RemotePreviewOverlay.MAX_PLAYER_ENTRIES;
        environment.publisherEntities.put(PUBLISHER, rejectedEntity);
        environment.addRemotePlayer(
                PUBLISHER, rejectedEntity, CONFIRMED_MOVE,
                CONFIRMED_STATUS
        );
        assertEquals(
                Outcome.DROPPED_BOUNDS, policy.onPreview(
                        PUBLISHER, 1,
                        RemotePreviewOverlay.MAX_PLAYER_ENTRIES + 1,
                        movementBytes(99.0, 64.0, 2.0, 0.0F, 0.0F, 0.0F, 1)
                )
        );
        assertEquals(1, policy.metrics().get(Counter.DROPPED_PLAYER_BOUNDS));
        assertEquals(CONFIRMED_MOVE, environment.confirmedMovement.get(rejectedEntity));
        assertEquals(
                RemotePreviewOverlay.MAX_PLAYER_ENTRIES,
                policy.overlay().playerCount()
        );

        policy.onCoverage(PUBLISHER, 1, RemotePreviewOverlay.MAX_PLAYER_ENTRIES + 1);
        assertEquals(
                RemotePreviewOverlay.MAX_PLAYER_ENTRIES,
                environment.restoredMovement.size()
        );
        for (int i = 0; i < RemotePreviewOverlay.MAX_PLAYER_ENTRIES; i++)
        {
            assertEquals(
                    CONFIRMED_MOVE,
                    environment.displayMovement.get(firstEntity + i)
            );
        }
    }

    @Test
    void streamTrackerBoundsDropNewestWithoutEvictingExistingStreams()
    {
        for (int publisher = 1; publisher <= RemotePreviewOverlay.MAX_STREAM_ENTRIES;
             publisher++)
        {
            int entityId = 500 + publisher;
            environment.publisherEntities.put(publisher, entityId);
            environment.addRemotePlayer(
                    publisher, entityId, CONFIRMED_MOVE,
                    CONFIRMED_STATUS
            );
            assertEquals(
                    Outcome.APPLIED, policy.onPreview(
                            publisher, 1, 1,
                            movementBytes(publisher, 64.0, 2.0, 0.0F, 0.0F, 0.0F, 1)
                    )
            );
        }
        assertEquals(
                RemotePreviewOverlay.MAX_STREAM_ENTRIES,
                policy.overlay().streamCount()
        );

        int extraPublisher = RemotePreviewOverlay.MAX_STREAM_ENTRIES + 1;
        int extraEntity = 900;
        environment.publisherEntities.put(extraPublisher, extraEntity);
        environment.addRemotePlayer(
                extraPublisher, extraEntity, CONFIRMED_MOVE,
                CONFIRMED_STATUS
        );
        assertEquals(
                Outcome.DROPPED_BOUNDS, policy.onPreview(
                        extraPublisher, 1, 1,
                        movementBytes(123.0, 64.0, 2.0, 0.0F, 0.0F, 0.0F, 1)
                )
        );
        assertEquals(1, policy.metrics().get(Counter.DROPPED_STREAM_BOUNDS));
        assertEquals(
                RemotePreviewOverlay.MAX_STREAM_ENTRIES,
                policy.overlay().streamCount()
        );
        assertEquals(CONFIRMED_MOVE, environment.displayMovement.get(extraEntity));
    }

    @Test
    void failuresAreIsolatedPerElementAndLeaveOverlayUnchanged()
    {
        environment.failOn = "applyMovement";
        assertEquals(
                Outcome.DROPPED_FAILURE, policy.onPreview(
                        PUBLISHER, 1, 1,
                        movementBytes(3.0, 64.0, 2.0, 0.0F, 0.0F, 0.0F, 1)
                )
        );
        assertEquals(1, policy.metrics().get(Counter.FAILURES));
        assertEquals(CONFIRMED_MOVE, environment.displayMovement.get(ENTITY));
        assertFalse(policy.overlay().hasActiveMovement(ENTITY));
        environment.failOn = null;
        assertEquals(
                Outcome.APPLIED, policy.onPreview(
                        PUBLISHER, 1, 1,
                        movementBytes(3.0, 64.0, 2.0, 0.0F, 0.0F, 0.0F, 1)
                )
        );

        environment.failOn = "applyBlock";
        assertEquals(
                Outcome.DROPPED_FAILURE, policy.onPreview(
                        PUBLISHER, 3, 1,
                        blockBytes(100L, 20)
                )
        );
        assertEquals(10, environment.displayBlocks.get(100L));
        assertFalse(policy.blockStore().hasEntry(100L));
        assertTrue(policy.metrics().get(Counter.FAILURES) >= 2);
        environment.failOn = null;
        assertEquals(
                Outcome.APPLIED, policy.onPreview(
                        PUBLISHER, 3, 1,
                        blockBytes(100L, 20)
                )
        );

        // A failing restore drops the overlay and increments the counter without throwing.
        int failuresBefore = (int) policy.metrics().get(Counter.FAILURES);
        environment.failOn = "restoreMovement";
        policy.onCoverage(PUBLISHER, 1, 1);
        assertFalse(policy.overlay().hasActiveMovement(ENTITY));
        assertTrue(policy.metrics().get(Counter.FAILURES) > failuresBefore);
        environment.failOn = null;

        // A failing authoritative direct apply drops the overlay, records confirmed state and
        // does not restore the old preview later.
        assertEquals(
                Outcome.APPLIED, policy.onPreview(
                        PUBLISHER, 1, 2,
                        movementBytes(4.0, 64.0, 2.0, 0.0F, 0.0F, 0.0F, 1)
                )
        );
        environment.failOn = "authoritativeMovement";
        assertFalse(policy.onAuthoritativeMovement(
                ENTITY,
                fullMove(12.0, 65.0, 3.0, -20.0F, 15.0F, 25.0F, true, 1)
        ));
        assertFalse(policy.overlay().hasActiveMovement(ENTITY));
        environment.failOn = null;
        policy.onCoverage(PUBLISHER, 1, 2);
        assertEquals(0, environment.restoredMovement.size());
    }

    private static final class MutableClock implements PreviewClock
    {
        long now;

        @Override
        public long nowMillis()
        {
            return now;
        }
    }
}
