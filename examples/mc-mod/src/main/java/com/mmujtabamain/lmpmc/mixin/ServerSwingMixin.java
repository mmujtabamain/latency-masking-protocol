package com.mmujtabamain.lmpmc.mixin;

import com.mmujtabamain.lmpmc.server.SwingOutcome;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.LivingEntity.SwingDescription;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** A previous swing can still be animating when vanilla rejects another click. */
@Mixin(ServerGamePacketListenerImpl.class)
public abstract class ServerSwingMixin implements SwingOutcome
{
    @Unique private SwingDescription lmp$before;
    @Unique private SwingDescription lmp$result;

    @Inject(method = {"handlePunch", "handleUseItemOn", "handleUseItem", "handleInteract"},
            at = @At(value = "INVOKE", target = "Lnet/minecraft/network/protocol/PacketUtils;ensureRunningOnSameThread(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketListener;Lnet/minecraft/server/level/ServerLevel;)V", shift = At.Shift.AFTER))
    private void lmp$beforeClick(CallbackInfo ci)
    {
        lmp$before = ((ServerGamePacketListenerImpl) (Object) this).getPlayer().getCurrentSwing();
        lmp$result = null;
    }

    @Inject(method = {"handlePunch", "handleUseItemOn", "handleUseItem", "handleInteract"}, at = @At("RETURN"))
    private void lmp$afterClick(CallbackInfo ci)
    {
        var swing = ((ServerGamePacketListenerImpl) (Object) this).getPlayer().getCurrentSwing();
        if (swing != lmp$before) lmp$result = swing;
    }

    @Override
    public SwingDescription lmp$takeSwing()
    {
        var result = lmp$result;
        lmp$result = null;
        return result;
    }
}
