package com.getjobs.worker.manager;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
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
    void repairsMalformedIntermediateNodesAndOverflowingSettingValues(@TempDir Path tempDir) throws Exception {
        Path defaultDir = tempDir.resolve("Default");
        Files.createDirectories(defaultDir);
        Path prefs = defaultDir.resolve("Preferences");
        // 4294967298 == 2L + (1L << 32): intValue() would silently truncate to 2
        Files.writeString(prefs, """
                {
                  "custom_key": "keep-me",
                  "profile": {
                    "content_settings": {
                      "exceptions": {
                        "local_network_access": {
                          "*,*": { "setting": 4294967298 }
                        },
                        "local_network": null,
                        "loopback_network": {
                          "*,*": "corrupted"
                        }
                      }
                    }
                  }
                }
                """);

        assertTrue(ChromiumProfilePreferences.sanitize(tempDir));
        assertNoTempFiles(defaultDir);

        JsonNode root = MAPPER.readTree(prefs.toFile());
        assertEquals("keep-me", root.path("custom_key").asText());
        JsonNode exceptions = root.path("profile").path("content_settings").path("exceptions");
        assertEquals(2, exceptions.path("local_network_access").path("*,*").path("setting").longValue());
        assertEquals(2, exceptions.path("local_network").path("*,*").path("setting").intValue());
        assertEquals(2, exceptions.path("loopback_network").path("*,*").path("setting").intValue());

        assertFalse(ChromiumProfilePreferences.sanitize(tempDir));
    }

    @Test
    void fallsBackToNonAtomicMoveWhenAtomicMoveNotSupported(@TempDir Path tempDir) throws Exception {
        AtomicInteger moveAttempts = new AtomicInteger();
        ChromiumProfilePreferences.FileMover fallbackMover = (source, target, options) -> {
            moveAttempts.incrementAndGet();
            if (Arrays.asList(options).contains(StandardCopyOption.ATOMIC_MOVE)) {
                throw new AtomicMoveNotSupportedException(source.toString(), target.toString(), "unsupported");
            }
            Files.move(source, target, options);
        };

        assertTrue(ChromiumProfilePreferences.sanitize(tempDir, fallbackMover));
        assertEquals(2, moveAttempts.get());

        Path defaultDir = tempDir.resolve("Default");
        Path prefs = defaultDir.resolve("Preferences");
        assertTrue(Files.isRegularFile(prefs));
        assertNoTempFiles(defaultDir);

        JsonNode root = MAPPER.readTree(prefs.toFile());
        JsonNode exceptions = root.path("profile").path("content_settings").path("exceptions");
        assertEquals(2, exceptions.path("local_network_access").path("*,*").path("setting").asInt());
    }

    @Test
    void preservesOriginalPreferencesAndCleansUpTempFileWhenMoveFails(@TempDir Path tempDir) throws Exception {
        Path defaultDir = tempDir.resolve("Default");
        Files.createDirectories(defaultDir);
        Path prefs = defaultDir.resolve("Preferences");
        String originalContent = "{\"profile\":{\"exit_type\":\"Crashed\",\"exited_cleanly\":false}}";
        Files.writeString(prefs, originalContent);

        ChromiumProfilePreferences.FileMover failingMover = (source, target, options) -> {
            throw new IOException("simulated move failure");
        };

        assertFalse(ChromiumProfilePreferences.sanitize(tempDir, failingMover));
        assertEquals(originalContent, Files.readString(prefs));
        assertNoTempFiles(defaultDir);
    }

    @Test
    void skipsNonRegularPreferencesPathWithoutCreatingTempFiles(@TempDir Path tempDir) throws Exception {
        Path defaultDir = tempDir.resolve("Default");
        Path prefsDir = defaultDir.resolve("Preferences");
        Files.createDirectories(prefsDir);

        AtomicInteger moveCalls = new AtomicInteger();
        ChromiumProfilePreferences.FileMover spyMover = (source, target, options) -> {
            moveCalls.incrementAndGet();
            Files.move(source, target, options);
        };

        assertFalse(ChromiumProfilePreferences.sanitize(tempDir, spyMover));
        assertEquals(0, moveCalls.get());
        assertTrue(Files.isDirectory(prefsDir));
        assertNoTempFiles(defaultDir);
    }

    @Test
    void rejectsNullArguments() {
        NullPointerException dirError = assertThrows(NullPointerException.class,
                () -> ChromiumProfilePreferences.sanitize(null));
        assertEquals("userDataDir", dirError.getMessage());

        NullPointerException moverError = assertThrows(NullPointerException.class,
                () -> ChromiumProfilePreferences.sanitize(Path.of("."), null));
        assertEquals("fileMover", moverError.getMessage());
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
