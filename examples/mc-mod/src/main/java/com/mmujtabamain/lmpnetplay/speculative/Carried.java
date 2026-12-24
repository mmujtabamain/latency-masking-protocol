package com.mmujtabamain.lmpnetplay.speculative;

import io.netty.buffer.Unpooled;
import net.minecraft.core.BlockPos;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ServerGamePacketListener;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.network.protocol.game.ServerboundPunchPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemPacket;

/**
 * The player packets that travel as LMP operations (spec 10.4): a kind byte, then vanilla's own
 * packet body. A fixed list: anything else a peer sends is not an action and is ignored.
 */
public final class Carried {
	public static final int PUNCH = 1, DIG = 2, USE_ON = 3, USE = 4;

	private Carried() {}

	/** The kind of operation this packet is, or 0 for everything LMP leaves alone. */
	public static int kind(Packet<?> packet) {
		return switch (packet) {
			case ServerboundPunchPacket p -> PUNCH;
			case ServerboundPlayerActionPacket p when digging(p) -> DIG;
			case ServerboundUseItemOnPacket p -> USE_ON;
			case ServerboundUseItemPacket p -> USE;
			default -> 0;
		};
	}

	private static boolean digging(ServerboundPlayerActionPacket p) {
		return switch (p.getAction()) {
			case START_DESTROY_BLOCK, STOP_DESTROY_BLOCK, ABORT_DESTROY_BLOCK -> true;
			default -> false;
		};
	}

	/** The operation's payload, or null when this packet is not one. */
	public static byte[] encode(Packet<?> packet) {
		int kind = kind(packet);
		if (kind == 0) return null;
		FriendlyByteBuf out = new FriendlyByteBuf(Unpooled.buffer(64));
		out.writeByte(kind);
		switch (packet) {
			case ServerboundPlayerActionPacket p -> ServerboundPlayerActionPacket.STREAM_CODEC.encode(out, p);
			case ServerboundUseItemOnPacket p -> ServerboundUseItemOnPacket.STREAM_CODEC.encode(out, p);
			case ServerboundUseItemPacket p -> ServerboundUseItemPacket.STREAM_CODEC.encode(out, p);
			default -> {
			}
		}
		byte[] bytes = new byte[out.readableBytes()];
		out.readBytes(bytes);
		return bytes;
	}

	/** The packet a peer's payload holds, or null when it is not exactly one of the listed kinds. */
	public static Packet<ServerGamePacketListener> decode(byte[] payload) {
		if (payload.length == 0) return null;
		FriendlyByteBuf in = new FriendlyByteBuf(Unpooled.wrappedBuffer(payload));
		try {
			Packet<ServerGamePacketListener> packet = switch (in.readByte()) {
				case PUNCH -> ServerboundPunchPacket.INSTANCE;
				case DIG -> read(ServerboundPlayerActionPacket.STREAM_CODEC, in);
				case USE_ON -> read(ServerboundUseItemOnPacket.STREAM_CODEC, in);
				case USE -> read(ServerboundUseItemPacket.STREAM_CODEC, in);
				default -> null;
			};
			return packet == null || in.isReadable() || kind(packet) != payload[0] ? null : packet;
		} catch (RuntimeException e) {
			return null;
		}
	}

	private static <T> T read(StreamCodec<FriendlyByteBuf, T> codec, FriendlyByteBuf in) {
		return codec.decode(in);
	}

	/** The block this action is about, or null when it is the player's own place. */
	public static BlockPos target(Packet<?> packet) {
		return switch (packet) {
			case ServerboundPlayerActionPacket p -> p.getPos();
			case ServerboundUseItemOnPacket p -> p.hitResult().getBlockPos();
			default -> null;
		};
	}
}
