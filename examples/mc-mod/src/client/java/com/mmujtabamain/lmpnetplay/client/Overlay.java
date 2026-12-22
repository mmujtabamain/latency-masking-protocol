package com.mmujtabamain.lmpnetplay.client;

import com.mmujtabamain.lmpnetplay.LmpNetplay;
import com.mmujtabamain.lmpnetplay.client.config.ModConfig;
import java.util.List;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;

/** A small top-left overlay: how each nearby player's actions reach this client. */
public final class Overlay {
	private Overlay() {}

	public static void init() {
		HudElementRegistry.addLast(Identifier.fromNamespaceAndPath(LmpNetplay.MOD_ID, "overlay"), graphics -> {
			Minecraft mc = Minecraft.getInstance();
			if (!ModConfig.get().showOverlay) return;
			List<String> lines = ClientSide.overlayLines(mc);
			int y = 4;
			for (String line : lines) {
				int color = line.startsWith("\u25cf") ? 0xFF34D399 : line.startsWith("\u25cb") ? 0xFFA1A1AA : 0xFFFFFFFF;
				graphics.text(mc.font, line, 4, y, color, true);
				y += 10;
			}
		});
	}
}
