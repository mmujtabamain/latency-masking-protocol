package com.mmujtabamain.lmpmc.client;

import com.mmujtabamain.lmpmc.LmpMc;
import com.mmujtabamain.lmpmc.config.ClientSettings;
import com.mmujtabamain.lmpmc.config.ServerSettings;
import com.mmujtabamain.lmpmc.config.Setting;
import com.mmujtabamain.lmpmc.config.Settings;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.minecraft.client.Minecraft;
import net.minecraft.commands.arguments.StringArgument;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundChatCommandPacket;

/**
 * {@code /config client [setting] [value]} changes this client's settings at once and saves them
 * to config/lmp-mc/client.json. {@code /config server ...} is completed locally and forwarded to
 * the server, which enforces the operator permission check.
 */
public final class ClientConfigCommand
{
    private ClientConfigCommand()
    {
    }

    public static void register()
    {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, context) ->
        {
            LiteralArgumentBuilder<FabricClientCommandSource> client =
                ClientCommands.literal("client").executes(command ->
                {
                    FabricClientCommandSource source = command.getSource();
                    source.sendFeedback(Component.literal("LMP MC client settings:"));
                    for (String line : Settings.describe(ClientSettingsHolder.get()))
                    {
                        source.sendFeedback(Component.literal("  " + line));
                    }
                    return 1;
                });
            for (Setting setting : Settings.of(ClientSettingsHolder.get()))
            {
                client.then(ClientCommands.literal(setting.name())
                    .executes(command ->
                    {
                        FabricClientCommandSource source = command.getSource();
                        ClientSettings settings = ClientSettingsHolder.get();
                        Setting live = Settings.find(settings, setting.name());
                        source.sendFeedback(Component.literal(live.name() + " = " + live.get()
                            + "  (" + live.range() + ")"));
                        return 1;
                    })
                    .then(ClientCommands.argument("value", StringArgument.word())
                        .suggests((command, builder) ->
                        {
                            String remaining = builder.getRemainingLowerCase();
                            for (String value : setting.suggestions())
                            {
                                if (value.startsWith(remaining)) builder.suggest(value);
                            }
                            return builder.buildFuture();
                        })
                        .executes(command ->
                        {
                            FabricClientCommandSource source = command.getSource();
                            ClientSettings settings = ClientSettingsHolder.get();
                            Setting live = Settings.find(settings, setting.name());
                            String error = Settings.set(settings, live,
                                StringArgument.getString(command, "value"));
                            if (error != null)
                            {
                                source.sendError(Component.literal(error));
                                return 0;
                            }
                            ClientSettingsHolder.save();
                            String now = live.get();
                            LmpMc.LOGGER.info("LMP MC: set client {} = {}", live.name(), now);
                            ClientLmp.onSettingsChanged();
                            source.sendFeedback(Component.literal(
                                "client " + live.name() + " = " + now));
                            return 1;
                        })));
            }
            LiteralArgumentBuilder<FabricClientCommandSource> server =
                ClientCommands.literal("server").executes(command -> forward("config server"));
            for (Setting setting : Settings.of(new ServerSettings()))
            {
                server.then(ClientCommands.literal(setting.name())
                    .executes(command -> forward("config server " + setting.name()))
                    .then(ClientCommands.argument("value", StringArgument.word())
                        .suggests((command, builder) ->
                        {
                            String remaining = builder.getRemainingLowerCase();
                            for (String value : setting.suggestions())
                            {
                                if (value.startsWith(remaining)) builder.suggest(value);
                            }
                            return builder.buildFuture();
                        })
                        .executes(command -> forward("config server " + setting.name() + " "
                            + StringArgument.getString(command, "value")))));
            }
            dispatcher.register(ClientCommands.literal("config").then(client).then(server));
        });
    }

    private static int forward(String command)
    {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.getConnection() == null) return 0;
        // sendCommand re-enters Fabric's client dispatcher for this same literal.
        // These config commands only take unsigned word arguments.
        minecraft.getConnection().send(new ServerboundChatCommandPacket(command));
        return 1;
    }
}
