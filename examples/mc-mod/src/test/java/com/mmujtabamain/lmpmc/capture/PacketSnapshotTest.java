package com.mmujtabamain.lmpmc.capture;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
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
                    || componentType == WireFlow.class
                    || componentType == PlayerIdentity.class
                    || componentType == OwnedBytes.class
                    || componentType == BlockUpdateBatch.class
                    || componentType == EquipmentUpdateBatch.class
                    || componentType == EntityIdBatch.class
                    || componentType == PlayerInfoBatch.class
                    || componentType == OwnedStrings.class;
                assertTrue(owned, type.getSimpleName() + "." + component.getName()
                    + " retains non-owned type " + componentType.getName());
                assertFalse(componentType.isArray());
            }
        }
    }

    @Test
    void ownedBytesAndBlockBatchDoNotTrackSourceMutation()
    {
        byte[] source = { 1, 2, 3 };
        OwnedBytes bytes = new OwnedBytes(source);
        source[0] = 99;
        assertEquals(1, bytes.byteAt(0));
        byte[] copy = bytes.copy();
        copy[1] = 88;
        assertEquals(2, bytes.byteAt(1));
        assertEquals(new OwnedBytes(new byte[] { 1, 2, 3 }), bytes);

        BlockUpdate[] updates = { new BlockUpdate(10L, 2) };
        BlockUpdateBatch batch = new BlockUpdateBatch(updates);
        updates[0] = new BlockUpdate(99L, 9);
        assertEquals(10L, batch.get(0).blockPos());
        assertEquals(2, batch.get(0).blockStateId());
        assertEquals(1, batch.size());
    }

    @Test
    void immutableBatchesAndStringsDoNotTrackSourceMutation()
    {
        int[] ids = { 4, 5 };
        EntityIdBatch entityIds = new EntityIdBatch(ids);
        ids[0] = 99;
        assertEquals(4, entityIds.get(0));
        assertArrayEquals(new int[] { 4, 5 }, entityIds.toIntArray());

        PlayerInfoEntry[] entries = { new PlayerInfoEntry("uuid-a", "Alice") };
        PlayerInfoBatch info = new PlayerInfoBatch(entries);
        entries[0] = null;
        assertEquals("Alice", info.get(0).name());

        String[] strings = { "a", "b" };
        OwnedStrings owned = new OwnedStrings(strings);
        strings[0] = "mutated";
        assertEquals("a", owned.get(0));
        var list = owned.toList();
        list.set(0, "changed");
        assertEquals("a", owned.get(0));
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
