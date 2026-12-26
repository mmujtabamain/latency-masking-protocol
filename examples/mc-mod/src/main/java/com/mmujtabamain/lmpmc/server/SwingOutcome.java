package com.mmujtabamain.lmpmc.server;

import net.minecraft.world.entity.LivingEntity;

/** One-shot vanilla outcome of the preceding interaction on this play connection. */
public interface SwingOutcome
{
    LivingEntity.SwingDescription lmp$takeSwing();
}
