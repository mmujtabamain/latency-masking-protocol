package com.mmujtabamain.lmpmc.capture.mc;

import com.mmujtabamain.lmpmc.capture.CaptureBinding;

/** Implemented by the Connection mixin so each connection owns its capture binding reference. */
public interface ConnectionTapHolder
{
    CaptureBinding lmp$captureBinding();

    void lmp$captureBinding(CaptureBinding binding);
}
