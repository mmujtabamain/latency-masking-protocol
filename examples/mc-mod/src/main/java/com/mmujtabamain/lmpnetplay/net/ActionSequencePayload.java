package com.mmujtabamain.lmpnetplay.net;

import com.mmujtabamain.lmpnetplay.LmpNetplay;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/**
 * The application channel of the COVERED movement stream (spec 10.2): sent right after the
 * vanilla movement packet of the same client tick, it names the action sequence that packet
 * carries, so the server can tell subscribers which previews its own updates now cover. It also
 * carries the action element (spec 10.3), which the server relays to relay-mode players.
 */
public record ActionSequencePayload(long sequence, byte[] action) implements CustomPacketPayload {
	public static final Type<ActionSequencePayload> TYPE = new Type<>(Identifier.fromNamespaceAndPath(LmpNetplay.MOD_ID, "seq"));
	public static final StreamCodec<FriendlyByteBuf, ActionSequencePayload> CODEC = CustomPacketPayload.codec(
		(p, out) -> {
			out.writeVarLong(p.sequence);
			out.writeByteArray(p.action);
		},
		in -> new ActionSequencePayload(in.readVarLong(), in.readByteArray(127)));

	@Override
	public Type<ActionSequencePayload> type() {
		return TYPE;
	}
}
