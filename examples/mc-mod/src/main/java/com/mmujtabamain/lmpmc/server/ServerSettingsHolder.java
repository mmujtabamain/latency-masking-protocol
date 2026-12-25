package com.mmujtabamain.lmpmc.server;

import com.mmujtabamain.lmpmc.config.ConfigPaths;
import com.mmujtabamain.lmpmc.config.ServerSettings;
import com.mmujtabamain.lmpmc.config.SettingsStore;
import net.fabricmc.loader.api.FabricLoader;

import java.nio.file.Path;

/** Loads/saves the dedicated/integrated server settings under config/lmp-mc/server.json. */
public final class ServerSettingsHolder
{
    private static volatile ServerSettings settings = new ServerSettings();
    private static volatile Path file;
    private static volatile boolean initialized;

    private ServerSettingsHolder()
    {
    }

    public static synchronized void init()
    {
        if (initialized) return;
        initialized = true;
        Path configDir;
        try
        {
            configDir = FabricLoader.getInstance().getConfigDir();
            if (configDir == null) configDir = Path.of("config");
        }
        catch (Throwable failure)
        {
            configDir = Path.of("config");
        }
        file = ConfigPaths.serverFile(configDir);
        settings = SettingsStore.loadServer(file);
    }

    public static ServerSettings get()
    {
        return settings;
    }

    public static Path file()
    {
        if (file == null)
        {
            Path configDir;
            try
            {
                configDir = FabricLoader.getInstance().getConfigDir();
                if (configDir == null) configDir = Path.of("config");
            }
            catch (Throwable failure)
            {
                configDir = Path.of("config");
            }
            file = ConfigPaths.serverFile(configDir);
        }
        return file;
    }

    public static boolean save()
    {
        return SettingsStore.saveServer(file(), get());
    }
}
