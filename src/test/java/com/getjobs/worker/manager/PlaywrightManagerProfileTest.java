package com.getjobs.worker.manager;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class PlaywrightManagerProfileTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void createsPreferencesWithLocalNetworkAccessBlockedForNewProfile(@TempDir Path tempDir) throws Exception {
        PlaywrightManager.sanitizeProfilePreferences(tempDir);

        Path prefs = tempDir.resolve("Default").resolve("Preferences");
        assertTrue(Files.isRegularFile(prefs));

        JsonNode root = MAPPER.readTree(prefs.toFile());
        JsonNode exceptions = root.path("profile").path("content_settings").path("exceptions");
        assertEquals(2, exceptions.path("local_network_access").path("*,*").path("setting").asInt());
        assertEquals(2, exceptions.path("local_network").path("*,*").path("setting").asInt());
        assertEquals(2, exceptions.path("loopback_network").path("*,*").path("setting").asInt());
    }

    @Test
    void sanitizesCrashExitAndBlocksLocalNetworkWhilePreservingExistingPreferences(@TempDir Path tempDir) throws Exception {
        Path defaultDir = tempDir.resolve("Default");
        Files.createDirectories(defaultDir);
        Path prefs = defaultDir.resolve("Preferences");
        Files.writeString(prefs, """
                {
                  "custom_key": "keep-me",
                  "profile": {
                    "exit_type": "Crashed",
                    "exited_cleanly": false,
                    "content_settings": {
                      "exceptions": {
                        "notifications": {
                          "https://www.zhipin.com:443,*": { "setting": 1 }
                        },
                        "loopback_network": {}
                      }
                    }
                  }
                }
                """);

        PlaywrightManager.sanitizeProfilePreferences(tempDir);

        JsonNode root = MAPPER.readTree(prefs.toFile());
        assertEquals("keep-me", root.path("custom_key").asText());
        assertEquals("Normal", root.path("profile").path("exit_type").asText());
        assertTrue(root.path("profile").path("exited_cleanly").asBoolean());
        JsonNode exceptions = root.path("profile").path("content_settings").path("exceptions");
        assertEquals(1, exceptions.path("notifications").path("https://www.zhipin.com:443,*").path("setting").asInt());
        assertEquals(2, exceptions.path("local_network_access").path("*,*").path("setting").asInt());
        assertEquals(2, exceptions.path("local_network").path("*,*").path("setting").asInt());
        assertEquals(2, exceptions.path("loopback_network").path("*,*").path("setting").asInt());

        // Second invocation should be idempotent (no file rewrite)
        var firstMtime = Files.getLastModifiedTime(prefs);
        Thread.sleep(20);
        PlaywrightManager.sanitizeProfilePreferences(tempDir);
        assertEquals(firstMtime, Files.getLastModifiedTime(prefs));
    }
}
