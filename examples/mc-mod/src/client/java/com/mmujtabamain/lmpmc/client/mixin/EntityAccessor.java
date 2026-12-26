package com.mmujtabamain.lmpmc.client.mixin;

import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Direct access to vanilla shared flags for the preview apply/replace path. */
@Mixin(Entity.class)
public interface EntityAccessor
{
    @Invoker("setSharedFlag")
    void lmp$setSharedFlag(int flag, boolean value);
}
