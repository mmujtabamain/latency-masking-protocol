package com.mmujtabamain.lmpmc.capture;

import java.util.Arrays;
import java.util.Objects;

/** Immutable, owned copy of a bounded byte payload. Never exposes its backing array. */
public final class OwnedBytes
{
    public static final OwnedBytes EMPTY = new OwnedBytes(new byte[0]);

    private final byte[] bytes;

    public OwnedBytes(byte[] source)
    {
        Objects.requireNonNull(source, "source");
        this.bytes = source.clone();
    }

    public OwnedBytes digest()
    {
        try
        {
            return new OwnedBytes(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
        }
        catch (java.security.NoSuchAlgorithmException impossible)
        {
            throw new AssertionError(impossible);
        }
    }

    public int length()
    {
        return bytes.length;
    }

    public boolean isEmpty()
    {
        return bytes.length == 0;
    }

    public byte byteAt(int index)
    {
        return bytes[index];
    }

    public byte[] copy()
    {
        return bytes.clone();
    }

    @Override
    public boolean equals(Object other)
    {
        return this == other || (other instanceof OwnedBytes owned && Arrays.equals(bytes, owned.bytes));
    }

    @Override
    public int hashCode()
    {
        return Arrays.hashCode(bytes);
    }

    @Override
    public String toString()
    {
        return "OwnedBytes[length=" + bytes.length + "]";
    }
}
