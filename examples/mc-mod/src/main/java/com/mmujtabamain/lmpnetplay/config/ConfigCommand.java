package com.mmujtabamain.lmpnetplay.config;

import com.mmujtabamain.lmpnetplay.LmpNetplay;
import com.mmujtabamain.lmpnetplay.server.ServerSide;
import net.minecraft.commands.arguments.StringArgument;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import me.fzzyhmstrs.fzzy_config.api.ConfigApiJava;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.commands.CommandPermissionLevels;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;

/**
 * {@code /config server [setting] [value]}: reads or changes a server setting at once, for
 * operators (and the console). The change is saved and synced to every client's copy, so the Mod
 * Menu screen shows it too. Client settings are {@code /config client …}, handled on the client.
 */
public final class ConfigCommand {
	private ConfigCommand() {
	}

	public static void registerServer() {
		CommandRegistrationCallback.EVENT.register((dispatcher, context, selection) -> {
			LiteralArgumentBuilder<CommandSourceStack> server = Commands.literal("server")
				.requires(Commands.hasPermission(CommandPermissionLevels.LEVEL_GAMEMASTERS))
				.executes(c -> {
					c.getSource().sendSuccess(() -> Component.literal("LMP Netplay server settings:"), false);
					for (String line : Settings.describe(ServerSide.config)) c.getSource().sendSuccess(() -> Component.literal("  " + line), false);
					return 1;
				});
			for (Settings.Setting s : Settings.of(ServerSide.config)) {
				server.then(Commands.literal(s.name())
					.executes(c -> {
						c.getSource().sendSuccess(() -> Component.literal(s.name() + " = " + s.get(ServerSide.config) + "  (" + s.range() + ")"), false);
						return 1;
					})
					// No custom suggestions here: the server only allows registered providers. Modded
					// clients complete values from their own /config server tree (ClientConfigCommand).
					.then(Commands.argument("value", StringArgument.word())
						.executes(c -> {
							String error = Settings.set(ServerSide.config, s, StringArgument.getString(c, "value"));
							if (error != null) {
								c.getSource().sendFailure(Component.literal(error));
								return 0;
							}
							ServerSide.config.save();
							ConfigApiJava.network().syncConfig(ServerSide.config, c.getSource().getServer());
							String now = s.get(ServerSide.config);
							LmpNetplay.LOGGER.info("LMP: {} set server {} = {}", c.getSource().getTextName(), s.name(), now);
							c.getSource().sendSuccess(() -> Component.literal("server " + s.name() + " = " + now), true);
							return 1;
						})));
			}
			dispatcher.register(Commands.literal("config").then(server));
		});
	}
}
