package com.mmujtabamain.lmpmc.capture;

import java.util.Objects;

/**
 * Immutable owned copy of one held-equipment entry from a set-equipment packet. The encoded stack bytes are bounded; an
 * oversized stack retains a prefix up to the bound and sets {@code stackTruncated}.
 */
public record EquipmentUpdate(int slotId, String slotName, int itemId, int count,
                              OwnedBytes encodedStack, boolean stackTruncated)
{
    public static final int MAX_STACK_BYTES = 60;

    public EquipmentUpdate
    {
        Objects.requireNonNull(slotName, "slotName");
        Objects.requireNonNull(encodedStack, "encodedStack");
        if (slotId < 0) throw new IllegalArgumentException("slotId must be non-negative");
        if (itemId < 0) throw new IllegalArgumentException("itemId must be non-negative");
        if (count < 0) throw new IllegalArgumentException("count must be non-negative");
        if (encodedStack.length() > MAX_STACK_BYTES)
            throw new IllegalArgumentException("encoded stack exceeds " + MAX_STACK_BYTES + " bytes");
    }
}
