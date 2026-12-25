package com.mmujtabamain.lmpmc.config;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SettingsTest
{
    @TempDir
    Path tempDir;

    @Test
    void clientDefaultsFieldsAndBoundsAreExact()
    {
        ClientSettings settings = new ClientSettings();
        assertTrue(settings.lmp);
        assertTrue(settings.showHud);
        assertFalse(settings.showServerHitboxes);
        assertEquals(0, settings.sendingDelayMs);
        assertEquals(0, settings.receivingDelayMs);
        assertEquals(0, settings.peerSendingDelayMs);
        assertEquals(0, settings.peerReceivingDelayMs);
        assertEquals(
                List.of(
                        "lmp", "showHud", "showServerHitboxes", "sendingDelayMs",
                        "receivingDelayMs", "peerSendingDelayMs", "peerReceivingDelayMs"
                ),
                Settings.of(settings).stream().map(Setting::name).toList()
        );
        assertEquals("true|false", Settings.find(settings, "lmp").range());
        assertEquals("true|false", Settings.find(settings, "showHud").range());
        assertEquals("true|false", Settings.find(settings, "showServerHitboxes").range());
        assertEquals("0..2000", Settings.find(settings, "sendingDelayMs").range());
        assertEquals("0..2000", Settings.find(settings, "receivingDelayMs").range());
        assertEquals("0..2000", Settings.find(settings, "peerSendingDelayMs").range());
        assertEquals("0..2000", Settings.find(settings, "peerReceivingDelayMs").range());
        assertEquals(
                List.of("true", "false", "on", "off"),
                Settings.find(settings, "lmp").suggestions()
        );
        assertEquals(
                List.of("0", "50", "100", "250", "500", "1000", "2000"),
                Settings.find(settings, "sendingDelayMs").suggestions()
        );
        assertEquals(
                List.of("0", "50", "100", "250", "500", "1000", "2000"),
                Settings.find(settings, "peerSendingDelayMs").suggestions()
        );
    }

    @Test
    void serverDefaultsFieldsAndBoundsAreExact()
    {
        ServerSettings settings = new ServerSettings();
        assertEquals(0, settings.processingDelayMs);
        assertEquals(
                List.of("processingDelayMs"),
                Settings.of(settings).stream().map(Setting::name).toList()
        );
        assertEquals("0..2000", Settings.find(settings, "processingDelayMs").range());
        assertNull(Settings.find(settings, "relayEnabled"));
    }

    @Test
    void describesValuesAndRanges()
    {
        ClientSettings settings = new ClientSettings();
        assertEquals(
                List.of(
                        "lmp = true  (true|false)",
                        "showHud = true  (true|false)",
                        "showServerHitboxes = false  (true|false)",
                        "sendingDelayMs = 0  (0..2000)",
                        "receivingDelayMs = 0  (0..2000)",
                        "peerSendingDelayMs = 0  (0..2000)",
                        "peerReceivingDelayMs = 0  (0..2000)"
                ), Settings.describe(settings)
        );
        assertEquals(
                List.of("processingDelayMs = 0  (0..2000)"),
                Settings.describe(new ServerSettings())
        );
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
        assertNull(Settings.set(client, "SHOWHUD", "off"));
        assertNull(Settings.set(client, "SHOWSERVERHITBOXES", "on"));
        assertNull(Settings.set(client, "SENDINGDELAYMS", "250"));
        assertNull(Settings.set(client, "receivingDelayMs", "2000"));
        assertNull(Settings.set(client, "PEERSENDINGDELAYMS", "300"));
        assertNull(Settings.set(client, "peerReceivingDelayMs", "2000"));
        assertFalse(client.lmp);
        assertFalse(client.showHud);
        assertTrue(client.showServerHitboxes);
        assertEquals(250, client.sendingDelayMs);
        assertEquals(2000, client.receivingDelayMs);
        assertEquals(300, client.peerSendingDelayMs);
        assertEquals(2000, client.peerReceivingDelayMs);

        ServerSettings server = new ServerSettings();
        assertNull(Settings.set(server, "processingDelayMs", "750"));
        assertEquals(750, server.processingDelayMs);
    }

    @Test
    void refusesBadValuesAndLeavesSettingsAlone()
    {
        ClientSettings client = new ClientSettings();
        assertEquals(
                "sendingDelayMs must be within 0..2000",
                Settings.set(client, Settings.find(client, "sendingDelayMs"), "2001")
        );
        assertEquals(
                "sendingDelayMs must be within 0..2000",
                Settings.set(client, Settings.find(client, "sendingDelayMs"), "-1")
        );
        assertEquals(
                "sendingDelayMs takes a whole number, 0..2000",
                Settings.set(client, Settings.find(client, "sendingDelayMs"), "fast")
        );
        assertEquals(
                "peerSendingDelayMs must be within 0..2000",
                Settings.set(client, Settings.find(client, "peerSendingDelayMs"), "2001")
        );
        assertEquals(
                "peerReceivingDelayMs takes a whole number, 0..2000",
                Settings.set(client, Settings.find(client, "peerReceivingDelayMs"), "fast")
        );
        assertEquals(
                "lmp takes true or false (on/off)",
                Settings.set(client, Settings.find(client, "lmp"), "maybe")
        );
        assertEquals("unknown setting nope", Settings.set(client, "nope", "1"));
        assertEquals(0, client.sendingDelayMs);
        assertEquals(0, client.peerSendingDelayMs);
        assertEquals(0, client.peerReceivingDelayMs);
        assertTrue(client.lmp);
        assertNull(Settings.find(client, "nonexistent"));

        ServerSettings server = new ServerSettings();
        assertEquals(
                "processingDelayMs must be within 0..2000",
                Settings.set(server, "processingDelayMs", "9001")
        );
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
        client.setShowHud(false);
        client.setShowServerHitboxes(true);
        client.setSendingDelayMs(125);
        client.setReceivingDelayMs(850);
        client.setPeerSendingDelayMs(325);
        client.setPeerReceivingDelayMs(675);
        assertTrue(SettingsStore.saveClient(clientFile, client));
        ClientSettings loadedClient = SettingsStore.loadClient(clientFile);
        assertFalse(loadedClient.lmp);
        assertFalse(loadedClient.showHud);
        assertTrue(loadedClient.showServerHitboxes);
        assertEquals(125, loadedClient.sendingDelayMs);
        assertEquals(850, loadedClient.receivingDelayMs);
        assertEquals(325, loadedClient.peerSendingDelayMs);
        assertEquals(675, loadedClient.peerReceivingDelayMs);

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
        assertTrue(missing.showHud);
        assertFalse(missing.showServerHitboxes);
        assertEquals(0, missing.sendingDelayMs);
        assertEquals(0, missing.receivingDelayMs);
        assertEquals(0, missing.peerSendingDelayMs);
        assertEquals(0, missing.peerReceivingDelayMs);

        Files.createDirectories(clientFile.getParent());
        Files.writeString(clientFile, "{ not valid json", StandardCharsets.UTF_8);
        ClientSettings malformed = SettingsStore.loadClient(clientFile);
        assertTrue(malformed.lmp);
        assertEquals(0, malformed.sendingDelayMs);

        Files.writeString(
                clientFile,
                "{\"lmp\":\"off\",\"showHud\":\"off\",\"showServerHitboxes\":\"yes\","
                + "\"sendingDelayMs\":99999,"
                + "\"receivingDelayMs\":-50,\"peerSendingDelayMs\":99999,"
                + "\"peerReceivingDelayMs\":-50,\"exampleToggle\":true}",
                StandardCharsets.UTF_8
        );
        ClientSettings clamped = SettingsStore.loadClient(clientFile);
        assertFalse(clamped.lmp);
        assertFalse(clamped.showHud);
        assertFalse(clamped.showServerHitboxes, "invalid bool falls back to default");
        assertEquals(2000, clamped.sendingDelayMs);
        assertEquals(0, clamped.receivingDelayMs);
        assertEquals(2000, clamped.peerSendingDelayMs);
        assertEquals(0, clamped.peerReceivingDelayMs);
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
    void legacyClientFileWithoutPeerDelaysUsesZeroPeerDefaults() throws Exception
    {
        Path clientFile = ConfigPaths.clientFile(tempDir);
        Files.createDirectories(clientFile.getParent());
        Files.writeString(
                clientFile,
                "{\"lmp\":false,\"showServerHitboxes\":true,\"sendingDelayMs\":250,"
                + "\"receivingDelayMs\":500}",
                StandardCharsets.UTF_8
        );
        ClientSettings legacy = SettingsStore.loadClient(clientFile);
        assertFalse(legacy.lmp);
        assertTrue(legacy.showHud);
        assertTrue(legacy.showServerHitboxes);
        assertEquals(250, legacy.sendingDelayMs);
        assertEquals(500, legacy.receivingDelayMs);
        assertEquals(0, legacy.peerSendingDelayMs);
        assertEquals(0, legacy.peerReceivingDelayMs);
        assertTrue(SettingsStore.saveClient(clientFile, legacy));
        String saved = Files.readString(clientFile, StandardCharsets.UTF_8);
        assertTrue(saved.contains("\"showHud\": true"));
        assertTrue(saved.contains("\"peerSendingDelayMs\": 0"));
        assertTrue(saved.contains("\"peerReceivingDelayMs\": 0"));
    }

    @Test
    void settersClampAndResetRestoresAllDefaults()
    {
        ClientSettings client = new ClientSettings();
        client.setShowHud(false);
        client.setSendingDelayMs(500);
        client.setReceivingDelayMs(600);
        client.setPeerSendingDelayMs(-25);
        client.setPeerReceivingDelayMs(5000);
        assertEquals(0, client.peerSendingDelayMs);
        assertEquals(2000, client.peerReceivingDelayMs);
        client.resetDefaults();
        assertEquals(0, client.sendingDelayMs);
        assertEquals(0, client.receivingDelayMs);
        assertEquals(0, client.peerSendingDelayMs);
        assertEquals(0, client.peerReceivingDelayMs);
        assertTrue(client.lmp);
        assertTrue(client.showHud);
        assertFalse(client.showServerHitboxes);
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
