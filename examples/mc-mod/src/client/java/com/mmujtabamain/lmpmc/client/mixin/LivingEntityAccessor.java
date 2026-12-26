package com.mmujtabamain.lmpmc.client.mixin;

import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Direct head-lerp/vanilla living-flag access for the preview apply/replace path. */
@Mixin(LivingEntity.class)
public interface LivingEntityAccessor
{
    @org.spongepowered.asm.mixin.Mutable
    @Accessor("swingState")
    void lmp$setSwingState(LivingEntity.SwingState state);

    @Accessor("lerpHeadSteps")
    void lmp$setLerpHeadSteps(int steps);

    @Invoker("setLivingEntityFlag")
    void lmp$setLivingEntityFlag(int flag, boolean value);
}
