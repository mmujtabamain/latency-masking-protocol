package com.mmujtabamain.lmpmc.client.config;

import com.mmujtabamain.lmpmc.LmpMc;
import com.mmujtabamain.lmpmc.client.ClientLmp;
import com.mmujtabamain.lmpmc.client.ClientSettingsHolder;
import com.mmujtabamain.lmpmc.config.ClientSettings;
import com.mmujtabamain.lmpmc.config.Settings;
import me.shedaniel.clothconfig2.api.ConfigBuilder;
import me.shedaniel.clothconfig2.api.ConfigCategory;
import me.shedaniel.clothconfig2.api.ConfigEntryBuilder;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * Cloth Config screen for the client settings. The fields mirror the live client model; saving applies each value to
 * the thread-safe model, persists it immediately and updates runtime state.
 */
public final class ModConfig
{
    public boolean lmp = true;
    public boolean showHud = true;
    public boolean showServerHitboxes = false;
    public int sendingDelayMs = 0;
    public int receivingDelayMs = 0;
    public int peerSendingDelayMs = 0;
    public int peerReceivingDelayMs = 0;

    private ModConfig()
    {
    }

    public static ModConfig from(ClientSettings settings)
    {
        ModConfig config = new ModConfig();
        config.lmp = settings.lmp;
        config.showHud = settings.showHud;
        config.showServerHitboxes = settings.showServerHitboxes;
        config.sendingDelayMs = settings.sendingDelayMs;
        config.receivingDelayMs = settings.receivingDelayMs;
        config.peerSendingDelayMs = settings.peerSendingDelayMs;
        config.peerReceivingDelayMs = settings.peerReceivingDelayMs;
        return config;
    }

    private static void apply(String name, String value)
    {
        try
        {
            ClientSettings settings = ClientSettingsHolder.get();
            String error = Settings.set(settings, name, value);
            if (error != null)
            {
                LmpMc.LOGGER.warn("Refused LMP MC client setting {} = {}: {}", name, value, error);
                return;
            }
            ClientSettingsHolder.save();
            ClientLmp.onSettingsChanged();
        }
        catch (Throwable failure)
        {
            LmpMc.LOGGER.warn(
                    "Could not apply LMP MC client setting {}: {}", name,
                    failure.toString()
            );
        }
    }

    public static Screen createScreen(Screen parent)
    {
        ClientSettings settings = ClientSettingsHolder.get();
        ModConfig draft = from(settings);
        ConfigBuilder builder = ConfigBuilder.create()
                                             .setParentScreen(parent)
                                             .setTitle(Component.translatable("text.autoconfig.lmp-mc.title"))
                                             .setSavingRunnable(() ->
                                                                {
                                                                    apply("lmp", Boolean.toString(draft.lmp));
                                                                    apply("showHud", Boolean.toString(draft.showHud));
                                                                    apply(
                                                                            "showServerHitboxes",
                                                                            Boolean.toString(draft.showServerHitboxes)
                                                                    );
                                                                    apply(
                                                                            "sendingDelayMs",
                                                                            Integer.toString(draft.sendingDelayMs)
                                                                    );
                                                                    apply(
                                                                            "receivingDelayMs",
                                                                            Integer.toString(draft.receivingDelayMs)
                                                                    );
                                                                    apply(
                                                                            "peerSendingDelayMs",
                                                                            Integer.toString(draft.peerSendingDelayMs)
                                                                    );
                                                                    apply(
                                                                            "peerReceivingDelayMs",
                                                                            Integer.toString(draft.peerReceivingDelayMs)
                                                                    );
                                                                });
        ConfigCategory category = builder.getOrCreateCategory(
                Component.translatable("text.autoconfig.lmp-mc.title"));
        ConfigEntryBuilder entries = builder.entryBuilder();
        category.addEntry(entries
                                  .startBooleanToggle(
                                          Component.translatable("text.autoconfig.lmp-mc.option.lmp"),
                                          draft.lmp
                                  )
                                  .setDefaultValue(true)
                                  .setTooltip(Component.translatable("text.autoconfig.lmp-mc.option.lmp.@Tooltip"))
                                  .setSaveConsumer(value -> draft.lmp = value)
                                  .build());
        category.addEntry(entries
                                  .startBooleanToggle(
                                          Component.translatable("text.autoconfig.lmp-mc.option.showHud"),
                                          draft.showHud
                                  )
                                  .setDefaultValue(true)
                                  .setTooltip(Component.translatable("text.autoconfig.lmp-mc.option.showHud.@Tooltip"))
                                  .setSaveConsumer(value -> draft.showHud = value)
                                  .build());
        category.addEntry(entries
                                  .startBooleanToggle(
                                          Component.translatable("text.autoconfig.lmp-mc.option.showServerHitboxes"),
                                          draft.showServerHitboxes
                                  )
                                  .setDefaultValue(false)
                                  .setTooltip(Component.translatable(
                                          "text.autoconfig.lmp-mc.option.showServerHitboxes.@Tooltip"))
                                  .setSaveConsumer(value -> draft.showServerHitboxes = value)
                                  .build());
        category.addEntry(entries
                                  .startIntField(
                                          Component.translatable("text.autoconfig.lmp-mc.option.sendingDelayMs"),
                                          draft.sendingDelayMs
                                  )
                                  .setDefaultValue(0)
                                  .setMin(ClientSettings.MIN_DELAY_MS)
                                  .setMax(ClientSettings.MAX_DELAY_MS)
                                  .setTooltip(Component.translatable(
                                          "text.autoconfig.lmp-mc.option.sendingDelayMs.@Tooltip"))
                                  .setSaveConsumer(value -> draft.sendingDelayMs = value)
                                  .build());
        category.addEntry(entries
                                  .startIntField(
                                          Component.translatable("text.autoconfig.lmp-mc.option.receivingDelayMs"),
                                          draft.receivingDelayMs
                                  )
                                  .setDefaultValue(0)
                                  .setMin(ClientSettings.MIN_DELAY_MS)
                                  .setMax(ClientSettings.MAX_DELAY_MS)
                                  .setTooltip(Component.translatable(
                                          "text.autoconfig.lmp-mc.option.receivingDelayMs.@Tooltip"))
                                  .setSaveConsumer(value -> draft.receivingDelayMs = value)
                                  .build());
        category.addEntry(entries
                                  .startIntField(
                                          Component.translatable("text.autoconfig.lmp-mc.option.peerSendingDelayMs"),
                                          draft.peerSendingDelayMs
                                  )
                                  .setDefaultValue(0)
                                  .setMin(ClientSettings.MIN_DELAY_MS)
                                  .setMax(ClientSettings.MAX_DELAY_MS)
                                  .setTooltip(Component.translatable(
                                          "text.autoconfig.lmp-mc.option.peerSendingDelayMs.@Tooltip"))
                                  .setSaveConsumer(value -> draft.peerSendingDelayMs = value)
                                  .build());
        category.addEntry(entries
                                  .startIntField(
                                          Component.translatable("text.autoconfig.lmp-mc.option.peerReceivingDelayMs"),
                                          draft.peerReceivingDelayMs
                                  )
                                  .setDefaultValue(0)
                                  .setMin(ClientSettings.MIN_DELAY_MS)
                                  .setMax(ClientSettings.MAX_DELAY_MS)
                                  .setTooltip(Component.translatable(
                                          "text.autoconfig.lmp-mc.option.peerReceivingDelayMs.@Tooltip"))
                                  .setSaveConsumer(value -> draft.peerReceivingDelayMs = value)
                                  .build());
        return builder.build();
    }
}
