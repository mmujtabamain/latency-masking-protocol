package com.mmujtabamain.lmpmc.capture;

import java.util.Objects;

/**
 * Immutable ownership record for one attached connection. The binding remembers which middleware
 * owns the tap so detaching on either side can never touch the other side's pipeline.
 */
public record CaptureBinding(CaptureMiddleware middleware, ConnectionTap tap, PlayerIdentity playerIdentity)
{
    public CaptureBinding
    {
        Objects.requireNonNull(middleware, "middleware");
        Objects.requireNonNull(tap, "tap");
        Objects.requireNonNull(playerIdentity, "playerIdentity");
    }

    public long connectionId()
    {
        return tap.connectionId();
    }

    public void release()
    {
        middleware.detach(tap);
    }
}
