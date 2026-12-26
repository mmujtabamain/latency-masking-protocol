package com.mmujtabamain.lmpmc.mixin;

import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import com.mmujtabamain.lmpmc.capture.PacketSnapshot;
import com.mmujtabamain.lmpmc.capture.CaptureBinding;
import com.mmujtabamain.lmpmc.capture.mc.ConnectionCaptureHooks;
import com.mmujtabamain.lmpmc.capture.mc.ConnectionTapHolder;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Read-only capture seam at both terminal packet funnels. HEAD injections only observe: no cancel, no argument
 * mutation, no delay and no reorder of vanilla forwarding.
 */
@Mixin(Connection.class)
public abstract class ConnectionCaptureMixin implements ConnectionTapHolder
{
    @Unique
    private volatile CaptureBinding lmp$captureBinding;

    @Inject(
            method = "channelRead0(Lio/netty/channel/ChannelHandlerContext;Lnet/minecraft/network/protocol/Packet;)V",
            at = @At("HEAD")
    )
    private void lmp$captureInbound(ChannelHandlerContext ctx, Packet<?> packet, CallbackInfo ci)
    {
        try
        {
            ConnectionCaptureHooks.onInbound((Connection) (Object) this, packet);
        }
        catch (Throwable ignored)
        {
            // Read-only capture must never escape into vanilla packet handling.
        }
    }

    @Inject(
            method = "send(Lnet/minecraft/network/protocol/Packet;Lio/netty/channel/ChannelFutureListener;Z)V",
            at = @At("HEAD")
    )
    private void lmp$captureOutbound(Packet<?> packet, ChannelFutureListener listener, boolean flush,
                                     CallbackInfo ci, @Share("lmpSent") LocalRef<PacketSnapshot> sent)
    {
        try
        {
            sent.set(ConnectionCaptureHooks.onOutbound((Connection) (Object) this, packet));
        }
        catch (Throwable ignored)
        {
            // Read-only capture must never escape into vanilla packet sending.
        }
    }

    // Pair the marker with this exact vanilla send before the next action can run.
    // Invocation-local storage also isolates nested sends of LMP payloads.
    @Inject(
            method = "send(Lnet/minecraft/network/protocol/Packet;Lio/netty/channel/ChannelFutureListener;Z)V",
            at = @At("RETURN")
    )
    private void lmp$afterSend(Packet<?> packet, ChannelFutureListener listener, boolean flush,
                               CallbackInfo ci, @Share("lmpSent") LocalRef<PacketSnapshot> sent)
    {
        try
        {
            ConnectionCaptureHooks.afterSend(sent.get());
        }
        catch (Throwable ignored)
        {
            // A failed preview must never affect the original send.
        }
    }

    @Inject(method = "channelInactive(Lio/netty/channel/ChannelHandlerContext;)V", at = @At("HEAD"))
    private void lmp$captureInactive(ChannelHandlerContext ctx, CallbackInfo ci)
    {
        try
        {
            ConnectionCaptureHooks.onDisconnected((Connection) (Object) this);
        }
        catch (Throwable ignored)
        {
            // Capture teardown must never disturb vanilla disconnect handling.
        }
    }

    @Override
    public CaptureBinding lmp$captureBinding()
    {
        return this.lmp$captureBinding;
    }

    @Override
    public void lmp$captureBinding(CaptureBinding binding)
    {
        this.lmp$captureBinding = binding;
    }
}
