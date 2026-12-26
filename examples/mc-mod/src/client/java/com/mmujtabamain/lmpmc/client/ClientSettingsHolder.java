package com.mmujtabamain.lmpmc.client;

import com.mmujtabamain.lmpmc.config.ClientSettings;
import com.mmujtabamain.lmpmc.config.ConfigPaths;
import com.mmujtabamain.lmpmc.config.SettingsStore;
import net.fabricmc.loader.api.FabricLoader;

import java.nio.file.Path;

/** Loads/saves the client settings under config/lmp-mc/client.json. */
public final class ClientSettingsHolder
{
    private static volatile ClientSettings settings = new ClientSettings();
    private static volatile Path file;
    private static volatile boolean initialized;

    private ClientSettingsHolder()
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
        file = ConfigPaths.clientFile(configDir);
        settings = SettingsStore.loadClient(file);
    }

    public static ClientSettings get()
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
            file = ConfigPaths.clientFile(configDir);
        }
        return file;
    }

    public static boolean save()
    {
        return SettingsStore.saveClient(file(), get());
    }
}
