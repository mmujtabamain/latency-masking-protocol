package com.mmujtabamain.lmpmc.server;

import com.mmujtabamain.lmpmc.LmpMc;
import com.mmujtabamain.lmpmc.config.ServerSettings;
import com.mmujtabamain.lmpmc.config.Setting;
import com.mmujtabamain.lmpmc.config.Settings;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.commands.CommandPermissionLevels;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.StringArgument;
import net.minecraft.commands.suggestions.SuggestionProviders;
import net.minecraft.network.chat.Component;

import java.util.Locale;

/**
 * {@code /lmp-config server [setting] [value]}: reads or changes a server setting at once, for operators/gamemasters
 * and the console. Changes are saved atomically and applied live.
 */
public final class ConfigCommand
{
    private ConfigCommand()
    {
    }

    public static void registerServer()
    {
        CommandRegistrationCallback.EVENT.register((dispatcher, buildContext, selection) ->
                                                   {
                                                       LiteralArgumentBuilder<CommandSourceStack> serverCommand = Commands
                                                               .literal("server")
                                                               .requires(Commands.hasPermission(CommandPermissionLevels.LEVEL_GAMEMASTERS))
                                                               .executes(command ->
                                                                         {
                                                                             CommandSourceStack source = command.getSource();
                                                                             source.sendSuccess(
                                                                                     () -> Component.literal(
                                                                                             "LMP MC server settings:"),
                                                                                     false
                                                                             );
                                                                             for (String line : Settings.describe(
                                                                                     ServerSettingsHolder.get()))
                                                                             {
                                                                                 source.sendSuccess(
                                                                                         () -> Component.literal(
                                                                                                 "  " + line), false
                                                                                 );
                                                                             }
                                                                             return 1;
                                                                         });
                                                       serverCommand.then(Commands.argument(
                                                                                          "setting",
                                                                                          StringArgument.word()
                                                                                  )
                                                                                  .suggests(SuggestionProviders.serverOnly(
                                                                                          (server, command, builder) ->
                                                                                          {
                                                                                              String remaining = builder.getRemainingLowerCase();
                                                                                              for (Setting setting : Settings.of(
                                                                                                      ServerSettingsHolder.get()))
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
                                                                                          }))
                                                                                  .executes(command ->
                                                                                            {
                                                                                                CommandSourceStack source = command.getSource();
                                                                                                String name = StringArgument.getString(
                                                                                                        command,
                                                                                                        "setting"
                                                                                                );
                                                                                                Setting live = Settings.find(
                                                                                                        ServerSettingsHolder.get(),
                                                                                                        name
                                                                                                );
                                                                                                if (live == null)
                                                                                                {
                                                                                                    source.sendFailure(
                                                                                                            Component.literal(
                                                                                                                    "unknown setting " +
                                                                                                                    name));
                                                                                                    return 0;
                                                                                                }
                                                                                                String value = live.get();
                                                                                                source.sendSuccess(
                                                                                                        () -> Component.literal(
                                                                                                                live.name() +
                                                                                                                " = " +
                                                                                                                value
                                                                                                                +
                                                                                                                "  (" +
                                                                                                                live.range() +
                                                                                                                ")"),
                                                                                                        false
                                                                                                );
                                                                                                return 1;
                                                                                            })
                                                                                  .then(Commands.argument(
                                                                                                        "value",
                                                                                                        StringArgument.word()
                                                                                                )
                                                                                                .suggests(
                                                                                                        SuggestionProviders.serverOnly(
                                                                                                                (server, command, builder) ->
                                                                                                                {
                                                                                                                    String name = StringArgument.getString(
                                                                                                                            command,
                                                                                                                            "setting"
                                                                                                                    );
                                                                                                                    Setting live = Settings.find(
                                                                                                                            ServerSettingsHolder.get(),
                                                                                                                            name
                                                                                                                    );
                                                                                                                    if (live ==
                                                                                                                        null)
                                                                                                                        return builder.buildFuture();
                                                                                                                    String remaining = builder.getRemainingLowerCase();
                                                                                                                    for (String suggestion : live.suggestions())
                                                                                                                    {
                                                                                                                        if (suggestion.startsWith(
                                                                                                                                remaining))
                                                                                                                            builder.suggest(
                                                                                                                                    suggestion);
                                                                                                                    }
                                                                                                                    return builder.buildFuture();
                                                                                                                }))
                                                                                                .executes(command ->
                                                                                                          {
                                                                                                              CommandSourceStack source = command.getSource();
                                                                                                              String name = StringArgument.getString(
                                                                                                                      command,
                                                                                                                      "setting"
                                                                                                              );
                                                                                                              ServerSettings settings = ServerSettingsHolder.get();
                                                                                                              Setting live = Settings.find(
                                                                                                                      settings,
                                                                                                                      name
                                                                                                              );
                                                                                                              if (live ==
                                                                                                                  null)
                                                                                                              {
                                                                                                                  source.sendFailure(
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
                                                                                                                  source.sendFailure(
                                                                                                                          Component.literal(
                                                                                                                                  error));
                                                                                                                  return 0;
                                                                                                              }
                                                                                                              ServerSettingsHolder.save();
                                                                                                              String now = live.get();
                                                                                                              LmpMc.LOGGER.info(
                                                                                                                      "LMP MC: {} set server {} = {}",
                                                                                                                      source.getTextName(),
                                                                                                                      live.name(),
                                                                                                                      now
                                                                                                              );
                                                                                                              ServerLmp.onSettingChanged(
                                                                                                                      live.name());
                                                                                                              source.sendSuccess(
                                                                                                                      () -> Component.literal(
                                                                                                                              "server " +
                                                                                                                              live.name() +
                                                                                                                              " = " +
                                                                                                                              now),
                                                                                                                      true
                                                                                                              );
                                                                                                              return 1;
                                                                                                          })));
                                                       dispatcher.register(Commands
                                                                                   .literal("lmp-config")
                                                                                   .then(serverCommand));
                                                   });
    }
}
