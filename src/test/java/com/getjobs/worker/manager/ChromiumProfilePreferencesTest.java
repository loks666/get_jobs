package com.getjobs.worker.manager;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class ChromiumProfilePreferencesTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    void createsPreferencesWithLocalNetworkAccessBlockedForNewProfile(@TempDir Path tempDir) throws Exception {
        assertTrue(ChromiumProfilePreferences.sanitize(tempDir));

        Path defaultDir = tempDir.resolve("Default");
        Path prefs = defaultDir.resolve("Preferences");
        assertTrue(Files.isRegularFile(prefs));
        assertNoTempFiles(defaultDir);

        JsonNode root = MAPPER.readTree(prefs.toFile());
        JsonNode exceptions = root.path("profile").path("content_settings").path("exceptions");
        assertEquals(2, exceptions.path("local_network_access").path("*,*").path("setting").asInt());
        assertEquals(2, exceptions.path("local_network").path("*,*").path("setting").asInt());
        assertEquals(2, exceptions.path("loopback_network").path("*,*").path("setting").asInt());

        // Second invocation is deterministically idempotent
        assertFalse(ChromiumProfilePreferences.sanitize(tempDir));
        assertNoTempFiles(defaultDir);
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
                        "local_network": {
                          "*,*": { "setting": 1, "last_modified": "1337" }
                        },
                        "loopback_network": {}
                      }
                    }
                  }
                }
                """);

        assertTrue(ChromiumProfilePreferences.sanitize(tempDir));
        assertNoTempFiles(defaultDir);

        JsonNode root = MAPPER.readTree(prefs.toFile());
        assertEquals("keep-me", root.path("custom_key").asText());
        assertEquals("Normal", root.path("profile").path("exit_type").asText());
        assertTrue(root.path("profile").path("exited_cleanly").asBoolean());
        JsonNode exceptions = root.path("profile").path("content_settings").path("exceptions");
        assertEquals(1, exceptions.path("notifications").path("https://www.zhipin.com:443,*").path("setting").asInt());
        assertEquals(2, exceptions.path("local_network_access").path("*,*").path("setting").asInt());
        assertEquals(2, exceptions.path("local_network").path("*,*").path("setting").asInt());
        assertEquals("1337", exceptions.path("local_network").path("*,*").path("last_modified").asText());
        assertEquals(2, exceptions.path("loopback_network").path("*,*").path("setting").asInt());

        // Second invocation returns false (no rewrite)
        assertFalse(ChromiumProfilePreferences.sanitize(tempDir));
        assertNoTempFiles(defaultDir);
    }

    @Test
    void skipsNonObjectAndMalformedPreferencesWithoutOverwriting(@TempDir Path tempDir) throws Exception {
        Path defaultDir = tempDir.resolve("Default");
        Files.createDirectories(defaultDir);
        Path prefs = defaultDir.resolve("Preferences");

        Files.writeString(prefs, "[]");
        assertFalse(ChromiumProfilePreferences.sanitize(tempDir));
        assertEquals("[]", Files.readString(prefs));
        assertNoTempFiles(defaultDir);

        Files.writeString(prefs, "{malformed");
        assertFalse(ChromiumProfilePreferences.sanitize(tempDir));
        assertEquals("{malformed", Files.readString(prefs));
        assertNoTempFiles(defaultDir);
    }

    @Test
    void cleansUpTempFileWhenAtomicMoveFails(@TempDir Path tempDir) throws Exception {
        Path defaultDir = tempDir.resolve("Default");
        Path prefsDir = defaultDir.resolve("Preferences");
        Files.createDirectories(prefsDir);
        Files.writeString(prefsDir.resolve("keep"), "non-empty");

        assertFalse(ChromiumProfilePreferences.sanitize(tempDir));
        assertTrue(Files.isDirectory(prefsDir));
        assertNoTempFiles(defaultDir);
    }

    @Test
    void rejectsNullUserDataDir() {
        NullPointerException error = assertThrows(NullPointerException.class,
                () -> ChromiumProfilePreferences.sanitize(null));
        assertEquals("userDataDir", error.getMessage());
    }

    private static void assertNoTempFiles(Path dir) throws Exception {
        try (Stream<Path> entries = Files.list(dir)) {
            List<Path> tmpFiles = entries
                    .filter(path -> path.getFileName().toString().endsWith(".tmp"))
                    .toList();
            assertTrue(tmpFiles.isEmpty(), "Expected no leftover .tmp files, found: " + tmpFiles);
        }
    }
}
