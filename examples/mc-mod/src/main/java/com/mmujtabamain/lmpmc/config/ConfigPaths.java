package com.mmujtabamain.lmpmc.config;

import java.nio.file.Path;

/** Config file locations under the Minecraft config directory. */
public final class ConfigPaths
{
    public static final String DIRECTORY = "lmp-mc";
    public static final String CLIENT_FILE = "client.json";
    public static final String SERVER_FILE = "server.json";

    private ConfigPaths()
    {
    }

    public static Path clientFile(Path configDir)
    {
        return configDir.resolve(DIRECTORY).resolve(CLIENT_FILE);
    }

    public static Path serverFile(Path configDir)
    {
        return configDir.resolve(DIRECTORY).resolve(SERVER_FILE);
    }
}
