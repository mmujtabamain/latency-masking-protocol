package com.mmujtabamain.lmpnetplay.config;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import me.fzzyhmstrs.fzzy_config.validation.number.ValidatedInt;
import org.junit.jupiter.api.Test;

/** What /config reads and writes: the settings of a config object, by reflection. */
class SettingsTest {
	enum Kind { SERVER, RELAY, ADAPTIVE }

	public static class Sample {
		public boolean enabled = true;
		@ValidatedInt.Restrict(min = 0, max = 5000)
		public int simulatedDelayMs = 0;
		public Kind mode = Kind.ADAPTIVE;
		public String ignored = "not a setting";
		public static int alsoIgnored = 1;
	}

	@Test
	void listsBooleansIntsAndEnumsInDeclarationOrder() {
		List<String> names = Settings.of(new Sample()).stream().map(Settings.Setting::name).toList();
		assertEquals(List.of("enabled", "simulatedDelayMs", "mode"), names);
	}

	@Test
	void describesValuesAndRanges() {
		assertEquals(List.of("enabled = true  (true|false)", "simulatedDelayMs = 0  (0..5000)", "mode = adaptive  (server|relay|adaptive)"),
			Settings.describe(new Sample()));
	}

	@Test
	void setsAValueOfEachKind() {
		Sample c = new Sample();
		assertNull(Settings.set(c, Settings.find(c, "enabled"), "off"));
		assertNull(Settings.set(c, Settings.find(c, "SIMULATEDDELAYMS"), "250"));
		assertNull(Settings.set(c, Settings.find(c, "mode"), "Relay"));
		assertFalse(c.enabled);
		assertEquals(250, c.simulatedDelayMs);
		assertEquals(Kind.RELAY, c.mode);
	}

	@Test
	void refusesBadValuesAndLeavesTheSettingAlone() {
		Sample c = new Sample();
		assertEquals("simulatedDelayMs must be within 0..5000", Settings.set(c, Settings.find(c, "simulatedDelayMs"), "5001"));
		assertEquals("simulatedDelayMs takes a whole number, 0..5000", Settings.set(c, Settings.find(c, "simulatedDelayMs"), "fast"));
		assertEquals("enabled takes true or false (on/off)", Settings.set(c, Settings.find(c, "enabled"), "maybe"));
		assertEquals("mode takes one of server|relay|adaptive", Settings.set(c, Settings.find(c, "mode"), "mesh"));
		assertEquals(0, c.simulatedDelayMs);
		assertTrue(c.enabled);
		assertEquals(Kind.ADAPTIVE, c.mode);
		assertNull(Settings.find(c, "nonexistent"));
	}

	@Test
	void suggestsChoicesAndBounds() {
		Sample c = new Sample();
		assertEquals(List.of("server", "relay", "adaptive"), Settings.find(c, "mode").suggestions());
		assertEquals(List.of("true", "false"), Settings.find(c, "enabled").suggestions());
		assertEquals(List.of("0", "5000"), Settings.find(c, "simulatedDelayMs").suggestions());
	}
}
