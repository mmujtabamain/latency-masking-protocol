package com.mmujtabamain.lmpmc.config;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.*;

/** The agreed config surface and its labels; reads sources because the screen needs Minecraft. */
class ConfigSurfaceTest
{
    private static String source(String relative) throws Exception
    {
        return Files.readString(Path.of(relative));
    }

    @Test
    void onlyTheAgreedSettingsExist()
    {
        assertEquals(
                List.of(
                        "lmp", "showHud", "showServerHitboxes", "sendingDelayMs",
                        "receivingDelayMs", "peerSendingDelayMs", "peerReceivingDelayMs"
                ),
                Settings.of(new ClientSettings()).stream().map(Setting::name).toList()
        );
        assertEquals(
                List.of("processingDelayMs"),
                Settings.of(new ServerSettings()).stream().map(Setting::name).toList()
        );
    }

    @Test
    void templateExampleToggleIsGoneAndEverySettingHasLabelAndTooltip() throws Exception
    {
        String modConfig = source(
                "src/client/java/com/mmujtabamain/lmpmc/client/config/ModConfig.java");
        assertFalse(modConfig.contains("exampleToggle"));
        for (String name : List.of(
                "lmp", "showHud", "showServerHitboxes", "sendingDelayMs",
                "receivingDelayMs", "peerSendingDelayMs", "peerReceivingDelayMs"
        ))
        {
            assertTrue(
                    modConfig.contains("public boolean " + name)
                    || modConfig.contains("public int " + name), name + " missing from ModConfig"
            );
        }

        String json = source("src/main/resources/assets/lmp-mc/lang/en_us.json");
        assertFalse(json.contains("exampleToggle"));
        JsonObject lang = JsonParser.parseString(json).getAsJsonObject();
        TreeSet<String> expected = new TreeSet<>(List.of("text.autoconfig.lmp-mc.title"));
        for (String name : List.of(
                "lmp", "showHud", "showServerHitboxes", "sendingDelayMs",
                "receivingDelayMs", "peerSendingDelayMs", "peerReceivingDelayMs"
        ))
        {
            expected.add("text.autoconfig.lmp-mc.option." + name);
            expected.add("text.autoconfig.lmp-mc.option." + name + ".@Tooltip");
        }
        assertEquals(expected, new TreeSet<>(lang.keySet()));
    }

    @Test
    void configCommandsUseLmpConfigRootAndDocumentGameAndPeerDelays() throws Exception
    {
        String clientCommand = source(
                "src/client/java/com/mmujtabamain/lmpmc/client/ClientConfigCommand.java");
        String serverCommand = source(
                "src/main/java/com/mmujtabamain/lmpmc/server/ConfigCommand.java");
        assertTrue(clientCommand.replaceAll("\\s+", "").contains("ClientCommands.literal(\"lmp-config\")"));
        assertTrue(serverCommand.replaceAll("\\s+", "").contains("Commands.literal(\"lmp-config\")"));
        assertFalse(clientCommand.contains("\"/config\""));
        assertFalse(serverCommand.contains("\"/config\""));

        String readme = source("README.md");
        assertTrue(readme.contains("/lmp-config client [setting] [value]"));
        assertTrue(readme.contains("/lmp-config server [setting] [value]"));
        assertTrue(readme.contains("peerSendingDelayMs"));
        assertTrue(readme.contains("peerReceivingDelayMs"));
        assertTrue(readme.contains("showHud"));
        assertTrue(readme.contains("processingDelayMs"));
        assertFalse(readme.contains("`/config"));
    }

    @Test
    void noForbiddenDependenciesAreReferencedByTheMod() throws Exception
    {
        String build = source("build.gradle");
        assertFalse(build.contains("fzzy"));
        assertFalse(build.contains("kotlin"));
        // Cloth Config and Mod Menu must stay optional compile-only dependencies.
        assertTrue(build.contains("compileOnly \"me.shedaniel.cloth:cloth-config-fabric:"));
        assertTrue(build.contains("compileOnly \"com.terraformersmc:modmenu:"));
        String serverConfig = source(
                "src/main/java/com/mmujtabamain/lmpmc/config/ServerSettings.java");
        assertFalse(serverConfig.contains("relayEnabled"));
        assertFalse(serverConfig.contains("enum Mode"));
    }
}
