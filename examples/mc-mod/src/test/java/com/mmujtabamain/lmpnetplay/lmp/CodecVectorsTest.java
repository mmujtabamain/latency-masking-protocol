package com.mmujtabamain.lmpnetplay.lmp;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;

/** Conformance with the C3 reference codec: docs/spec/vectors.json (tools/spec/vectors.c3). */
class CodecVectorsTest {
	static JsonObject vectors() throws Exception {
		Path p = Path.of("../../docs/spec/vectors.json");
		return JsonParser.parseString(Files.readString(p)).getAsJsonObject();
	}

	@Test
	void versionsMatchTheReference() throws Exception {
		JsonObject v = vectors();
		assertEquals(Integer.parseUnsignedInt(v.get("version").getAsString(), 16), Lmp.VERSION);
		assertEquals(Integer.parseUnsignedInt(v.get("peer_version").getAsString(), 16), Lmp.PEER_VERSION);
	}

	@Test
	void everyValidVectorDecodesFieldForFieldAndReencodesByteForByte() throws Exception {
		JsonArray valid = vectors().getAsJsonArray("valid");
		assertTrue(valid.size() >= 2 * (MsgType.values().length - 1), "every type is covered");
		for (JsonElement e : valid) {
			JsonObject v = e.getAsJsonObject();
			byte[] bytes = HexFormat.of().parseHex(v.get("bytes").getAsString());
			int channel = v.get("channel").getAsInt();
			MsgType type = MsgType.valueOf(v.get("type").getAsString());
			assertEquals(v.get("code").getAsInt(), type.code(), type + " code");
			assertEquals(v.get("schema").getAsString(), type.schema, type + " schema");
			assertEquals(channel, type.channel, type + " channel");
			Msg m = Codec.decode(bytes, channel);
			assertNotNull(m, type + " decodes");
			assertEquals(type, m.type);
			assertEquals(v.get("flags").getAsInt(), m.flags);
			JsonArray fields = v.getAsJsonArray("fields");
			for (int i = 0; i < fields.size(); i++) {
				assertEquals(Long.parseUnsignedLong(fields.get(i).getAsString()), m.f[i], type + " field " + i);
			}
			assertArrayEquals(HexFormat.of().parseHex(v.get("payload").getAsString()), m.payload, type + " payload");
			JsonArray list = v.getAsJsonArray("list");
			assertEquals(list.size(), m.list.length);
			for (int i = 0; i < list.size(); i++) assertEquals(Long.parseUnsignedLong(list.get(i).getAsString()), m.list[i]);
			assertArrayEquals(bytes, Codec.encode(m), type + " re-encodes identically");
			for (int c = 0; c < Lmp.CHANNELS; c++) if (c != channel) assertNull(Codec.decode(bytes, c), type + " on channel " + c);
		}
	}

	@Test
	void everyInvalidVectorIsRejected() throws Exception {
		for (JsonElement e : vectors().getAsJsonArray("invalid")) {
			JsonObject v = e.getAsJsonObject();
			byte[] bytes = HexFormat.of().parseHex(v.get("bytes").getAsString());
			assertNull(Codec.decode(bytes, v.get("channel").getAsInt()), v.get("why").getAsString());
		}
	}

	@Test
	void encodeRefusesValuesThatDoNotFitTheirWidth() {
		assertNull(Codec.encode(new Msg(MsgType.HELLO, 256, 0, 0)), "b over 255");
		assertNull(Codec.encode(new Msg(MsgType.HELLO, 0, 65536, 0)), "h over 65535");
		assertNull(Codec.encode(new Msg(MsgType.HELLO, 0, 0, 1L << 32)), "w over 32 bits");
		assertNull(Codec.encode(new Msg(MsgType.SUBMIT, 1, 2, 3).payload(new byte[Lmp.MAX_PAYLOAD + 1])), "payload over 1024");
		assertNull(Codec.encode(new Msg(MsgType.RENEW).list(new long[Lmp.MAX_LIST + 1])), "list over 16");
		assertNotNull(Codec.encode(new Msg(MsgType.GRANT, -1L, -1L, -1L, -1L, -1L, -1L, 0xFFFF_FFFFL)), "q uses all 64 bits");
	}
}
