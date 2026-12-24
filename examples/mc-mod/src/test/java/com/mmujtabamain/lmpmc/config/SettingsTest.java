package com.mmujtabamain.lmpmc.config;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SettingsTest
{
    @TempDir
    Path tempDir;

    @Test
    void clientDefaultsFieldsAndBoundsAreExact()
    {
        ClientSettings settings = new ClientSettings();
        assertTrue(settings.lmp);
        assertFalse(settings.showServerHitboxes);
        assertEquals(0, settings.sendingDelayMs);
        assertEquals(0, settings.receivingDelayMs);
        assertEquals(List.of("lmp", "showServerHitboxes", "sendingDelayMs", "receivingDelayMs"),
            Settings.of(settings).stream().map(Setting::name).toList());
        assertEquals("true|false", Settings.find(settings, "lmp").range());
        assertEquals("true|false", Settings.find(settings, "showServerHitboxes").range());
        assertEquals("0..2000", Settings.find(settings, "sendingDelayMs").range());
        assertEquals("0..2000", Settings.find(settings, "receivingDelayMs").range());
        assertEquals(List.of("0", "2000"),
            Settings.find(settings, "sendingDelayMs").suggestions());
    }

    @Test
    void serverDefaultsFieldsAndBoundsAreExact()
    {
        ServerSettings settings = new ServerSettings();
        assertEquals(0, settings.processingDelayMs);
        assertEquals(List.of("processingDelayMs"),
            Settings.of(settings).stream().map(Setting::name).toList());
        assertEquals("0..2000", Settings.find(settings, "processingDelayMs").range());
        assertNull(Settings.find(settings, "relayEnabled"));
    }

    @Test
    void describesValuesAndRanges()
    {
        ClientSettings settings = new ClientSettings();
        assertEquals(List.of(
            "lmp = true  (true|false)",
            "showServerHitboxes = false  (true|false)",
            "sendingDelayMs = 0  (0..2000)",
            "receivingDelayMs = 0  (0..2000)"), Settings.describe(settings));
        assertEquals(List.of("processingDelayMs = 0  (0..2000)"),
            Settings.describe(new ServerSettings()));
    }

    @Test
    void booleanParsingAcceptsWordsNumbersAndCase()
    {
        assertEquals(Boolean.TRUE, Settings.parseBoolean("true"));
        assertEquals(Boolean.TRUE, Settings.parseBoolean("ON"));
        assertEquals(Boolean.TRUE, Settings.parseBoolean("1"));
        assertEquals(Boolean.FALSE, Settings.parseBoolean("false"));
        assertEquals(Boolean.FALSE, Settings.parseBoolean("Off"));
        assertEquals(Boolean.FALSE, Settings.parseBoolean("0"));
        assertNull(Settings.parseBoolean("maybe"));
        assertNull(Settings.parseBoolean(null));
    }

    @Test
    void setsEveryClientAndServerSettingCaseInsensitively()
    {
        ClientSettings client = new ClientSettings();
        assertNull(Settings.set(client, "LMP", "off"));
        assertNull(Settings.set(client, "SHOWSERVERHITBOXES", "on"));
        assertNull(Settings.set(client, "SENDINGDELAYMS", "250"));
        assertNull(Settings.set(client, "receivingDelayMs", "2000"));
        assertFalse(client.lmp);
        assertTrue(client.showServerHitboxes);
        assertEquals(250, client.sendingDelayMs);
        assertEquals(2000, client.receivingDelayMs);

        ServerSettings server = new ServerSettings();
        assertNull(Settings.set(server, "processingDelayMs", "750"));
        assertEquals(750, server.processingDelayMs);
    }

    @Test
    void refusesBadValuesAndLeavesSettingsAlone()
    {
        ClientSettings client = new ClientSettings();
        assertEquals("sendingDelayMs must be within 0..2000",
            Settings.set(client, Settings.find(client, "sendingDelayMs"), "2001"));
        assertEquals("sendingDelayMs must be within 0..2000",
            Settings.set(client, Settings.find(client, "sendingDelayMs"), "-1"));
        assertEquals("sendingDelayMs takes a whole number, 0..2000",
            Settings.set(client, Settings.find(client, "sendingDelayMs"), "fast"));
        assertEquals("lmp takes true or false (on/off)",
            Settings.set(client, Settings.find(client, "lmp"), "maybe"));
        assertEquals("unknown setting nope", Settings.set(client, "nope", "1"));
        assertEquals(0, client.sendingDelayMs);
        assertTrue(client.lmp);
        assertNull(Settings.find(client, "nonexistent"));

        ServerSettings server = new ServerSettings();
        assertEquals("processingDelayMs must be within 0..2000",
            Settings.set(server, "processingDelayMs", "9001"));
        assertEquals(0, server.processingDelayMs);
    }

    @Test
    void persistenceRoundTripsAndUsesNewPaths()
    {
        Path clientFile = ConfigPaths.clientFile(tempDir);
        Path serverFile = ConfigPaths.serverFile(tempDir);
        assertEquals(tempDir.resolve("lmp-mc").resolve("client.json"), clientFile);
        assertEquals(tempDir.resolve("lmp-mc").resolve("server.json"), serverFile);

        ClientSettings client = new ClientSettings();
        client.setLmp(false);
        client.setShowServerHitboxes(true);
        client.setSendingDelayMs(125);
        client.setReceivingDelayMs(850);
        assertTrue(SettingsStore.saveClient(clientFile, client));
        ClientSettings loadedClient = SettingsStore.loadClient(clientFile);
        assertFalse(loadedClient.lmp);
        assertTrue(loadedClient.showServerHitboxes);
        assertEquals(125, loadedClient.sendingDelayMs);
        assertEquals(850, loadedClient.receivingDelayMs);

        ServerSettings server = new ServerSettings();
        server.setProcessingDelayMs(400);
        assertTrue(SettingsStore.saveServer(serverFile, server));
        ServerSettings loadedServer = SettingsStore.loadServer(serverFile);
        assertEquals(400, loadedServer.processingDelayMs);
    }

    @Test
    void missingMalformedAndOutOfRangeFilesFallBackOrClampSafely() throws Exception
    {
        Path clientFile = ConfigPaths.clientFile(tempDir);
        ClientSettings missing = SettingsStore.loadClient(clientFile);
        assertTrue(missing.lmp);
        assertFalse(missing.showServerHitboxes);
        assertEquals(0, missing.sendingDelayMs);
        assertEquals(0, missing.receivingDelayMs);

        Files.createDirectories(clientFile.getParent());
        Files.writeString(clientFile, "{ not valid json", StandardCharsets.UTF_8);
        ClientSettings malformed = SettingsStore.loadClient(clientFile);
        assertTrue(malformed.lmp);
        assertEquals(0, malformed.sendingDelayMs);

        Files.writeString(clientFile,
            "{\"lmp\":\"off\",\"showServerHitboxes\":\"yes\",\"sendingDelayMs\":99999,"
                + "\"receivingDelayMs\":-50,\"exampleToggle\":true}",
            StandardCharsets.UTF_8);
        ClientSettings clamped = SettingsStore.loadClient(clientFile);
        assertFalse(clamped.lmp);
        assertFalse(clamped.showServerHitboxes, "invalid bool falls back to default");
        assertEquals(2000, clamped.sendingDelayMs);
        assertEquals(0, clamped.receivingDelayMs);
        assertNull(Settings.find(clamped, "exampleToggle"));

        Path serverFile = ConfigPaths.serverFile(tempDir);
        Files.createDirectories(serverFile.getParent());
        Files.writeString(serverFile, "{\"processingDelayMs\": 123456}", StandardCharsets.UTF_8);
        ServerSettings clampedServer = SettingsStore.loadServer(serverFile);
        assertEquals(2000, clampedServer.processingDelayMs);
        Files.writeString(serverFile, "[]", StandardCharsets.UTF_8);
        assertEquals(0, SettingsStore.loadServer(serverFile).processingDelayMs);
    }

    @Test
    void modelsLoadAndWorkWithoutClothOrFzzyClasses()
    {
        assertNotNull(new ClientSettings().settings());
        assertNotNull(new ServerSettings().settings());
        // The pure models must not require optional Cloth Config / Fzzy Config at runtime.
        boolean fzzyMissing;
        try
        {
            Class.forName("me.fzzyhmstrs.fzzy_config.api.ConfigApiJava");
            fzzyMissing = false;
        }
        catch (ClassNotFoundException expected)
        {
            fzzyMissing = true;
        }
        assertTrue(fzzyMissing, "Fzzy Config must not be on the runtime classpath");
    }
}
