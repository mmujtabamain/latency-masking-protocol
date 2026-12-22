package com.mmujtabamain.lmpnetplay.speculative;

import java.util.List;
import java.util.function.IntPredicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.protocol.BundlePacket;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundBlockEventPacket;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundLevelEventPacket;
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket;
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundSoundEntityPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.network.protocol.game.ClientboundSwingAnimationPacket;

/** Which server events are an action's immediate, visible result, and when two of them are the same. */
public final class Events {
	private Events() {}

	/**
	 * Adds {@code packet} to {@code to} when a viewer may be shown it early: blocks, block events
	 * (chest lids, pistons), sounds, particles and swings, of players the viewer knows. Everything
	 * else (items, entities, chat, progress) waits for the real server.
	 */
	static void immediate(Packet<?> packet, BlockBox box, IntPredicate known, List<Packet<?>> to) {
		switch (packet) {
			case BundlePacket<?> b -> b.subPackets().forEach(p -> immediate(p, box, known, to));
			case ClientboundBlockUpdatePacket p -> {
				if (box.inside(p.getPos())) to.add(p);
			}
			case ClientboundSectionBlocksUpdatePacket p -> p.runUpdates((pos, state) -> {
				if (box.inside(pos)) to.add(new ClientboundBlockUpdatePacket(pos.immutable(), state));
			});
			case ClientboundBlockEventPacket p -> {
				if (box.inside(p.getPos())) to.add(p);
			}
			case ClientboundLevelEventPacket p -> {
				if (!p.isGlobalEvent()) to.add(p);
			}
			case ClientboundSoundPacket p -> to.add(p);
			case ClientboundSoundEntityPacket p -> {
				if (known.test(p.getId())) to.add(p);
			}
			case ClientboundSwingAnimationPacket p -> {
				if (known.test(p.entityId())) to.add(p);
			}
			case ClientboundLevelParticlesPacket p -> to.add(p);
			default -> {
			}
		}
	}

	/**
	 * What makes an event the same one from both servers, or null for a packet that is never shown
	 * early. Random details (a sound's pitch and seed) are left out. Blocks have no key: their
	 * state settles them, not a match.
	 */
	public static String key(Packet<?> packet) {
		return switch (packet) {
			case ClientboundBlockEventPacket p -> "block event " + BuiltInRegistries.BLOCK.getKey(p.getBlock()) + " " + at(p.getPos()) + " " + p.getB0() + " " + p.getB1();
			case ClientboundLevelEventPacket p -> "level event " + p.getType() + " " + at(p.getPos()) + " " + p.getData();
			case ClientboundSoundPacket p -> "sound " + p.getSound().getRegisteredName() + " " + at(BlockPos.containing(p.getX(), p.getY(), p.getZ()));
			case ClientboundSoundEntityPacket p -> "sound " + p.getSound().getRegisteredName() + " of " + p.getId();
			case ClientboundSwingAnimationPacket p -> "swing " + p.entityId() + " " + p.hand();
			case ClientboundLevelParticlesPacket p -> "particles " + BuiltInRegistries.PARTICLE_TYPE.getKey(p.particle().getType()) + " " +
				at(BlockPos.containing(p.x(), p.y(), p.z()));
			default -> null;
		};
	}

	private static String at(BlockPos p) {
		return p.getX() + "," + p.getY() + "," + p.getZ();
	}
}
