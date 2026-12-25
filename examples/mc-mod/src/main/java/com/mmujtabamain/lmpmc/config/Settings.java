package com.mmujtabamain.lmpmc.config;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Lookup/describe/set helpers shared by commands and the Cloth Config screen. */
public final class Settings
{
    private Settings()
    {
    }

    public static List<Setting> of(SettingsModel model)
    {
        return List.copyOf(model.settings());
    }

    /** Every setting as "name = value  (range)", for /lmp-config with no setting named. */
    public static List<String> describe(SettingsModel model)
    {
        List<String> out = new ArrayList<>();
        for (Setting setting : of(model))
        {
            out.add(setting.name() + " = " + setting.get() + "  (" + setting.range() + ")");
        }
        return out;
    }

    public static Setting find(SettingsModel model, String name)
    {
        if (name == null) return null;
        for (Setting setting : of(model))
        {
            if (setting.name().equalsIgnoreCase(name)) return setting;
        }
        return null;
    }

    public static Boolean parseBoolean(String text)
    {
        if (text == null) return null;
        String value = text.trim().toLowerCase(Locale.ROOT);
        return switch (value)
        {
            case "true", "on", "1" -> Boolean.TRUE;
            case "false", "off", "0" -> Boolean.FALSE;
            default -> null;
        };
    }

    public static String set(SettingsModel model, String name, String text)
    {
        Setting setting = find(model, name);
        if (setting == null) return "unknown setting " + name;
        return set(model, setting, text);
    }

    /** Sets a value from text; returns null on success, or why it was refused. */
    public static String set(SettingsModel model, Setting setting, String text)
    {
        if (setting == null) return "unknown setting";
        if (model == null) return "unknown setting " + setting.name();
        if (!model.settings().contains(setting))
        {
            // Allow callers to pass a matching setting spec from another instance of the same model.
            Setting matched = find(model, setting.name());
            if (matched == null) return "unknown setting " + setting.name();
            setting = matched;
        }
        if (setting.isBoolean())
        {
            Boolean value = parseBoolean(text);
            if (value == null) return setting.name() + " takes true or false (on/off)";
            setting.setBoolean(value);
            return null;
        }
        int value;
        try
        {
            value = Integer.parseInt(text == null ? "" : text.trim());
        }
        catch (NumberFormatException failure)
        {
            return setting.name() + " takes a whole number, " + setting.range();
        }
        if (value < setting.min() || value > setting.max())
        {
            return setting.name() + " must be within " + setting.range();
        }
        setting.setInt(value);
        return null;
    }
}
