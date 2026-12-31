package com.director.config;

import com.director.export.video.FFmpegLocator;
import com.director.mixin.DirectorMixinPlugin;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.11-E.4: 发布前兼容性、首次配置恢复、可选依赖隔离、FFmpeg 缺失与元数据完整性行为测试。
 */
class Phase211E4ReleaseReadinessTest {

    @TempDir
    Path tempDir;

    @Test
    void corruptedOrEmptyConfigFailsCleanlyWithoutTouchingUserProjects() throws Exception {
        Path userProject = tempDir.resolve("my_project.director");
        Files.writeString(userProject, "USER_PROJECT_DATA", StandardCharsets.UTF_8);

        Path corruptedCfg = tempDir.resolve("director_corrupted.json");
        Files.writeString(corruptedCfg, "{broken json", StandardCharsets.UTF_8);
        assertThrows(Exception.class, () -> DirectorConfig.readConfig(corruptedCfg));

        Path emptyCfg = tempDir.resolve("director_empty.json");
        Files.writeString(emptyCfg, "", StandardCharsets.UTF_8);
        assertThrows(Exception.class, () -> DirectorConfig.readConfig(emptyCfg));

        // Valid minimal config fills all defaults safely
        Path minimalCfg = tempDir.resolve("director_minimal.json");
        Files.writeString(minimalCfg, "{}", StandardCharsets.UTF_8);
        DirectorConfig.ConfigData loaded = DirectorConfig.readConfig(minimalCfg);
        assertNotNull(loaded);
        assertNotNull(loaded.performance);
        assertNotNull(loaded.ui);
        assertNotNull(loaded.debug);
        assertEquals("VIRTUAL", loaded.debug.seasonBackend);
        assertEquals("USER_PROJECT_DATA", Files.readString(userProject, StandardCharsets.UTF_8),
                "Config recovery must never touch user project files");
    }

    @Test
    void missingFfmpegBinaryIsRejectedCleanlyWithoutCrashing() {
        assertFalse(FFmpegLocator.verifyExecutable(null));
        assertFalse(FFmpegLocator.verifyExecutable(""));
        assertFalse(FFmpegLocator.verifyExecutable(tempDir.resolve("nonexistent_ffmpeg_bin").toString()));
    }

    @Test
    void fabricModJsonAndCoreReleaseResourcesAreComplete() throws Exception {
        Path modJsonPath = Path.of("src/main/resources/fabric.mod.json");
        assertTrue(Files.isRegularFile(modJsonPath));
        JsonObject modJson = JsonParser.parseString(Files.readString(modJsonPath, StandardCharsets.UTF_8)).getAsJsonObject();

        assertEquals("director", modJson.get("id").getAsString());
        assertEquals("client", modJson.get("environment").getAsString());
        assertEquals("Apache-2.0", modJson.get("license").getAsString());

        JsonObject depends = modJson.getAsJsonObject("depends");
        assertNotNull(depends);
        assertEquals(">=21", depends.get("java").getAsString());
        assertEquals("~1.21.10", depends.get("minecraft").getAsString());
        assertEquals(">=0.18.4", depends.get("fabricloader").getAsString());
        assertTrue(depends.has("fabric-api"));

        // Verify referenced icon, mixins, fonts, shaders, and EN/ZH lang resources exist
        assertTrue(Files.isRegularFile(Path.of("src/main/resources/" + modJson.get("icon").getAsString())));
        assertTrue(Files.isRegularFile(Path.of("src/main/resources/director.client.mixins.json")));
        assertTrue(Files.isRegularFile(Path.of("src/main/resources/assets/director/fonts/NotoSansSC-Regular.ttf")));
        assertTrue(Files.isRegularFile(Path.of("src/main/resources/assets/director/fonts/director.ttf")));
        assertTrue(Files.isRegularFile(Path.of("src/main/resources/assets/director/shaders/core/camera_dof.fsh")));
        assertTrue(Files.isRegularFile(Path.of("src/main/resources/assets/director/lang/en_us.json")));
        assertTrue(Files.isRegularFile(Path.of("src/main/resources/assets/director/lang/zh_cn.json")));
    }

    @Test
    void optionalSodiumMixinsAreStrictlyGatedWhenSodiumIsAbsent() throws Exception {
        // Use reflection to verify DirectorMixinPlugin's package-private gate matches contract
        var method = DirectorMixinPlugin.class.getDeclaredMethod("shouldApplyMixin", String.class, boolean.class);
        method.setAccessible(true);
        assertEquals(false, method.invoke(null, "com.director.mixin.sodium.SodiumLevelSliceMixin", false),
                "Sodium mixins must NOT apply when Sodium is absent");
        assertEquals(true, method.invoke(null, "com.director.mixin.sodium.SodiumLevelSliceMixin", true),
                "Sodium mixins must apply when Sodium is present");
        assertEquals(true, method.invoke(null, "com.director.mixin.GameRendererMixin", false),
                "Core client mixins must still apply without Sodium");
    }
}
