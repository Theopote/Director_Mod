package com.director.client.camera;

import com.director.client.DirectorClient;
import com.director.export.video.VideoExportManager;
import com.director.persistence.WorldJsonFile;
import com.director.timeline.model.camera.path.RecordedPathClip;
import net.minecraft.util.WorldSavePath;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.text.Text;
import net.minecraft.util.math.Vec3d;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;

/** One session on the client thread. Never moves the player or changes HUD options. */
public final class PlayerCameraRecorder {
    private PlayerCameraRecorder() {}
    private static final ArrayList<RecordedPathClip.Frame> frames = new ArrayList<>();
    private static ClientWorld world;
    private static Path destination;
    private static long countdownEnd, first;
    private static boolean requested;
    private static Text key;
    private static Path cachedPath;
    private static RecordedPathClip latest;

    public static void request() { requested = true; }

    private static Path file(MinecraftClient client) {
        if (client.getServer() == null || client.world == null) return null;
        var path = client.getServer().getSavePath(WorldSavePath.ROOT).toAbsolutePath().normalize();
        var id = client.world.getRegistryKey().getValue().toString();
        return path.resolve("director").resolve("take-" + java.util.UUID.nameUUIDFromBytes(
                id.getBytes(java.nio.charset.StandardCharsets.UTF_8)) + ".json");
    }

    public static RecordedPathClip load(String name, float start) {
        var path = file(MinecraftClient.getInstance());
        if (path == null) return null;
        try {
            if (!path.equals(cachedPath)) {
                if (!Files.isRegularFile(path)) return null;
                var data = com.google.gson.JsonParser.parseString(WorldJsonFile.read(path)).getAsString();
                latest = RecordedPathClip.decode(name, 0, data);
                cachedPath = path;
            }
            var take = latest.copy();
            take.setName(name);
            take.offsetTime(start);
            return take;
        } catch (Exception ex) {
            org.slf4j.LoggerFactory.getLogger(PlayerCameraRecorder.class).warn("Cannot load take", ex);
            return null;
        }
    }

    public static void capture(Vec3d pos, float yaw, float pitch, float fov) {
        if (world == null || frames.size() >= RecordedPathClip.LIMIT) return;
        var client = MinecraftClient.getInstance();
        if (world != client.world || client.currentScreen != null || !client.isWindowFocused()
                || !CameraRenderOverride.get().isPlayerOwner() || client.getCameraEntity() != client.player
                || !Float.isFinite(yaw) || !Float.isFinite(pitch) || !Double.isFinite(pos.lengthSquared())
                || !(fov > 0 && fov < 180)) return;
        long now = System.nanoTime();
        if (now < countdownEnd) return;
        if (frames.isEmpty()) first = now;
        float elapsed = (now - first) / 1_000_000_000f;
        if (!frames.isEmpty() && elapsed <= frames.getLast().seconds()) return;
        frames.add(new RecordedPathClip.Frame(elapsed, pos, yaw, pitch, fov));
    }

    private static void message(MinecraftClient client, String id, Object... args) {
        if (client.inGameHud != null) client.inGameHud.setOverlayMessage(
                Text.translatable("gui.director.take." + id, args), false);
    }

    public static void tick(MinecraftClient client, boolean pressed, Text shortcut) {
        boolean menu = requested;
        requested = false;
        if (world == null && !pressed && !menu) return;
        if (menu) {
            if (!(client.currentScreen instanceof com.director.ui.DirectorScreen screen)) return;
            if (client.getServer() == null || VideoExportManager.getInstance().isExporting()) {
                message(client, "unavailable");
                return;
            }
            screen.close();
        }
        boolean ready = client.player != null && client.player.isAlive() && client.world != null
                && client.isWindowFocused() && client.currentScreen == null && !client.isPaused()
                && client.getCameraEntity() == client.player && CameraRenderOverride.get().isPlayerOwner()
                && !VideoExportManager.getInstance().isExporting();
        if (world == null) {
            if (!ready || (destination = file(client)) == null) {
                message(client, "unavailable");
                return;
            }
            world = client.world;
            frames.clear();
            key = shortcut;
            countdownEnd = System.nanoTime() + 3_000_000_000L;
        } else if (pressed || !ready || client.world != world || frames.size() >= RecordedPathClip.LIMIT) {
            boolean reopen = ready && client.world == world;
            finish(client, reopen);
            return;
        }
        long left = countdownEnd - System.nanoTime();
        if (left > 0) message(client, "countdown", (left + 999_999_999L) / 1_000_000_000L);
        else message(client, "rec", frames.isEmpty() ? 0 : (int)frames.getLast().seconds(), key);
    }

    public static boolean active() { return world != null; }

    public static void disconnect(MinecraftClient client) {
        requested = false;
        if (world != null) finish(client, false);
        cachedPath = null;
        latest = null;
    }

    private static void finish(MinecraftClient client, boolean reopen) {
        world = null;
        String status = "cancelled";
        try {
            if (frames.size() >= 2 && frames.getLast().seconds() >= .05f) {
                latest = new RecordedPathClip("Take", 0, frames);
                cachedPath = destination;
                WorldJsonFile.write(destination, "\"" + latest.encode() + "\"");
                status = "saved";
            }
        } catch (Exception ex) {
            status = "writeFailed";
            org.slf4j.LoggerFactory.getLogger(PlayerCameraRecorder.class).error("Recording save failed", ex);
        } finally {
            frames.clear();
        }
        if (reopen) DirectorClient.openDirectorScreen();
        message(client, status);
    }
}
