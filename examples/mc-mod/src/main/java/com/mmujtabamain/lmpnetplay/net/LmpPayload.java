package com.mmujtabamain.lmpnetplay.net;

import com.mmujtabamain.lmpnetplay.LmpNetplay;
import com.mmujtabamain.lmpnetplay.lmp.Lmp;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/**
 * One LMP record on the game connection (spec section 10.2, Minecraft binding): the LMP channel
 * number, then the record bytes. Both directions use this single custom payload.
 */
public record LmpPayload(int channel, byte[] record) implements CustomPacketPayload {
	public static final Type<LmpPayload> TYPE = new Type<>(Identifier.fromNamespaceAndPath(LmpNetplay.MOD_ID, "lmp"));
	public static final StreamCodec<FriendlyByteBuf, LmpPayload> CODEC = CustomPacketPayload.codec(LmpPayload::write, LmpPayload::read);

	private static LmpPayload read(FriendlyByteBuf in) {
		int channel = in.readUnsignedByte();
		byte[] record = in.readByteArray(Lmp.PACKET_CEILING);
		return new LmpPayload(channel, record);
	}

	private void write(FriendlyByteBuf out) {
		out.writeByte(channel);
		out.writeByteArray(record);
	}

	@Override
	public Type<LmpPayload> type() {
		return TYPE;
	}
}
