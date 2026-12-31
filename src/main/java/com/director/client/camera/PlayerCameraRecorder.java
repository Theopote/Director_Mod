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
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.ui.DirectorScreen;
import com.director.ui.timeline.commands.*;
import com.director.ui.timeline.playback.PlaybackOrchestrator;
import net.minecraft.client.option.KeyBinding;

/** One session on the client thread. Never moves the player or changes HUD options. */
public final class PlayerCameraRecorder {
    private PlayerCameraRecorder() {}
    private static final ArrayList<RecordedPathClip.Frame> frames = new ArrayList<>();
    private static ClientWorld world;
    private static Path destination;
    private static final TakeClock clock = new TakeClock();
    private static Path cachedPath;
    private static RecordedPathClip latest;
    private static Text toggleKey, stopKey, returnKey;
    private static long previousRender;
    private static Vec3d startPosition;
    private static float startYaw, startPitch;
    private static boolean returnOnStop;
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(PlayerCameraRecorder.class);
    private static final java.util.concurrent.atomic.AtomicLong recordingEpoch = new java.util.concurrent.atomic.AtomicLong();
    private static java.util.concurrent.CompletableFuture<Void> checkpoint =
            java.util.concurrent.CompletableFuture.completedFuture(null);
    private static int savedFrames;
    private static long nextCheckpoint;
    private static float frameTime;
    private static boolean atEnd;
    private static DirectorScreen retained;
    private record Request(TimelineModel model, TimelineTrack track, TimelineCommandHistory history,
                           boolean sync, float start) {}
    private static Request pending, session;

    public static void request(TimelineModel model, TimelineTrack track, TimelineCommandHistory history, boolean sync) {
        if (active() || model == null || track == null || history == null || track.isLocked()) {
            return;
        }
        com.director.timeline.playback.camera.TimelineCameraController.getInstance().exitProgramPreviewForRecording();
        pending = new Request(model, track, history, sync, model.getCurrentTime());
    }

    /** Phase 2.9-C.5: 主动取消当前录制会话（不保存、不插入片段、清理草稿并释放输入，零 Undo / 零 Dirty）。 */
    public static void cancel(MinecraftClient client) {
        pending = null;
        if (!active()) {
            return;
        }
        var editor = retained;
        var request = session;
        boolean sameWorld = client != null && world == client.world;
        try {
            if (request != null && sameWorld) {
                request.model.setPlaying(false);
                request.model.setCurrentTime(request.start);
                if (request.sync && PlaybackOrchestrator.get().getBoundModel() == request.model) {
                    PlaybackOrchestrator.get().tickTake(0);
                }
            }
            if (destination != null) {
                try { Files.deleteIfExists(draft(destination)); } catch (Exception ignored) {}
            }
        } catch (RuntimeException error) {
            LOG.warn("[RecordedCamera] Error while cancelling recording", error);
        } finally {
            LOG.info("[RecordedCamera] Cancelled ({} samples discarded)", frames.size());
            if (client != null && sameWorld) {
                try { restorePlayer(client); }
                catch (RuntimeException error) { LOG.warn("Cannot return to take start on cancel", error); }
            }
            frames.clear();
            session = null;
            world = null;
            atEnd = false;
            frameTime = 0;
            previousRender = 0;
            try {
                if (editor != null && client != null) {
                    if (sameWorld) client.setScreen(editor);
                    else editor.closeAfterRecording(false);
                }
            } finally {
                retained = null;
            }
        }
        if (client != null) {
            message(client, "cancelled");
        }
    }

    /** 工程切换或清理时安全终止任何挂起/进行中的录制状态，防止跨工程残留。 */
    public static void cancelForProjectSwitch() {
        pending = null;
        if (!active()) {
            return;
        }
        frames.clear();
        session = null;
        world = null;
        retained = null;
        atEnd = false;
        frameTime = 0;
        previousRender = 0;
    }

    /** Headless-testable diagnostics: current buffered sample count. */
    public static int bufferedSampleCount() {
        return frames.size();
    }

    public static boolean retains(DirectorScreen screen) { return retained == screen; }

    public static void pause() {
        if (!active() || clock.paused()) return;
        clock.pause(System.nanoTime());
        checkpoint();
        LOG.info("[RecordedCamera] Paused at {} samples", frames.size());
        previousRender = 0;
        if (session != null && session.sync) {
            session.model.setPlaying(false);
            PlaybackOrchestrator.get().tickTake(0);
        }
    }

    public static void beforeRender(MinecraftClient client) {
        if (!active() || client.world != world || client.currentScreen != null || atEnd) return;
        if (!client.isWindowFocused() || client.isPaused()) pause();
        long now = clock.elapsed(System.nanoTime());
        if (session == null || now < 0 || clock.paused()) return;
        if (!session.sync) {
            if (PlaybackOrchestrator.get().getBoundModel() == session.model) PlaybackOrchestrator.get().tick(0);
            return;
        }
        var model = session.model;
        var driver = PlaybackOrchestrator.get();
        if (driver.getBoundModel() != model) { atEnd = true; return; }
        if (clock.paused()) return;
        if (!model.isPlaying()) model.setPlaying(true);
        float dt = previousRender == 0 ? 0 : (now - previousRender) / 1_000_000_000f;
        previousRender = now;
        driver.tickTake(dt);
        frameTime = model.getCurrentTime() - session.start;
        atEnd = !model.isPlaying() || model.getCurrentTime() >= model.getPlaybackRangeEnd();
    }

    public static void renderHud(net.minecraft.client.gui.DrawContext context) {
        long now = clock.elapsed(System.nanoTime());
        var font = MinecraftClient.getInstance().textRenderer;
        var status = clock.paused() ? Text.translatable("gui.director.take.paused", toggleKey, stopKey)
                : now < 0 ? Text.translatable("gui.director.take.countdown", (-now + 999_999_999L) / 1_000_000_000L)
                : Text.translatable("gui.director.take.rec", frames.isEmpty() ? 0 : (int)frames.getLast().seconds(), toggleKey, stopKey);
        var back = Text.translatable(returnOnStop ? "gui.director.take.backOn" : "gui.director.take.backOff", returnKey);
        context.fill(6, 6, 18 + Math.max(font.getWidth(status), font.getWidth(back)), 37, 0xAA111111);
        context.drawTextWithShadow(font, back, 12, 24, 0xFFCCCCCC);
        context.drawTextWithShadow(font, status, 12, 12, clock.paused() ? 0xFFFFCE67 : 0xFFFF6060);
    }

    private static Path file(MinecraftClient client) {
        if (client.getServer() == null || client.world == null) return null;
        var path = client.getServer().getSavePath(WorldSavePath.ROOT).toAbsolutePath().normalize();
        var id = client.world.getRegistryKey().getValue().toString();
        return path.resolve("director").resolve("take-" + java.util.UUID.nameUUIDFromBytes(
                id.getBytes(java.nio.charset.StandardCharsets.UTF_8)) + ".json");
    }

    public static boolean canSync(TimelineModel model, float start) {
        return PlaybackOrchestrator.get().getBoundModel() == model && start >= model.getPlaybackRangeStart()
                && start < model.getPlaybackRangeEnd() && model.getPlaybackSpeed() > 0;
    }

    public static boolean hasMaterial(boolean recovery) {
        var path = file(MinecraftClient.getInstance());
        if (path == null) return false;
        return recovery ? Files.isRegularFile(draft(path))
                : (path.equals(cachedPath) && latest != null) || Files.isRegularFile(path);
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
        if (world == null || frames.size() >= RecordedPathClip.LIMIT || clock.paused()) return;
        var client = MinecraftClient.getInstance();
        if (world != client.world || client.currentScreen != null || !client.isWindowFocused()
                || !CameraRenderOverride.get().isPlayerOwner() || client.getCameraEntity() != client.player
                || !Float.isFinite(yaw) || !Float.isFinite(pitch) || !Double.isFinite(pos.lengthSquared())
                || !(fov > 0 && fov < 180)) return;
        long now = clock.elapsed(System.nanoTime());
        if (clock.paused() || now < 0 || client.isPaused()) return;
        float elapsed = session != null && session.sync ? frameTime : now / 1_000_000_000f;
        if (frames.isEmpty()) {
            if (session == null || !session.sync) clock.alignFirstSample(System.nanoTime());
            elapsed = 0;
        }
        if (!Float.isFinite(elapsed) || (!frames.isEmpty() && elapsed <= frames.getLast().seconds())) return;
        frames.add(new RecordedPathClip.Frame(elapsed, pos, yaw, pitch, fov));
    }

    private static void message(MinecraftClient client, String id, Object... args) {
        if (client.inGameHud != null) client.inGameHud.setOverlayMessage(
                Text.translatable("gui.director.take." + id, args), false);
    }

    private static boolean consume(KeyBinding binding) {
        boolean pressed = binding.wasPressed();
        while (binding.wasPressed()) pressed = true;
        return pressed;
    }

    private static void captureMouse(MinecraftClient client) {
        if (client.currentScreen == null && client.isWindowFocused() && !client.isPaused()
                && !client.mouse.isCursorLocked()) {
            client.mouse.lockCursor();
        }
    }

    public static void tick(MinecraftClient client, KeyBinding toggle, KeyBinding stop, KeyBinding back) {
        boolean pressed = consume(toggle), end = consume(stop);
        if (consume(back)) toggleReturn();
        var request = pending;
        pending = null;
        if (active()) {
            boolean valid = client.world == world && client.player != null && client.player.isAlive()
                    && client.getCameraEntity() == client.player && client.currentScreen == null
                    && !VideoExportManager.getInstance().isExporting() && CameraRenderOverride.get().isPlayerOwner();
            if (valid && !end && !atEnd) captureMouse(client);
            if (!valid || end || atEnd || frames.size() >= RecordedPathClip.LIMIT) {
                finish(client, valid);
            } else if (!client.isWindowFocused() || client.isPaused()) {
                pause();
            } else if (pressed) {
                if (clock.paused()) {
                    clock.toggle(System.nanoTime());
                    LOG.info("[RecordedCamera] Resumed at {} samples", frames.size());
                } else pause();
            } else if (System.nanoTime() >= nextCheckpoint) {
                checkpoint();
                nextCheckpoint = System.nanoTime() + 10_000_000_000L;
            }
            return;
        }
        if (!pressed && request == null) return;
        if (client.player == null || !client.player.isAlive() || client.world == null
                || client.getCameraEntity() != client.player || VideoExportManager.getInstance().isExporting()
                || (destination = file(client)) == null) {
            message(client, "unavailable");
            return;
        }
        if (request != null) {
            if (!(client.currentScreen instanceof DirectorScreen screen)) return;
            if (request.sync && !canSync(request.model, request.start)) {
                client.player.sendMessage(Text.translatable("gui.director.take.range"), false);
                return;
            }
            screen.prepareRecording();
            session = request;
            retained = screen;
            request.model.setPlaying(false);
            request.model.setScrubbing(false);
            CameraRenderOverride.releaseToPlayerOnUserInput();
            // setScreen(null) 会同步请求锁定鼠标，CursorMixin 此时必须已能识别实拍。
            world = client.world;
            client.setScreen(null);
            com.director.ui.input.InputFocusManager.getInstance().setDirectorScreenActive(false);
        } else if (client.currentScreen != null || !CameraRenderOverride.get().isPlayerOwner()) return;
        world = client.world;
        captureMouse(client);
        startPosition = client.player.getEntityPos();
        startYaw = client.player.getYaw();
        startPitch = client.player.getPitch();
        returnOnStop = false;
        savedFrames = 0;
        nextCheckpoint = System.nanoTime() + 13_000_000_000L;
        LOG.info("[RecordedCamera] Started, timeline sync={}", session != null && session.sync);
        frames.clear();
        frameTime = 0;
        atEnd = false;
        previousRender = 0;
        toggleKey = toggle.getBoundKeyLocalizedText();
        stopKey = stop.getBoundKeyLocalizedText();
        returnKey = back.getBoundKeyLocalizedText();
        clock.start(System.nanoTime());
    }

    public static boolean active() { return world != null; }

    public static void toggleReturn() {
        if (active()) returnOnStop = !returnOnStop;
    }

    private static void restorePlayer(MinecraftClient client) {
        var server = client.getServer();
        if (!returnOnStop || server == null || client.player == null) return;
        var id = client.player.getUuid();
        var dimension = world.getRegistryKey();
        var pos = startPosition;
        float yaw = startYaw, pitch = startPitch;
        server.execute(() -> {
            var player = server.getPlayerManager().getPlayer(id);
            var level = server.getWorld(dimension);
            if (level == null || player == null || player.getEntityWorld() != level || !player.isAlive()
                    || !server.isHost(player.getPlayerConfigEntry()) || player.hasVehicle()) return;
            var block = net.minecraft.util.math.BlockPos.ofFloored(pos);
            if (!level.getWorldBorder().contains(block)
                    || !level.getChunkManager().isChunkLoaded(block.getX() >> 4, block.getZ() >> 4)
                    || !level.isSpaceEmpty(player, player.getBoundingBox().offset(pos.subtract(player.getEntityPos())))) return;
            player.networkHandler.requestTeleport(pos.x, pos.y, pos.z, yaw, pitch);
        });
    }

    private static Path draft(Path path) {
        return path.resolveSibling(path.getFileName() + ".draft");
    }

    private static void checkpoint() {
        if (frames.size() < 2 || savedFrames == frames.size() || !checkpoint.isDone()
                || frames.getLast().seconds() < .05f) return;
        var copy = java.util.List.copyOf(frames);
        var path = draft(destination);
        long epoch = recordingEpoch.get();
        savedFrames = copy.size();
        checkpoint = java.util.concurrent.CompletableFuture.runAsync(() -> {
            if (recordingEpoch.get() != epoch) {
                return;
            }
            try {
                var take = new RecordedPathClip("Draft", 0, copy);
                if (recordingEpoch.get() == epoch) {
                    WorldJsonFile.write(path, new com.google.gson.Gson().toJson(take.encode()));
                }
            } catch (Exception error) {
                LOG.warn("[RecordedCamera] Cannot save recovery draft", error);
            }
        });
    }

    public static RecordedPathClip recover(String name, float time) {
        var path = file(MinecraftClient.getInstance());
        if (path == null) return null;
        try {
            if (!Files.isRegularFile(draft(path))) return null;
            return RecordedPathClip.decode(name, time,
                    com.google.gson.JsonParser.parseString(WorldJsonFile.read(draft(path))).getAsString());
        } catch (Exception e) {
            LOG.warn("[RecordedCamera] Cannot read recovery draft", e);
            return null;
        }
    }

    public static void disconnect(MinecraftClient client) {
        recordingEpoch.incrementAndGet();
        pending = null;
        if (world != null) finish(client, false);
        cachedPath = null;
        latest = null;
    }

    private static void finish(MinecraftClient client, boolean reopen) {
        long finishEpoch = recordingEpoch.incrementAndGet();
        var editor = retained;
        var request = session;
        var sameWorld = world == client.world;
        boolean valid = frames.size() >= 2 && frames.getLast().seconds() >= .05f;
        String status = "cancelled";
        try {
            if (request != null && sameWorld) {
                try {
                    request.model.setPlaying(false);
                    request.model.setCurrentTime(request.start);
                    if (request.sync && PlaybackOrchestrator.get().getBoundModel() == request.model)
                        PlaybackOrchestrator.get().tickTake(0);
                } catch (RuntimeException error) {
                    LOG.warn("Cannot restore timeline after recording", error);
                }
            }
            if (valid) {
                latest = new RecordedPathClip("Take", 0, frames);
                cachedPath = destination;
                WorldJsonFile.write(destination, new com.google.gson.Gson().toJson(latest.encode()));
                Path draftPath = draft(destination);
                checkpoint = checkpoint.whenComplete((v, err) -> {
                    if (recordingEpoch.get() == finishEpoch) {
                        try { Files.deleteIfExists(draftPath); } catch (Exception ignored) {}
                    }
                });
                try { Files.deleteIfExists(draftPath); } catch (Exception ignored) {}
                status = "saved";
                if (request != null && sameWorld && reopen && request.model.getTracks().contains(request.track)
                        && !request.track.hasCameraPathOverlap(request.start, request.start + latest.sourceDuration(), null)) {
                    var take = load(com.director.i18n.DirectorI18n.translate("gui.director.take.name"), request.start);
                    if (take != null && request.history.executeCommand(
                            new AddPathClipCommand(request.model, request.track, take)) == TimelineCommand.Result.APPLIED)
                        status = "inserted";
                }
            }
        } catch (Exception ex) {
            status = "writeFailed";
            org.slf4j.LoggerFactory.getLogger(PlayerCameraRecorder.class).error("Recording save failed", ex);
        } finally {
            LOG.info("[RecordedCamera] Finished: {} samples, {}", frames.size(), status);
            if (sameWorld && reopen) {
                try { restorePlayer(client); }
                catch (RuntimeException error) { LOG.warn("Cannot return to take start", error); }
            }
            frames.clear();
            session = null;
            world = null;
            try {
                if (editor != null) {
                    if (reopen) client.setScreen(editor);
                    else editor.closeAfterRecording(sameWorld);
                } else if (reopen) DirectorClient.openDirectorScreen();
            } finally {
                retained = null;
            }
        }
        message(client, status);
    }
}
