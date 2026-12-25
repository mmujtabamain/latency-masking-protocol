package com.mmujtabamain.lmpmc.config;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.Supplier;

/** One named boolean or bounded integer setting, backed by live thread-safe model fields. */
public final class Setting
{
    public enum Kind
    {
        BOOLEAN,
        INTEGER
    }

    private final String name;
    private final Kind kind;
    private final int min;
    private final int max;
    private final int defaultValue;
    private final boolean defaultBoolean;
    private final Supplier<String> getter;
    private final Consumer<Boolean> booleanSetter;
    private final IntConsumer intSetter;

    private Setting(String name, Kind kind, int min, int max, boolean defaultBoolean,
                    int defaultValue, Supplier<String> getter, Consumer<Boolean> booleanSetter,
                    IntConsumer intSetter)
    {
        this.name = name;
        this.kind = kind;
        this.min = min;
        this.max = max;
        this.defaultBoolean = defaultBoolean;
        this.defaultValue = defaultValue;
        this.getter = getter;
        this.booleanSetter = booleanSetter;
        this.intSetter = intSetter;
    }

    public static Setting bool(String name, boolean defaultValue, Supplier<Boolean> getter,
                               Consumer<Boolean> setter)
    {
        return new Setting(
                name, Kind.BOOLEAN, 0, 1, defaultValue, defaultValue ? 1 : 0,
                () -> Boolean.toString(getter.get()), setter, null
        );
    }

    public static Setting integer(String name, int min, int max, int defaultValue,
                                  Supplier<Integer> getter, IntConsumer setter)
    {
        return new Setting(
                name, Kind.INTEGER, min, max, false, defaultValue,
                () -> Integer.toString(getter.get()), null, setter
        );
    }

    public String name()
    {
        return name;
    }

    public Kind kind()
    {
        return kind;
    }

    public boolean isBoolean()
    {
        return kind == Kind.BOOLEAN;
    }

    public int min()
    {
        return min;
    }

    public int max()
    {
        return max;
    }

    public boolean defaultValue()
    {
        return defaultBoolean;
    }

    public int defaultInt()
    {
        return defaultValue;
    }

    public String get()
    {
        return getter.get();
    }

    void setBoolean(boolean value)
    {
        if (kind != Kind.BOOLEAN) throw new IllegalArgumentException(name + " is not a boolean");
        booleanSetter.accept(value);
    }

    void setInt(int value)
    {
        if (kind != Kind.INTEGER) throw new IllegalArgumentException(name + " is not an integer");
        intSetter.accept(value);
    }

    public String range()
    {
        return kind == Kind.BOOLEAN ? "true|false" : min + ".." + max;
    }

    public List<String> suggestions()
    {
        if (kind == Kind.BOOLEAN) return List.of("true", "false", "on", "off");
        return List.of(0, 50, 100, 250, 500, 1000, 2000).stream()
                   .filter(value -> value >= min && value <= max)
                   .map(String::valueOf)
                   .toList();
    }
}
