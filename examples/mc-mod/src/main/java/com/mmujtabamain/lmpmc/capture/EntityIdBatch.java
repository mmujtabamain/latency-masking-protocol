package com.mmujtabamain.lmpmc.capture;

import java.util.Arrays;

/** Immutable owned copy of an entity-id list from a remove-entities packet. */
public final class EntityIdBatch
{
    public static final EntityIdBatch EMPTY = new EntityIdBatch(new int[0]);

    private final int[] ids;

    public EntityIdBatch(int[] source)
    {
        ids = source == null ? new int[0] : source.clone();
    }

    public int size()
    {
        return ids.length;
    }

    public boolean isEmpty()
    {
        return ids.length == 0;
    }

    public int get(int index)
    {
        return ids[index];
    }

    public int[] toIntArray()
    {
        return ids.clone();
    }

    @Override
    public boolean equals(Object other)
    {
        return this == other || (other instanceof EntityIdBatch batch && Arrays.equals(ids, batch.ids));
    }

    @Override
    public int hashCode()
    {
        return Arrays.hashCode(ids);
    }

    @Override
    public String toString()
    {
        return "EntityIdBatch[count=" + ids.length + "]";
    }
}
