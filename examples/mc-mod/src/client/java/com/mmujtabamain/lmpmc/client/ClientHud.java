package com.mmujtabamain.lmpmc.client;

import com.mmujtabamain.lmpmc.LmpMc;
import com.mmujtabamain.lmpmc.config.ClientSettings;
import com.mmujtabamain.lmpmc.lmp.LmpClientSession;
import com.mmujtabamain.lmpmc.natives.CoreClient;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.resources.Identifier;

import java.util.Locale;

/**
 * Client-only configurable top-bar HUD showing the synced server processing delay, active delays, peer-link/route
 * counts and preview/diagnostic counters.
 */
public final class ClientHud
{
    private static final int BAR_HEIGHT = 12;
    private static final int BACKGROUND = 0x99000000;
    private static final int TEXT_COLOR = 0xFFFFFFFF;

    private static volatile int serverProcessingDelayMs = -1;
    private static volatile String summary = "";
    private static volatile int linkCount;
    private static volatile int routeCount;
    private static long ticks;

    private ClientHud() { }

    public static void register()
    {
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) ->
                                                       {
                                                           serverProcessingDelayMs = -1;
                                                           linkCount = 0;
                                                           routeCount = 0;
                                                       });
        ClientTickEvents.END_CLIENT_TICK.register(client -> sample());
        HudElementRegistry.addLast(
                Identifier.fromNamespaceAndPath(LmpMc.MOD_ID, "hud"),
                ClientHud::render
        );
    }

    public static void setServerProcessingDelay(int processingDelayMs)
    {
        if (processingDelayMs < 0 || processingDelayMs > 2000) return;
        serverProcessingDelayMs = processingDelayMs;
    }

    public static int serverProcessingDelayMs()
    {
        return serverProcessingDelayMs;
    }

    private static void sample()
    {
        try
        {
            ClientSettings settings = ClientSettingsHolder.get();
            LmpClientSession session = ClientLmp.currentSession();
            boolean active = session != null && session.isActive();
            boolean enabled = active && session.isEnabled();
            long published = 0;
            long dropped = 0;
            long inbound = 0;
            long events = 0;
            long failures = 0;
            if (active)
            {
                published = session.observationsPublished();
                dropped = session.observationsDropped();
                inbound = session.upstreamRecords();
                events = session.coreEvents();
                failures = session.policyFailures() + session.coreEventFailures()
                           + session.peerEventErrors();
                if ((ticks++ % 5L) == 0L)
                {
                    int links = 0;
                    int routes = 0;
                    try
                    {
                        CoreClient core = session.core();
                        if (core != null)
                        {
                            links = core.links().size();
                            routes = core.grants().size();
                        }
                    }
                    catch (Throwable ignored)
                    {
                        links = 0;
                        routes = 0;
                    }
                    linkCount = links;
                    routeCount = routes;
                }
            }
            else
            {
                linkCount = 0;
                routeCount = 0;
            }
            String srv = serverProcessingDelayMs < 0 ? "--" : serverProcessingDelayMs + "ms";
            summary = String.format(
                    Locale.ROOT,
                    "LMP %s | srv %s | net in/out %d/%dms | peer in/out %d/%dms | links %d | "
                    + "routes %d | pub %d drop %d in %d evt %d fail %d",
                    enabled ? "ON" : "OFF", srv,
                    settings.receivingDelayMs, settings.sendingDelayMs,
                    settings.peerReceivingDelayMs, settings.peerSendingDelayMs,
                    linkCount, routeCount, published, dropped, inbound, events, failures
            );
        }
        catch (Throwable ignored)
        {
            // HUD sampling must never disturb the tick loop.
        }
    }

    private static void render(GuiGraphicsExtractor graphics)
    {
        try
        {
            if (!ClientSettingsHolder.get().showHud) return;
            Minecraft mc = Minecraft.getInstance();
            if (mc.player == null || mc.level == null) return;
            String text = summary;
            if (text.isEmpty()) return;
            int screenWidth = mc.getWindow().getGuiScaledWidth();
            int x = Math.max(4, (screenWidth - mc.font.width(text)) / 2);
            graphics.fill(0, 0, screenWidth, BAR_HEIGHT, BACKGROUND);
            graphics.text(mc.font, text, x, 2, TEXT_COLOR, true);
        }
        catch (Throwable ignored)
        {
            // HUD rendering must never disturb frame rendering.
        }
    }
}
