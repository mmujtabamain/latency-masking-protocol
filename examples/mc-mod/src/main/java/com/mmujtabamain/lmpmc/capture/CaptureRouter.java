package com.mmujtabamain.lmpmc.capture;

import java.util.Objects;

/**
 * Minecraft-free routing for the independent client and server hook channels. Installing, uninstalling, toggling or
 * closing one side never alters the other side.
 */
public final class CaptureRouter
{
    private final CaptureMiddleware[] middleware = new CaptureMiddleware[CaptureSide.values().length];
    private volatile boolean anyEnabled;

    public synchronized void install(CaptureSide side, CaptureMiddleware captureMiddleware)
    {
        Objects.requireNonNull(side, "side");
        middleware[side.ordinal()] = captureMiddleware;
        refresh();
    }

    /** Removes {@code expected} only if it is still the installed middleware for {@code side}. */
    public synchronized boolean uninstall(CaptureSide side, CaptureMiddleware expected)
    {
        Objects.requireNonNull(side, "side");
        int index = side.ordinal();
        CaptureMiddleware current = middleware[index];
        if (current == null || (expected != null && current != expected)) return false;
        middleware[index] = null;
        refresh();
        return true;
    }

    public synchronized CaptureMiddleware middleware(CaptureSide side)
    {
        Objects.requireNonNull(side, "side");
        return middleware[side.ordinal()];
    }

    public boolean isEnabled(CaptureSide side)
    {
        CaptureMiddleware current = middleware(side);
        return current != null && current.isEnabled();
    }

    public synchronized void setEnabled(CaptureSide side, boolean enabled)
    {
        Objects.requireNonNull(side, "side");
        CaptureMiddleware current = middleware[side.ordinal()];
        if (current != null) current.setEnabled(enabled);
        refresh();
    }

    /** Refreshes the fast-path flag, e.g. after a middleware was toggled directly. */
    public synchronized void refreshEnabled()
    {
        refresh();
    }

    public boolean anyEnabled()
    {
        return anyEnabled;
    }

    private void refresh()
    {
        boolean any = false;
        for (CaptureMiddleware current : middleware)
        {
            if (current != null && current.isEnabled())
            {
                any = true;
                break;
            }
        }
        anyEnabled = any;
    }
}
