package com.mmujtabamain.lmpmc.config;

import java.util.List;

/**
 * Minecraft-free client settings. Fields are volatile so Netty/render/tick threads can read live values safely; all
 * writes go through validated/clamped setters.
 */
public final class ClientSettings implements SettingsModel
{
    public static final int MIN_DELAY_MS = 0;
    public static final int MAX_DELAY_MS = 2000;

    public volatile boolean lmp = true;
    public volatile boolean showHud = true;
    public volatile boolean showServerHitboxes = false;
    public volatile int sendingDelayMs = 0;
    public volatile int receivingDelayMs = 0;
    public volatile int peerSendingDelayMs = 0;
    public volatile int peerReceivingDelayMs = 0;

    private final List<Setting> settings = List.of(
            Setting.bool("lmp", true, () -> lmp, this::setLmp),
            Setting.bool("showHud", true, () -> showHud, this::setShowHud),
            Setting.bool(
                    "showServerHitboxes", false, () -> showServerHitboxes,
                    this::setShowServerHitboxes
            ),
            Setting.integer(
                    "sendingDelayMs", MIN_DELAY_MS, MAX_DELAY_MS, 0,
                    () -> sendingDelayMs, this::setSendingDelayMs
            ),
            Setting.integer(
                    "receivingDelayMs", MIN_DELAY_MS, MAX_DELAY_MS, 0,
                    () -> receivingDelayMs, this::setReceivingDelayMs
            ),
            Setting.integer(
                    "peerSendingDelayMs", MIN_DELAY_MS, MAX_DELAY_MS, 0,
                    () -> peerSendingDelayMs, this::setPeerSendingDelayMs
            ),
            Setting.integer(
                    "peerReceivingDelayMs", MIN_DELAY_MS, MAX_DELAY_MS, 0,
                    () -> peerReceivingDelayMs, this::setPeerReceivingDelayMs
            )
    );

    public static int clampDelayMs(int value)
    {
        return Math.max(MIN_DELAY_MS, Math.min(MAX_DELAY_MS, value));
    }

    public synchronized void setLmp(boolean value)
    {
        lmp = value;
    }

    public synchronized void setShowHud(boolean value)
    {
        showHud = value;
    }

    public synchronized void setShowServerHitboxes(boolean value)
    {
        showServerHitboxes = value;
    }

    public synchronized void setSendingDelayMs(int value)
    {
        sendingDelayMs = clampDelayMs(value);
    }

    public synchronized void setReceivingDelayMs(int value)
    {
        receivingDelayMs = clampDelayMs(value);
    }

    public synchronized void setPeerSendingDelayMs(int value)
    {
        peerSendingDelayMs = clampDelayMs(value);
    }

    public synchronized void setPeerReceivingDelayMs(int value)
    {
        peerReceivingDelayMs = clampDelayMs(value);
    }

    @Override
    public List<Setting> settings()
    {
        return settings;
    }

    @Override
    public synchronized void resetDefaults()
    {
        lmp = true;
        showHud = true;
        showServerHitboxes = false;
        sendingDelayMs = 0;
        receivingDelayMs = 0;
        peerSendingDelayMs = 0;
        peerReceivingDelayMs = 0;
    }
}
