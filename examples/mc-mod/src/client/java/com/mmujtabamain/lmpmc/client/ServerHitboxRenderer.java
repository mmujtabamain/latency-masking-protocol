package com.mmujtabamain.lmpmc.client;

import com.mmujtabamain.lmpmc.preview.ServerHitboxGeometry;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.gizmos.GizmoStyle;
import net.minecraft.gizmos.Gizmos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Draws cyan boxes at remote players' server-confirmed poses using Minecraft's per-tick gizmos.
 * Independent of the LMP preview toggle and of native availability; never throws into the tick.
 */
public final class ServerHitboxRenderer
{
    private static final int COLOR = 0xFF00E5FF;
    private static final float STROKE = 2f;

    private ServerHitboxRenderer()
    {
    }

    public static void register()
    {
        ClientTickEvents.END_CLIENT_TICK.register(ServerHitboxRenderer::tick);
    }

    static void tick(Minecraft minecraft)
    {
        try
        {
            if (!ClientSettingsHolder.get().showServerHitboxes) return;
            if (minecraft == null || minecraft.level == null || minecraft.player == null) return;
            try (var ignored = minecraft.collectPerTickGizmos())
            {
                for (Player player : minecraft.level.players())
                {
                    try
                    {
                        draw(minecraft, player);
                    }
                    catch (Throwable ignoredPlayer)
                    {
                        // One bad entity must not break the tick loop or other hitboxes.
                    }
                }
            }
        }
        catch (Throwable ignored)
        {
            // Hitbox rendering must never disturb the client tick.
        }
    }

    private static void draw(Minecraft minecraft, Player player)
    {
        if (player == null || player == minecraft.player || player.isLocalPlayer()
            || player.isRemoved())
        {
            return;
        }
        if (player.level() != minecraft.level) return;
        if (player.isInvisibleTo(minecraft.player)) return;
        Entity entity = player;
        Vec3 base = entity.getPositionCodec().getBase();
        Vec3 display = entity.position();
        AABB box = entity.getBoundingBox();
        ServerHitboxGeometry.Box confirmed = ServerHitboxGeometry.confirmedBox(
            base.x, base.y, base.z, display.x, display.y, display.z,
            box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ);
        Gizmos.cuboid(new AABB(confirmed.minX(), confirmed.minY(), confirmed.minZ(),
            confirmed.maxX(), confirmed.maxY(), confirmed.maxZ()),
            GizmoStyle.stroke(COLOR, STROKE));
    }
}
