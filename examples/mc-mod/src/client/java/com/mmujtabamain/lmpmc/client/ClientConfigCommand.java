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

import java.util.Locale;

/**
 * {@code /lmp-config client [setting] [value]} changes this client's settings at once and saves them to
 * config/lmp-mc/client.json. {@code /lmp-config server ...} is completed locally and forwarded to the server, which
 * enforces the operator permission check.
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
                                                                     ClientCommands
                                                                             .literal("client")
                                                                             .executes(command ->
                                                                                       {
                                                                                           FabricClientCommandSource source = command.getSource();
                                                                                           source.sendFeedback(Component.literal(
                                                                                                   "LMP MC client settings:"));
                                                                                           for (String line : Settings.describe(
                                                                                                   ClientSettingsHolder.get()))
                                                                                           {
                                                                                               source.sendFeedback(
                                                                                                       Component.literal(
                                                                                                               "  " +
                                                                                                               line));
                                                                                           }
                                                                                           return 1;
                                                                                       });
                                                             client.then(ClientCommands.argument(
                                                                                               "setting",
                                                                                               StringArgument.word()
                                                                                       )
                                                                                       .suggests((command, builder) ->
                                                                                                 {
                                                                                                     String remaining = builder.getRemainingLowerCase();
                                                                                                     for (Setting setting : Settings.of(
                                                                                                             ClientSettingsHolder.get()))
                                                                                                     {
                                                                                                         String name = setting.name();
                                                                                                         if (name
                                                                                                                 .toLowerCase(
                                                                                                                         Locale.ROOT)
                                                                                                                 .startsWith(
                                                                                                                         remaining))
                                                                                                         {
                                                                                                             builder.suggest(
                                                                                                                     name);
                                                                                                         }
                                                                                                     }
                                                                                                     return builder.buildFuture();
                                                                                                 })
                                                                                       .executes(command ->
                                                                                                 {
                                                                                                     FabricClientCommandSource source = command.getSource();
                                                                                                     String name = StringArgument.getString(
                                                                                                             command,
                                                                                                             "setting"
                                                                                                     );
                                                                                                     ClientSettings settings = ClientSettingsHolder.get();
                                                                                                     Setting live = Settings.find(
                                                                                                             settings,
                                                                                                             name
                                                                                                     );
                                                                                                     if (live == null)
                                                                                                     {
                                                                                                         source.sendError(
                                                                                                                 Component.literal(
                                                                                                                         "unknown setting " +
                                                                                                                         name));
                                                                                                         return 0;
                                                                                                     }
                                                                                                     source.sendFeedback(
                                                                                                             Component.literal(
                                                                                                                     live.name() +
                                                                                                                     " = " +
                                                                                                                     live.get()
                                                                                                                     +
                                                                                                                     "  (" +
                                                                                                                     live.range() +
                                                                                                                     ")"));
                                                                                                     return 1;
                                                                                                 })
                                                                                       .then(ClientCommands.argument(
                                                                                                                   "value",
                                                                                                                   StringArgument.word()
                                                                                                           )
                                                                                                           .suggests((command, builder) ->
                                                                                                                     {
                                                                                                                         String name = StringArgument.getString(
                                                                                                                                 command,
                                                                                                                                 "setting"
                                                                                                                         );
                                                                                                                         Setting live = Settings.find(
                                                                                                                                 ClientSettingsHolder.get(),
                                                                                                                                 name
                                                                                                                         );
                                                                                                                         if (live ==
                                                                                                                             null)
                                                                                                                             return builder.buildFuture();
                                                                                                                         String remaining = builder.getRemainingLowerCase();
                                                                                                                         for (String value : live.suggestions())
                                                                                                                         {
                                                                                                                             if (value.startsWith(
                                                                                                                                     remaining))
                                                                                                                                 builder.suggest(
                                                                                                                                         value);
                                                                                                                         }
                                                                                                                         return builder.buildFuture();
                                                                                                                     })
                                                                                                           .executes(
                                                                                                                   command ->
                                                                                                                   {
                                                                                                                       FabricClientCommandSource source = command.getSource();
                                                                                                                       String name = StringArgument.getString(
                                                                                                                               command,
                                                                                                                               "setting"
                                                                                                                       );
                                                                                                                       ClientSettings settings = ClientSettingsHolder.get();
                                                                                                                       Setting live = Settings.find(
                                                                                                                               settings,
                                                                                                                               name
                                                                                                                       );
                                                                                                                       if (live ==
                                                                                                                           null)
                                                                                                                       {
                                                                                                                           source.sendError(
                                                                                                                                   Component.literal(
                                                                                                                                           "unknown setting " +
                                                                                                                                           name));
                                                                                                                           return 0;
                                                                                                                       }
                                                                                                                       String error = Settings.set(
                                                                                                                               settings,
                                                                                                                               live,
                                                                                                                               StringArgument.getString(
                                                                                                                                       command,
                                                                                                                                       "value"
                                                                                                                               )
                                                                                                                       );
                                                                                                                       if (error !=
                                                                                                                           null)
                                                                                                                       {
                                                                                                                           source.sendError(
                                                                                                                                   Component.literal(
                                                                                                                                           error));
                                                                                                                           return 0;
                                                                                                                       }
                                                                                                                       ClientSettingsHolder.save();
                                                                                                                       String now = live.get();
                                                                                                                       LmpMc.LOGGER.info(
                                                                                                                               "LMP MC: set client {} = {}",
                                                                                                                               live.name(),
                                                                                                                               now
                                                                                                                       );
                                                                                                                       ClientLmp.onSettingsChanged();
                                                                                                                       source.sendFeedback(
                                                                                                                               Component.literal(
                                                                                                                                       "client " +
                                                                                                                                       live.name() +
                                                                                                                                       " = " +
                                                                                                                                       now));
                                                                                                                       return 1;
                                                                                                                   })));
                                                             LiteralArgumentBuilder<FabricClientCommandSource> server =
                                                                     ClientCommands
                                                                             .literal("server")
                                                                             .executes(command -> forward(
                                                                                     "lmp-config server"));
                                                             server.then(ClientCommands.argument(
                                                                                               "setting",
                                                                                               StringArgument.word()
                                                                                       )
                                                                                       .suggests((command, builder) ->
                                                                                                 {
                                                                                                     String remaining = builder.getRemainingLowerCase();
                                                                                                     for (Setting setting : Settings.of(
                                                                                                             new ServerSettings()))
                                                                                                     {
                                                                                                         String name = setting.name();
                                                                                                         if (name
                                                                                                                 .toLowerCase(
                                                                                                                         Locale.ROOT)
                                                                                                                 .startsWith(
                                                                                                                         remaining))
                                                                                                         {
                                                                                                             builder.suggest(
                                                                                                                     name);
                                                                                                         }
                                                                                                     }
                                                                                                     return builder.buildFuture();
                                                                                                 })
                                                                                       .executes(command -> forward(
                                                                                               "lmp-config server "
                                                                                               +
                                                                                               StringArgument.getString(
                                                                                                       command,
                                                                                                       "setting"
                                                                                               )))
                                                                                       .then(ClientCommands.argument(
                                                                                                                   "value",
                                                                                                                   StringArgument.word()
                                                                                                           )
                                                                                                           .suggests((command, builder) ->
                                                                                                                     {
                                                                                                                         String name = StringArgument.getString(
                                                                                                                                 command,
                                                                                                                                 "setting"
                                                                                                                         );
                                                                                                                         Setting live = Settings.find(
                                                                                                                                 new ServerSettings(),
                                                                                                                                 name
                                                                                                                         );
                                                                                                                         if (live ==
                                                                                                                             null)
                                                                                                                             return builder.buildFuture();
                                                                                                                         String remaining = builder.getRemainingLowerCase();
                                                                                                                         for (String value : live.suggestions())
                                                                                                                         {
                                                                                                                             if (value.startsWith(
                                                                                                                                     remaining))
                                                                                                                                 builder.suggest(
                                                                                                                                         value);
                                                                                                                         }
                                                                                                                         return builder.buildFuture();
                                                                                                                     })
                                                                                                           .executes(
                                                                                                                   command -> forward(
                                                                                                                           "lmp-config server "
                                                                                                                           +
                                                                                                                           StringArgument.getString(
                                                                                                                                   command,
                                                                                                                                   "setting"
                                                                                                                           ) +
                                                                                                                           " "
                                                                                                                           +
                                                                                                                           StringArgument.getString(
                                                                                                                                   command,
                                                                                                                                   "value"
                                                                                                                           )))));
                                                             dispatcher.register(ClientCommands
                                                                                         .literal("lmp-config")
                                                                                         .then(client)
                                                                                         .then(server));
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
