package com.mmujtabamain.lmpmc.capture;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/** Immutable bounded list of held-equipment updates with no retained Minecraft collection. */
public final class EquipmentUpdateBatch
{
    public static final EquipmentUpdateBatch EMPTY = new EquipmentUpdateBatch(new EquipmentUpdate[0]);

    private final EquipmentUpdate[] updates;

    public EquipmentUpdateBatch(EquipmentUpdate[] source)
    {
        Objects.requireNonNull(source, "source");
        this.updates = source.clone();
        for (EquipmentUpdate update : updates) Objects.requireNonNull(update, "update");
    }

    public int size()
    {
        return updates.length;
    }

    public boolean isEmpty()
    {
        return updates.length == 0;
    }

    public EquipmentUpdate get(int index)
    {
        return updates[index];
    }

    public List<EquipmentUpdate> updates()
    {
        return List.of(updates);
    }

    @Override
    public boolean equals(Object other)
    {
        return this == other
               || (other instanceof EquipmentUpdateBatch batch && Arrays.equals(updates, batch.updates));
    }

    @Override
    public int hashCode()
    {
        return Arrays.hashCode(updates);
    }

    @Override
    public String toString()
    {
        return "EquipmentUpdateBatch[count=" + updates.length + "]";
    }
}
