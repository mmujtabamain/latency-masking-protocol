package com.mmujtabamain.lmpmc.client.mixin;

import com.mmujtabamain.lmpmc.client.ClientLmp;
import net.minecraft.network.PacketProcessor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Explicit client-thread ordering gate: any LMP payload handed off from a non-owner thread is
 * drained on the packet-processor thread after the queued vanilla packets, preserving wire order
 * relative to authoritative packet handlers.
 */
@Mixin(PacketProcessor.class)
public abstract class PacketProcessorPreviewMixin
{
    @Inject(method = "processQueuedPackets()V", at = @At("TAIL"))
    private void lmp$drainPreviewInbound(CallbackInfo ci)
    {
        try
        {
            ClientLmp.drainPendingInbound();
        }
        catch (Throwable ignored)
        {
            // Packet processing must never be disturbed by LMP intake.
        }
    }
}
