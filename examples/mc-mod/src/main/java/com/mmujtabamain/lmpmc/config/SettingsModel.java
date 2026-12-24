package com.mmujtabamain.lmpmc.config;

import java.util.List;

/** A Minecraft-free, thread-safe settings model with a fixed ordered setting list. */
public interface SettingsModel
{
    List<Setting> settings();

    /** Restores every setting to its default value. */
    void resetDefaults();
}
