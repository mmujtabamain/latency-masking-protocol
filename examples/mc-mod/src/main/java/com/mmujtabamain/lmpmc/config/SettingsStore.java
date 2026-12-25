package com.mmujtabamain.lmpmc.config;

import com.google.gson.*;

import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/**
 * JSON persistence with validation/clamping and atomic replace. Missing, malformed or out-of-range values never throw:
 * they fall back to defaults or clamp with a warning.
 */
public final class SettingsStore
{
    private static final System.Logger LOG = System.getLogger("lmp-mc-config");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private SettingsStore()
    {
    }

    public static ClientSettings loadClient(Path file)
    {
        ClientSettings settings = new ClientSettings();
        loadInto(settings, file);
        return settings;
    }

    public static ServerSettings loadServer(Path file)
    {
        ServerSettings settings = new ServerSettings();
        loadInto(settings, file);
        return settings;
    }

    public static boolean saveClient(Path file, ClientSettings settings)
    {
        return save(file, settings);
    }

    public static boolean saveServer(Path file, ServerSettings settings)
    {
        return save(file, settings);
    }

    public static boolean save(Path file, SettingsModel model)
    {
        if (file == null || model == null) return false;
        try
        {
            Path parent = file.toAbsolutePath().getParent();
            if (parent != null) Files.createDirectories(parent);
            JsonObject object = new JsonObject();
            for (Setting setting : model.settings())
            {
                if (setting.isBoolean())
                {
                    object.addProperty(setting.name(), Boolean.parseBoolean(setting.get()));
                }
                else
                {
                    object.addProperty(setting.name(), Integer.parseInt(setting.get()));
                }
            }
            Path temp = Files.createTempFile(parent, file.getFileName().toString(), ".tmp");
            try
            {
                Files.writeString(
                        temp, GSON.toJson(object) + System.lineSeparator(),
                        StandardCharsets.UTF_8
                );
                try
                {
                    Files.move(
                            temp, file, StandardCopyOption.ATOMIC_MOVE,
                            StandardCopyOption.REPLACE_EXISTING
                    );
                }
                catch (AtomicMoveNotSupportedException fallback)
                {
                    Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
                }
            }
            finally
            {
                Files.deleteIfExists(temp);
            }
            return true;
        }
        catch (Throwable failure)
        {
            LOG.log(
                    System.Logger.Level.WARNING,
                    "Could not save LMP MC settings to " + file + ": " + failure, failure
            );
            return false;
        }
    }

    public static void loadInto(SettingsModel model, Path file)
    {
        if (model == null) return;
        model.resetDefaults();
        if (file == null) return;
        if (!Files.exists(file))
        {
            return;
        }
        JsonObject object;
        try
        {
            String text = Files.readString(file, StandardCharsets.UTF_8);
            JsonElement parsed = JsonParser.parseString(text);
            if (!parsed.isJsonObject())
            {
                LOG.log(
                        System.Logger.Level.WARNING,
                        "Ignoring LMP MC settings " + file + ": root is not a JSON object"
                );
                return;
            }
            object = parsed.getAsJsonObject();
        }
        catch (Throwable failure)
        {
            LOG.log(
                    System.Logger.Level.WARNING,
                    "Ignoring malformed LMP MC settings " + file + ": " + failure
            );
            return;
        }
        for (Setting setting : model.settings())
        {
            JsonElement element = object.get(setting.name());
            if (element == null || element.isJsonNull()) continue;
            if (!element.isJsonPrimitive())
            {
                LOG.log(
                        System.Logger.Level.WARNING,
                        "Invalid LMP MC setting " + setting.name() + " in " + file
                        + ": expected a primitive, keeping default"
                );
                continue;
            }
            JsonPrimitive primitive = element.getAsJsonPrimitive();
            if (setting.isBoolean())
            {
                Boolean value = null;
                if (primitive.isBoolean())
                {
                    value = primitive.getAsBoolean();
                }
                else if (primitive.isString())
                {
                    value = Settings.parseBoolean(primitive.getAsString());
                }
                if (value == null)
                {
                    LOG.log(
                            System.Logger.Level.WARNING,
                            "Invalid LMP MC setting " + setting.name() + " in " + file
                            + ": expected true/false, keeping default"
                    );
                    continue;
                }
                try
                {
                    setting.setBoolean(value);
                }
                catch (Throwable failure)
                {
                    LOG.log(
                            System.Logger.Level.WARNING,
                            "Could not apply LMP MC setting " + setting.name() + ": " + failure
                    );
                }
            }
            else
            {
                int value;
                try
                {
                    if (primitive.isNumber())
                    {
                        double raw = primitive.getAsDouble();
                        if (raw != Math.rint(raw) || raw < Integer.MIN_VALUE
                            || raw > Integer.MAX_VALUE)
                        {
                            throw new NumberFormatException("not an int");
                        }
                        value = (int) raw;
                    }
                    else if (primitive.isString())
                    {
                        value = Integer.parseInt(primitive.getAsString().trim());
                    }
                    else
                    {
                        throw new NumberFormatException("not a number");
                    }
                }
                catch (Throwable failure)
                {
                    LOG.log(
                            System.Logger.Level.WARNING,
                            "Invalid LMP MC setting " + setting.name() + " in " + file
                            + ": expected an integer, keeping default"
                    );
                    continue;
                }
                int clamped = Math.max(setting.min(), Math.min(setting.max(), value));
                if (clamped != value)
                {
                    LOG.log(
                            System.Logger.Level.WARNING,
                            "Clamped LMP MC setting " + setting.name() + " from " + value + " to "
                            + clamped + " (" + setting.range() + ")"
                    );
                }
                try
                {
                    setting.setInt(clamped);
                }
                catch (Throwable failure)
                {
                    LOG.log(
                            System.Logger.Level.WARNING,
                            "Could not apply LMP MC setting " + setting.name() + ": " + failure
                    );
                }
            }
        }
    }
}
