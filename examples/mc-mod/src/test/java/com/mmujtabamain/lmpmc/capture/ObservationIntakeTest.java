package com.mmujtabamain.lmpmc.capture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class ObservationIntakeTest
{
    private static CaptureObservation.PredictedBlock observation(int sequence)
    {
        return new CaptureObservation.PredictedBlock(sequence, 1, sequence);
    }

    @Test
    void boundedOfferCountsDropsAndDrainsInOrderOnOwnerThread() throws Exception
    {
        ObservationIntake intake = new ObservationIntake(2);
        assertTrue(intake.offer(observation(1)));
        assertTrue(intake.offer(observation(2)));
        assertFalse(intake.offer(observation(3)));
        assertEquals(2, intake.pendingCount());
        assertEquals(2, intake.offeredCount());
        assertEquals(1, intake.droppedCount());

        Throwable offThread = CaptureTestSupport.runOffThread(() -> intake.drain(1, value -> { }));
        assertInstanceOf(IllegalStateException.class, offThread);
        assertEquals(2, intake.pendingCount());

        List<Integer> seen = new ArrayList<>();
        Thread[] thread = new Thread[1];
        assertEquals(2, intake.drain(8, value -> {
            thread[0] = Thread.currentThread();
            seen.add(((CaptureObservation.PredictedBlock) value).sequence());
        }));
        assertSame(Thread.currentThread(), thread[0]);
        assertEquals(List.of(1, 2), seen);
        assertEquals(2, intake.processedCount());
        assertEquals(0, intake.errorCount());
    }

    @Test
    void sinkExceptionsAreIsolatedAndClearCountsDrops()
    {
        ObservationIntake intake = new ObservationIntake(8);
        for (int i = 1; i <= 4; i++) assertTrue(intake.offer(observation(i)));
        List<Integer> seen = new ArrayList<>();
        assertEquals(4, intake.drainAll(value -> {
            seen.add(((CaptureObservation.PredictedBlock) value).sequence());
            if (((CaptureObservation.PredictedBlock) value).sequence() == 2)
                throw new IllegalStateException("boom");
        }));
        assertEquals(List.of(1, 2, 3, 4), seen);
        assertEquals(1, intake.errorCount());
        assertEquals(4, intake.processedCount());

        assertTrue(intake.offer(observation(5)));
        assertTrue(intake.offer(observation(6)));
        assertEquals(2, intake.clear());
        assertEquals(0, intake.pendingCount());
        assertEquals(2, intake.droppedCount());
    }
}
