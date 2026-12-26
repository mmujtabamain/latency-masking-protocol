package com.mmujtabamain.lmpmc.preview;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ServerHitboxGeometryTest
{
    @Test
    void confirmedBoxMovesFromDisplayPositionToAuthoritativeBase()
    {
        // Display preview is 3 blocks ahead in X and 2 blocks above in Y.
        ServerHitboxGeometry.Box box = ServerHitboxGeometry.confirmedBox(
                10.0, 64.0, 5.0, 13.0, 66.0, 5.0,
                12.7, 66.0, 4.7, 13.3, 67.8, 5.3
        );
        assertEquals(9.7, box.minX(), 1e-9);
        assertEquals(64.0, box.minY(), 1e-9);
        assertEquals(4.7, box.minZ(), 1e-9);
        assertEquals(10.3, box.maxX(), 1e-9);
        assertEquals(65.8, box.maxY(), 1e-9);
        assertEquals(5.3, box.maxZ(), 1e-9);
    }

    @Test
    void confirmedBoxMatchesDisplayBoxWhenBaseAndDisplayAgree()
    {
        ServerHitboxGeometry.Box box = ServerHitboxGeometry.confirmedBox(
                -4.5, 70.0, 8.25, -4.5, 70.0, 8.25,
                -4.8, 70.0, 7.95, -4.2, 71.8, 8.55
        );
        assertEquals(-4.8, box.minX(), 1e-9);
        assertEquals(70.0, box.minY(), 1e-9);
        assertEquals(7.95, box.minZ(), 1e-9);
        assertEquals(-4.2, box.maxX(), 1e-9);
        assertEquals(71.8, box.maxY(), 1e-9);
        assertEquals(8.55, box.maxZ(), 1e-9);
    }
}
