package com.mmujtabamain.lmpmc.capture.mc;

import java.lang.reflect.Field;

/**
 * Read-only reflective access to private primitive packet fields that have no public getter
 * (for example the entity id on a move-entity or rotate-head packet). Only int fields are read
 * and nothing is mutated or retained.
 */
final class PacketFieldAccessor
{
    private PacketFieldAccessor() { }

    static int readInt(Object packet, Class<?> owner, String fieldName, int fallback)
    {
        try
        {
            Field field = owner.getDeclaredField(fieldName);
            field.setAccessible(true);
            return field.getInt(packet);
        }
        catch (Throwable ignored)
        {
            return fallback;
        }
    }
}
