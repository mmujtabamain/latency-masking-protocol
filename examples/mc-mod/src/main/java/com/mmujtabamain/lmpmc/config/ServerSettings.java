package com.mmujtabamain.lmpmc.config;

import java.util.List;

/** Minecraft-free dedicated/integrated server settings. */
public final class ServerSettings implements SettingsModel
{
    public static final int MIN_DELAY_MS = 0;
    public static final int MAX_DELAY_MS = 2000;

    public volatile int processingDelayMs = 0;

    private final List<Setting> settings = List.of(
            Setting.integer(
                    "processingDelayMs", MIN_DELAY_MS, MAX_DELAY_MS, 0,
                    () -> processingDelayMs, this::setProcessingDelayMs
            ));

    public static int clampDelayMs(int value)
    {
        return Math.max(MIN_DELAY_MS, Math.min(MAX_DELAY_MS, value));
    }

    public synchronized void setProcessingDelayMs(int value)
    {
        processingDelayMs = clampDelayMs(value);
    }

    @Override
    public List<Setting> settings()
    {
        return settings;
    }

    @Override
    public synchronized void resetDefaults()
    {
        processingDelayMs = 0;
    }
}
