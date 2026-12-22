package com.mmujtabamain.lmpnetplay.config;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.google.gson.JsonParser;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** The settings are deliberately few, and each has a label. Reads the sources: the classes need Minecraft. */
class ConfigSurfaceTest {
	private static List<String> settings(String type) throws Exception {
		String src = Files.readString(Path.of("src/main/java/com/mmujtabamain/lmpnetplay/config/" + type + ".java"));
		Matcher m = Pattern.compile("(?m)^\\tpublic \\w+ (\\w+) = ").matcher(src);
		List<String> names = new ArrayList<>();
		while (m.find()) names.add(m.group(1));
		return names;
	}

	@Test
	void onlyTheAgreedSettingsExist() throws Exception {
		assertEquals(List.of("processingDelayMs", "relayEnabled"), settings("ServerConfig"));
		assertEquals(List.of("lmp", "sendingDelayMs", "receivingDelayMs", "showServerHitboxes"), settings("ClientConfig"));
	}

	@Test
	void everySettingHasALabelAndNoLabelIsLeftOver() throws Exception {
		TreeSet<String> expected = new TreeSet<>(List.of("lmp-netplay.server", "lmp-netplay.client"));
		for (String side : List.of("Server", "Client")) {
			for (String name : settings(side + "Config")) {
				String key = "lmp-netplay." + side.toLowerCase() + "." + name;
				expected.add(key);
				expected.add(key + ".desc");
			}
		}
		String json = Files.readString(Path.of("src/main/resources/assets/lmp-netplay/lang/en_us.json"));
		assertEquals(expected, new TreeSet<>(JsonParser.parseString(json).getAsJsonObject().keySet()));
	}
}
