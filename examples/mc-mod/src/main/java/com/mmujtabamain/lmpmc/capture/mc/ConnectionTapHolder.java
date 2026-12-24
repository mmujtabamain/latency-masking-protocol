package com.mmujtabamain.lmpmc.capture.mc;

import com.mmujtabamain.lmpmc.capture.ConnectionTap;

/** Implemented by the Connection mixin so each connection owns its tap reference. */
public interface ConnectionTapHolder
{
    ConnectionTap lmp$captureTap();

    void lmp$captureTap(ConnectionTap tap);
}
