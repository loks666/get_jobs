package com.getjobs.worker.manager;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.CopyOption;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Objects;

/**
 * 启动前清理持久化 Chromium profile 的 Default/Preferences：
 * 1) 把“上次崩溃退出”标记改回正常，避免弹出“要恢复页面吗？”模态框挂起 CDP；
 * 2) 禁止网页访问本地/回环网络权限，避免 Chromium 142+ 弹出原生权限气泡阻塞 page.close()。
 */
@Slf4j
final class ChromiumProfilePreferences {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    // Chromium 142+ 本地网络 / 回环访问权限（"Access other apps and services on this device"）。
    // 网页探测 127.0.0.1 时会触发原生权限气泡，阻塞 page.close() 并锁死 Playwright 线程；
    // 通过持久化 profile Preferences 默认设为拒绝（2 = BLOCK），不覆盖 Patchright 的 --disable-features。
    private static final List<String> LOCAL_NETWORK_CONTENT_SETTING_KEYS = List.of(
            "local_network_access",
            "local_network",
            "loopback_network"
    );
    private static final String WILDCARD_ORIGIN = "*,*";
    private static final int CONTENT_SETTING_BLOCK = 2;

    @FunctionalInterface
    interface FileMover {
        void move(Path source, Path target, CopyOption... options) throws IOException;
    }

    private ChromiumProfilePreferences() {
    }

    /**
     * 清理指定持久化 profile 目录下的 Default/Preferences。
     *
     * @return 是否实际创建或修改并写回了 Preferences 文件
     */
    static boolean sanitize(Path userDataDir) {
        return sanitize(userDataDir, Files::move);
    }

    static boolean sanitize(Path userDataDir, FileMover fileMover) {
        Objects.requireNonNull(userDataDir, "userDataDir");
        Objects.requireNonNull(fileMover, "fileMover");
        Path preferences = userDataDir.resolve("Default").resolve("Preferences");
        try {
            ObjectNode rootNode = loadOrCreateRoot(preferences);
            if (rootNode == null) {
                return false;
            }

            ObjectNode profileNode = getOrCreateObject(rootNode, "profile");
            String previousExitType = profileNode.path("exit_type").asText("");
            boolean exitStateCleared = clearCrashExitState(profileNode);
            boolean lnaUpdated = ensureLocalNetworkBlocked(profileNode);

            if (!exitStateCleared && !lnaUpdated) {
                return false;
            }

            writeAtomically(preferences, rootNode, fileMover);
            if (exitStateCleared) {
                log.info("已清除浏览器 profile 的崩溃退出标记（原 exit_type={}），避免弹出\"要恢复页面吗？\"", previousExitType);
            }
            if (lnaUpdated) {
                log.info("已在浏览器 profile Preferences 中配置禁止本地/回环网络访问权限，避免弹出原生权限提示框");
            }
            return true;
        } catch (Exception e) {
            log.warn("清理 profile Preferences 失败（不影响启动）: {}", e.getMessage());
            return false;
        }
    }

    private static ObjectNode loadOrCreateRoot(Path preferences) throws IOException {
        if (!Files.exists(preferences, LinkOption.NOFOLLOW_LINKS)) {
            return MAPPER.createObjectNode();
        }
        if (!Files.isRegularFile(preferences)) {
            log.warn("profile Preferences 路径不是普通文件，跳过清理: {}", preferences);
            return null;
        }
        JsonNode root = MAPPER.readTree(preferences.toFile());
        return root instanceof ObjectNode existingRoot ? existingRoot : null;
    }

    private static boolean clearCrashExitState(ObjectNode profileNode) {
        if (!profileNode.has("exit_type") && !profileNode.has("exited_cleanly")) {
            return false;
        }
        String exitType = profileNode.path("exit_type").asText("");
        boolean exitedCleanly = profileNode.path("exited_cleanly").asBoolean(true);
        if ("Normal".equals(exitType) && exitedCleanly) {
            return false;
        }
        profileNode.put("exit_type", "Normal");
        profileNode.put("exited_cleanly", true);
        return true;
    }

    private static boolean ensureLocalNetworkBlocked(ObjectNode profileNode) {
        ObjectNode contentSettings = getOrCreateObject(profileNode, "content_settings");
        ObjectNode exceptions = getOrCreateObject(contentSettings, "exceptions");
        boolean updated = false;
        for (String key : LOCAL_NETWORK_CONTENT_SETTING_KEYS) {
            ObjectNode settingMap = getOrCreateObject(exceptions, key);
            ObjectNode rule = getOrCreateObject(settingMap, WILDCARD_ORIGIN);
            JsonNode setting = rule.get("setting");
            if (setting == null || !setting.isIntegralNumber() || !setting.canConvertToInt()
                    || setting.intValue() != CONTENT_SETTING_BLOCK) {
                rule.put("setting", CONTENT_SETTING_BLOCK);
                updated = true;
            }
        }
        return updated;
    }

    private static ObjectNode getOrCreateObject(ObjectNode parent, String field) {
        JsonNode existing = parent.get(field);
        if (existing instanceof ObjectNode objectNode) {
            return objectNode;
        }
        return parent.putObject(field);
    }

    private static void writeAtomically(Path target, ObjectNode rootNode, FileMover fileMover) throws IOException {
        Path parent = target.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Path temp = Files.createTempFile(parent, target.getFileName().toString() + ".", ".tmp");
        try {
            MAPPER.writeValue(temp.toFile(), rootNode);
            try {
                fileMover.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException ignored) {
                fileMover.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            try {
                Files.deleteIfExists(temp);
            } catch (IOException cleanupError) {
                log.debug("清理临时 Preferences 文件失败: {}", cleanupError.getMessage());
            }
        }
    }
}
