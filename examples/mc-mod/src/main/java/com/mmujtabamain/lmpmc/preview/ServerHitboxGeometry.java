package com.mmujtabamain.lmpmc.preview;

/**
 * Pure geometry for drawing a remote player's server-confirmed box while the visible preview position may have moved
 * ahead. The offset is base (authoritative) minus display position.
 */
public final class ServerHitboxGeometry
{
    private ServerHitboxGeometry()
    {
    }

    public record Box(double minX, double minY, double minZ, double maxX, double maxY,
                      double maxZ)
    {
    }

    public static Box confirmedBox(double baseX, double baseY, double baseZ,
                                   double displayX, double displayY, double displayZ,
                                   double minX, double minY, double minZ, double maxX, double maxY, double maxZ)
    {
        double offsetX = baseX - displayX;
        double offsetY = baseY - displayY;
        double offsetZ = baseZ - displayZ;
        return new Box(
                minX + offsetX, minY + offsetY, minZ + offsetZ,
                maxX + offsetX, maxY + offsetY, maxZ + offsetZ
        );
    }
}
