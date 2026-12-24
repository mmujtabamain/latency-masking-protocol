package com.mmujtabamain.lmpmc.capture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.RecordComponent;
import org.junit.jupiter.api.Test;

class PacketSnapshotTest
{
    @Test
    void everySnapshotComponentIsOwnedPrimitiveOrImmutableValue()
    {
        Class<?>[] permitted = PacketSnapshot.class.getPermittedSubclasses();
        assertNotNull(permitted);
        assertTrue(permitted.length >= 12);

        for (Class<?> type : permitted)
        {
            assertTrue(type.isRecord(), type + " must be an immutable record");
            for (RecordComponent component : type.getRecordComponents())
            {
                Class<?> componentType = component.getType();
                boolean owned = componentType.isPrimitive()
                    || componentType == String.class
                    || componentType == WireFlow.class;
                assertTrue(owned, type.getSimpleName() + "." + component.getName()
                    + " retains non-owned type " + componentType.getName());
                assertFalse(componentType.isArray());
            }
        }
    }

    @Test
    void snapshotValuesDoNotTrackLaterSourceMutation()
    {
        double x = 1.5;
        float yRot = 30.0F;
        boolean onGround = true;
        PacketSnapshot.MovePlayer first = new PacketSnapshot.MovePlayer(7, 1, WireFlow.SERVERBOUND,
            "minecraft:move_player_pos_rot", true, true, x, 64.0, -2.5, yRot, 5.0F, onGround, false);

        x = 99.0;
        yRot = -90.0F;
        onGround = false;

        assertEquals(1.5, first.x());
        assertEquals(30.0F, first.yRot());
        assertTrue(first.onGround());
    }
}
