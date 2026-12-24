package com.mmujtabamain.lmpnetplay.speculative;

import com.mmujtabamain.lmpnetplay.action.Action;
import java.util.UUID;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;

/** A player as a viewer's client knows them: what the real server told it, and the pose they act from. */
public record Actor(int entity, String name, UUID uuid, GameType mode, Action pose, ItemStack mainHand, ItemStack offHand) {}
