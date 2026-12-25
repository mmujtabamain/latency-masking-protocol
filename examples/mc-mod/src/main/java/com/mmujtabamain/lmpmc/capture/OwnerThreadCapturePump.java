package com.mmujtabamain.lmpmc.capture;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Owner-thread policy pump. Duplicate suppression and pre-handling are separate gates here so the capture tap stays
 * read-only and policy-free. The sink is the place where later code may call the native core, always on the owner
 * thread.
 */
public final class OwnerThreadCapturePump
{
    private final OwnerThreadIntake intake;
    private final DuplicateGate duplicateGate;
    private final PreHandleGate preHandleGate;
    private final Consumer<PacketSnapshot> ownerSink;
    private final AtomicLong duplicates = new AtomicLong();
    private final AtomicLong errors = new AtomicLong();

    public OwnerThreadCapturePump(OwnerThreadIntake intake, DuplicateGate duplicateGate,
                                  PreHandleGate preHandleGate, Consumer<PacketSnapshot> ownerSink)
    {
        this.intake = Objects.requireNonNull(intake, "intake");
        this.duplicateGate = Objects.requireNonNull(duplicateGate, "duplicateGate");
        this.preHandleGate = Objects.requireNonNull(preHandleGate, "preHandleGate");
        this.ownerSink = Objects.requireNonNull(ownerSink, "ownerSink");
    }

    public int drain(int max)
    {
        intake.requireOwnerThread();
        return intake.drain(max, snapshot -> process(snapshot));
    }

    private void process(PacketSnapshot snapshot)
    {
        try
        {
            if (duplicateGate.isDuplicate(snapshot))
            {
                duplicates.incrementAndGet();
                return;
            }
            preHandleGate.preHandle(snapshot);
            ownerSink.accept(snapshot);
        }
        catch (Throwable ignored)
        {
            // One policy/sink failure must not abort the rest of this tick's snapshots.
            errors.incrementAndGet();
        }
    }

    public long duplicateCount()
    {
        return duplicates.get();
    }

    public long errorCount()
    {
        return errors.get();
    }
}
