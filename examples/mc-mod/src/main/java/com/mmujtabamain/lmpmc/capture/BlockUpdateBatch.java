package com.mmujtabamain.lmpmc.capture;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/** Immutable list of block updates with no retained packet or mutable collection. */
public final class BlockUpdateBatch
{
    public static final BlockUpdateBatch EMPTY = new BlockUpdateBatch(new BlockUpdate[0]);

    private final BlockUpdate[] updates;

    public BlockUpdateBatch(BlockUpdate[] source)
    {
        Objects.requireNonNull(source, "source");
        this.updates = source.clone();
        for (BlockUpdate update : this.updates)
            Objects.requireNonNull(update, "update");
    }

    public int size()
    {
        return updates.length;
    }

    public boolean isEmpty()
    {
        return updates.length == 0;
    }

    public BlockUpdate get(int index)
    {
        return updates[index];
    }

    public List<BlockUpdate> updates()
    {
        return List.of(updates);
    }

    @Override
    public boolean equals(Object other)
    {
        return this == other
               || (other instanceof BlockUpdateBatch batch && Arrays.equals(updates, batch.updates));
    }

    @Override
    public int hashCode()
    {
        return Arrays.hashCode(updates);
    }

    @Override
    public String toString()
    {
        return "BlockUpdateBatch[count=" + updates.length + "]";
    }
}
