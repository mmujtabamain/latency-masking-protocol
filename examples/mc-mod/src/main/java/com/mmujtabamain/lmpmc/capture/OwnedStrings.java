package com.mmujtabamain.lmpmc.capture;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/** Immutable owned copy of a bounded list of strings (UUIDs, profile fields, ...). */
public final class OwnedStrings
{
    public static final OwnedStrings EMPTY = new OwnedStrings(new String[0]);

    private final String[] values;

    public OwnedStrings(String[] source)
    {
        Objects.requireNonNull(source, "source");
        values = source.clone();
        for (String value : values) Objects.requireNonNull(value, "value");
    }

    public static OwnedStrings from(List<String> source)
    {
        Objects.requireNonNull(source, "source");
        return new OwnedStrings(source.toArray(String[]::new));
    }

    public int size()
    {
        return values.length;
    }

    public boolean isEmpty()
    {
        return values.length == 0;
    }

    public String get(int index)
    {
        return values[index];
    }

    public List<String> values()
    {
        return List.of(values);
    }

    public List<String> toList()
    {
        return new ArrayList<>(Arrays.asList(values));
    }

    @Override
    public boolean equals(Object other)
    {
        return this == other
               || (other instanceof OwnedStrings strings && Arrays.equals(values, strings.values));
    }

    @Override
    public int hashCode()
    {
        return Arrays.hashCode(values);
    }

    @Override
    public String toString()
    {
        return "OwnedStrings[count=" + values.length + "]";
    }
}
