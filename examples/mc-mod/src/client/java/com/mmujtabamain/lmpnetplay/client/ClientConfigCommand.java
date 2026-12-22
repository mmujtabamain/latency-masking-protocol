package com.mmujtabamain.lmpnetplay.client;

import com.mmujtabamain.lmpnetplay.LmpNetplay;
import com.mmujtabamain.lmpnetplay.config.ServerConfig;
import com.mmujtabamain.lmpnetplay.config.Settings;
import net.minecraft.commands.arguments.StringArgument;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundChatCommandPacket;

/**
 * {@code /config client [setting] [value]} changes this client's settings at once (saved to
 * config/lmp-netplay/client.toml). {@code /config server …} is completed here from the synced
 * server settings and sent on to the server, which checks the operator permission.
 */
public final class ClientConfigCommand {
	private ClientConfigCommand() {
	}

	public static void register() {
		ClientCommandRegistrationCallback.EVENT.register((dispatcher, context) -> {
			LiteralArgumentBuilder<FabricClientCommandSource> client = ClientCommands.literal("client").executes(c -> {
				c.getSource().sendFeedback(Component.literal("LMP Netplay client settings:"));
				for (String line : Settings.describe(ClientSide.config)) c.getSource().sendFeedback(Component.literal("  " + line));
				return 1;
			});
			for (Settings.Setting s : Settings.of(ClientSide.config)) {
				client.then(ClientCommands.literal(s.name())
					.executes(c -> {
						c.getSource().sendFeedback(Component.literal(s.name() + " = " + s.get(ClientSide.config) + "  (" + s.range() + ")"));
						return 1;
					})
					.then(ClientCommands.argument("value", StringArgument.word())
						.suggests((c, b) -> {
							for (String v : s.suggestions()) if (v.startsWith(b.getRemainingLowerCase())) b.suggest(v);
							return b.buildFuture();
						})
						.executes(c -> {
							String error = Settings.set(ClientSide.config, s, StringArgument.getString(c, "value"));
							if (error != null) {
								c.getSource().sendError(Component.literal(error));
								return 0;
							}
							ClientSide.config.save();
							LmpNetplay.LOGGER.info("LMP: set client {} = {}", s.name(), s.get(ClientSide.config));
							c.getSource().sendFeedback(Component.literal("client " + s.name() + " = " + s.get(ClientSide.config)));
							return 1;
						})));
			}
			// Server settings: forwarded as typed, so the server applies its own permission check.
			LiteralArgumentBuilder<FabricClientCommandSource> server = ClientCommands.literal("server").executes(c -> forward("config server"));
			for (Settings.Setting s : Settings.of(new ServerConfig())) {
				server.then(ClientCommands.literal(s.name())
					.executes(c -> forward("config server " + s.name()))
					.then(ClientCommands.argument("value", StringArgument.word())
						.suggests((c, b) -> {
							for (String v : s.suggestions()) if (v.startsWith(b.getRemainingLowerCase())) b.suggest(v);
							return b.buildFuture();
						})
						.executes(c -> forward("config server " + s.name() + " " + StringArgument.getString(c, "value")))));
			}
			dispatcher.register(ClientCommands.literal("config").then(client).then(server));
		});
	}

	private static int forward(String command) {
		Minecraft mc = Minecraft.getInstance();
		if (mc.getConnection() == null) return 0;
		// sendCommand re-enters Fabric's client dispatcher for this same literal.
		// These config commands only take unsigned word arguments.
		mc.getConnection().send(new ServerboundChatCommandPacket(command));
		return 1;
	}
}
