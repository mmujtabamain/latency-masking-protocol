package com.mmujtabamain.lmpnetplay.config;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import me.fzzyhmstrs.fzzy_config.validation.number.ValidatedInt;

/**
 * The settings of a config object for {@code /config}: its public boolean and int fields, by
 * name, with the bounds of their {@code @ValidatedInt.Restrict}. Pure reflection, so the
 * command always matches the menu.
 */
public final class Settings {
	private Settings() {
	}

	public record Setting(String name, Field field, boolean isBoolean, int min, int max, Object[] choices) {
		public String get(Object config) {
			try {
				Object v = field.get(config);
				return choices != null ? v.toString().toLowerCase() : String.valueOf(v);
			} catch (IllegalAccessException e) {
				throw new IllegalStateException(e);
			}
		}

		public String range() {
			if (choices != null) {
				StringBuilder b = new StringBuilder();
				for (Object c : choices) b.append(b.length() == 0 ? "" : "|").append(c.toString().toLowerCase());
				return b.toString();
			}
			return isBoolean ? "true|false" : min + ".." + max;
		}

		/** Values to suggest when completing the command. */
		public java.util.List<String> suggestions() {
			if (choices != null) {
				java.util.List<String> out = new ArrayList<>();
				for (Object c : choices) out.add(c.toString().toLowerCase());
				return out;
			}
			if (isBoolean) return java.util.List.of("true", "false");
			return java.util.List.of(String.valueOf(min), String.valueOf(max));
		}
	}

	public static List<Setting> of(Object config) {
		List<Setting> out = new ArrayList<>();
		for (Field f : config.getClass().getFields()) {
			int mod = f.getModifiers();
			if (Modifier.isStatic(mod) || Modifier.isFinal(mod) || f.getDeclaringClass() != config.getClass()) continue;
			if (f.getType() == boolean.class) out.add(new Setting(f.getName(), f, true, 0, 1, null));
			else if (f.getType().isEnum()) out.add(new Setting(f.getName(), f, false, 0, 0, f.getType().getEnumConstants()));
			else if (f.getType() == int.class) {
				ValidatedInt.Restrict r = f.getAnnotation(ValidatedInt.Restrict.class);
				out.add(new Setting(f.getName(), f, false, r == null ? Integer.MIN_VALUE : r.min(), r == null ? Integer.MAX_VALUE : r.max(), null));
			}
		}
		return out;
	}

	/** Every setting as "name = value (range)", for /config with no setting named. */
	public static List<String> describe(Object config) {
		List<String> out = new ArrayList<>();
		for (Setting s : of(config)) out.add(s.name() + " = " + s.get(config) + "  (" + s.range() + ")");
		return out;
	}

	public static Setting find(Object config, String name) {
		for (Setting s : of(config)) if (s.name().equalsIgnoreCase(name)) return s;
		return null;
	}

	/** Sets a value from text; returns null on success, or why it was refused. */
	public static String set(Object config, Setting s, String text) {
		try {
			if (s.choices() != null) {
				for (Object c : s.choices()) {
					if (c.toString().equalsIgnoreCase(text)) {
						s.field().set(config, c);
						return null;
					}
				}
				return s.name() + " takes one of " + s.range();
			}
			if (s.isBoolean()) {
				String t = text.toLowerCase();
				boolean v;
				if (t.equals("true") || t.equals("on") || t.equals("1")) v = true;
				else if (t.equals("false") || t.equals("off") || t.equals("0")) v = false;
				else return s.name() + " takes true or false (on/off)";
				s.field().setBoolean(config, v);
			} else {
				int v;
				try {
					v = Integer.parseInt(text);
				} catch (NumberFormatException e) {
					return s.name() + " takes a whole number, " + s.range();
				}
				if (v < s.min() || v > s.max()) return s.name() + " must be within " + s.range();
				s.field().setInt(config, v);
			}
			return null;
		} catch (IllegalAccessException e) {
			throw new IllegalStateException(e);
		}
	}
}
