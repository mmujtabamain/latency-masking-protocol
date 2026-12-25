package com.mmujtabamain.lmpmc.preview;

import com.mmujtabamain.lmpmc.capture.OwnedBytes;
import com.mmujtabamain.lmpmc.preview.PreviewMetrics.Counter;
import com.mmujtabamain.lmpmc.preview.RemotePreviewOverlay.Slot;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** Single owner-thread queue. A packet can affect several independently updated fields. */
final class PacketReconciler
{
    static final int CAPACITY = 4096;
    private final LinkedHashMap<PacketId, Prediction> pending = new LinkedHashMap<>();
    private final PreviewMetrics metrics;
    private final BiConsumer<String, Throwable> failure;

    PacketReconciler(PreviewMetrics metrics, BiConsumer<String, Throwable> failure)
    {
        this.metrics = metrics;
        this.failure = failure;
    }

    record Prediction(PacketId id, OwnedBytes bytes, long time, Object target, List<Change<?>> changes)
    {
        Prediction(PacketId id, byte[] bytes, long time, Object target)
        {
            this(id, new OwnedBytes(bytes), time, target, new ArrayList<>(3));
        }

        <T> void add(Slot<T> slot, T value, Consumer<T> apply, Consumer<T> restore, Counter counter)
        {
            changes.add(new Change<>(id, slot, value, apply, restore, counter));
        }
    }

    record Change<T>(PacketId id, Slot<T> slot, T value, Consumer<T> apply, Consumer<T> restore, Counter counter)
    {
        void start()
        {
            apply.accept(value);
        }

        void undo()
        {
            if (slot.active == null) restore.accept(slot.confirmed);
            else apply.accept(slot.active.value);
        }

        void commit()
        {
            slot.active = this;
        }
    }

    boolean hasPending(Slot<?> slot, Predicate<Object> matches)
    {
        for (var packet : pending.values())
            for (var change : packet.changes)
                if (change.slot == slot && matches.test(change.value)) return true;
        return false;
    }

    boolean full() { return pending.size() >= CAPACITY; }
    int size() { return pending.size(); }

    // Publish ownership only after all writes succeed, so a failed multi-field apply
    // can put back the prior display without disturbing earlier pending packets.
    boolean apply(Prediction prediction)
    {
        int applied = 0;
        try
        {
            for (var change : prediction.changes)
            {
                change.start();
                applied++;
            }
        }
        catch (RuntimeException ex)
        {
            failure.accept("apply preview", ex);
            while (applied > 0)
            {
                try { prediction.changes.get(--applied).undo(); }
                catch (RuntimeException rollback) { failure.accept("undo preview", rollback); }
            }
            return false;
        }
        for (var change : prediction.changes) change.commit();
        pending.put(prediction.id, prediction);
        return true;
    }

    void verdict(PacketId id, OwnedBytes accepted)
    {
        Prediction prediction = pending.remove(id);
        if (prediction == null) return;
        boolean valid = accepted != null && !accepted.isEmpty() && prediction.bytes.digest().equals(accepted);
        metrics.increment(valid ? Counter.AUTHORITATIVE_CONFIRMED : Counter.REJECTED);
        finish(prediction, valid ? null : Counter.RESTORED_BY_REJECTION);
    }

    void discard(Predicate<Prediction> filter, Counter reason)
    {
        var iterator = pending.values().iterator();
        while (iterator.hasNext())
        {
            Prediction prediction = iterator.next();
            if (!filter.test(prediction)) continue;
            iterator.remove();
            finish(prediction, reason);
        }
    }

    private void finish(Prediction prediction, Counter reason)
    {
        for (var change : prediction.changes) settle(change, reason);
    }

    private <T> void settle(Change<T> change, Counter reason)
    {
        Slot<T> slot = change.slot;
        // An older reply cannot take ownership back from a newer packet or teleport.
        if (slot.active != change) return;
        slot.active = null;
        if (reason == null) return;
        try
        {
            // Read the live authority cache at rollback time, never the packet's value.
            change.restore.accept(slot.confirmed);
            metrics.increment(Counter.RESTORED);
            metrics.increment(change.counter);
            metrics.increment(reason);
        }
        catch (RuntimeException ex)
        {
            failure.accept("restore preview", ex);
        }
    }
}
