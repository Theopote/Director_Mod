package com.director.actor.animation.asset;

import com.director.persistence.WorldJsonFile;
import com.director.actor.rig.skeleton.RigDefinition;
import com.director.actor.rig.skeleton.RigDefinitions;
import com.director.persistence.ActorLibrarySaveGuard;
import com.director.util.WorldIdentifier;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.HashSet;
import java.util.Set;

/** Versioned JSON persistence for project animation assets. */
public final class AnimationAssetPersistence {
    private static final ActorLibrarySaveGuard SAVE_GUARD = new ActorLibrarySaveGuard();
    private static final Logger LOGGER = LoggerFactory.getLogger(AnimationAssetPersistence.class);
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final int FILE_SCHEMA_VERSION = 1;
    private static final String FILE_NAME = "animation_assets.json";

    private AnimationAssetPersistence() {}

    /** Portable single-asset format, separate from the project library file. */
    public static void exportAsset(Path file, AnimationAsset asset) throws IOException {
        if (Files.exists(file)) throw new IOException("目标文件已存在，请选择新的文件名");
        JsonObject root = new JsonObject();
        root.addProperty("format", "director:animation");
        root.addProperty("schemaVersion", FILE_SCHEMA_VERSION);
        root.add("asset", writeAsset(asset));
        // Validate with the same decoder before writing a portable asset.
        readAsset(root.getAsJsonObject("asset"));
        WorldJsonFile.write(file, GSON.toJson(root));
    }

    /** Parse completely before the editor modifies its project library. */
    public static AnimationAsset importAsset(Path file) throws IOException {
        try (var input = Files.newInputStream(file)) {
            int limit = 16 * 1024 * 1024;
            byte[] bytes = input.readNBytes(limit + 1);
            if (bytes.length > limit) throw new IOException("动画文件超过 16 MiB 限制");
            JsonObject root = JsonParser.parseString(new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject();
            if (!"director:animation".equals(required(root, "format").getAsString())
                    || required(root, "schemaVersion").getAsInt() != FILE_SCHEMA_VERSION)
                throw new IllegalArgumentException("不支持的动画文件格式或版本");
            return readAsset(required(root, "asset").getAsJsonObject());
        } catch (RuntimeException e) {
            throw new IOException("动画文件校验失败：" + e.getMessage(), e);
        }
    }

    public static boolean saveToWorld(AnimationAssetLibrary library) {
        Path file = worldFile();
        if (file == null) return false;
        try {
            save(file, library);
            com.director.persistence.PersistenceSaveStatus.reportSuccess(
                    com.director.persistence.PersistenceSaveStatus.Domain.ANIMATION,
                    com.director.persistence.PersistenceSaveStatus.SOURCE_ANIMATION);
            return true;
        } catch (IOException | RuntimeException e) {
            LOGGER.error("[AnimationAssetPersistence] 保存动画资产失败: {}", file, e);
            com.director.persistence.PersistenceSaveStatus.reportFailure(
                    com.director.persistence.PersistenceSaveStatus.Domain.ANIMATION,
                    com.director.persistence.PersistenceSaveStatus.SOURCE_ANIMATION,
                    e.getMessage(), file);
            return false;
        }
    }

    public static boolean loadFromWorld(AnimationAssetLibrary library) {
        Path file = worldFile();
        if (file == null || !Files.exists(file)) return false;
        try {
            load(file, library);
            return true;
        } catch (IOException | RuntimeException e) {
            LOGGER.error("[AnimationAssetPersistence] 加载动画资产失败: {}", file, e);
            return false;
        }
    }

    public static void save(Path file, AnimationAssetLibrary library) throws IOException {
        if (file == null) throw new IllegalArgumentException("file");
        if (library == null) throw new IllegalArgumentException("library");
        SAVE_GUARD.requireWritable(file);
        JsonObject root = new JsonObject();
        root.addProperty("schemaVersion", FILE_SCHEMA_VERSION);
        JsonArray assets = new JsonArray();
        for (AnimationAsset asset : library.all()) assets.add(writeAsset(asset));
        root.add("assets", assets);
        WorldJsonFile.write(file, GSON.toJson(root));
    }

    public static void load(Path file, AnimationAssetLibrary library) throws IOException {
        if (file == null) throw new IllegalArgumentException("file");
        if (library == null) throw new IllegalArgumentException("library");
        try {
            boolean writable;
            try {
                writable = replaceRecovering(file, library);
            } catch (RuntimeException | IOException primary) {
                Path backup = file.resolveSibling(file.getFileName() + ".bak");
                if (!Files.exists(backup)) {
                    if (primary instanceof IOException io) throw io;
                    throw primary;
                }
                LOGGER.warn("[AnimationAssetPersistence] 主文件损坏，尝试备份: {}", backup, primary);
                writable = replaceRecovering(backup, library);
            }
            if (writable) SAVE_GUARD.loaded(file);
            else SAVE_GUARD.loadFailed(file);
        } catch (IOException | RuntimeException failure) {
            SAVE_GUARD.loadFailed(file);
            throw failure;
        }
    }

    private static boolean replaceRecovering(Path file, AnimationAssetLibrary library) throws IOException {
        String json = WorldJsonFile.read(file);
        JsonObject root = JsonParser.parseString(json).getAsJsonObject();
        int version = required(root, "schemaVersion").getAsInt();
        if (version != FILE_SCHEMA_VERSION) throw new IllegalArgumentException("Unsupported animation asset schema: " + version);
        JsonArray array = required(root, "assets").getAsJsonArray();
        List<AnimationAsset> parsed = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        int skipped = 0;
        for (JsonElement element : array) {
            try {
                AnimationAsset asset = readAsset(element.getAsJsonObject());
                parsed.add(asset);
            } catch (RuntimeException invalid) {
                skipped++;
                LOGGER.warn("[AnimationAssetPersistence] Skipping invalid animation asset {}", element, invalid);
            }
        }
        for (AnimationAsset asset : parsed) {
            if (!ids.add(asset.id())) throw new IllegalArgumentException("Duplicate animation asset ID: " + asset.id());
        }
        // A failed preservation may still expose valid assets, but must never unlock saving.
        boolean writable = true;
        if (skipped > 0) {
            try { preserveRecovery(file, json); }
            catch (IOException | RuntimeException failure) {
                writable = false;
                LOGGER.error("[AnimationAssetPersistence] Recovery copy unavailable; loaded valid assets read-only: {}", file, failure);
            }
        }
        library.clear();
        for (AnimationAsset asset : parsed) library.register(asset);
        if (skipped > 0) {
            var client = net.minecraft.client.MinecraftClient.getInstance();
            final int count = skipped;
            final boolean readOnly = !writable;
            if (client != null) client.execute(() -> {
                if (client.player != null) client.player.sendMessage(net.minecraft.text.Text.translatable(
                        readOnly ? "gui.director.animation_assets.recovered_read_only"
                                : "gui.director.animation_assets.recovered", count), false);
            });
        }
        return writable;
    }

    private static void preserveRecovery(Path file, String json) throws IOException {
        final String hash;
        try {
            hash = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(json.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
        Path recovery = file.resolveSibling(file.getFileName() + ".recovered-" + hash + ".json");
        if (preserveExactCopy(recovery, json)) return;
        // Keep an anomalous copy intact. A fixed second slot prevents UUID growth on every reload.
        Path alternate = recovery.resolveSibling(recovery.getFileName() + ".source.json");
        if (!preserveExactCopy(alternate, json))
            throw new IOException("Both recovery copies differ from the source: " + recovery);
        LOGGER.warn("Recovery copy could not be reused: {}; preserved source at {}", recovery, alternate);
    }

    private static boolean preserveExactCopy(Path file, String json) throws IOException {
        if (!Files.exists(file)) { WorldJsonFile.write(file, json); return true; }
        try { return WorldJsonFile.read(file).equals(json); }
        catch (IOException | RuntimeException unreadable) { return false; }
    }

    public static AnimationAsset copy(AnimationAsset source) {
        return readAsset(writeAsset(source));
    }

    private static JsonObject writeAsset(AnimationAsset asset) {
        float latest = asset.latestAuthoredTime();
        if (asset.duration() < latest) {
            throw new IllegalArgumentException(
                    "Animation asset \"" + asset.id() + "\" duration " + asset.duration()
                            + " is shorter than authored content at " + latest);
        }
        JsonObject out = new JsonObject();
        out.addProperty("schemaVersion", asset.schemaVersion());
        out.addProperty("id", asset.id());
        out.addProperty("name", asset.name());
        out.addProperty("rigId", asset.rigId());
        out.addProperty("duration", asset.duration());
        out.addProperty("loopMode", asset.loopMode().name());
        out.addProperty("purpose", asset.purpose().name());
        JsonObject tracks = new JsonObject();
        for (var entry : asset.boneTracks().entrySet()) {
            JsonObject track = new JsonObject();
            track.add("translation", writeVectors(entry.getValue().translation()));
            track.add("rotation", writeQuaternions(entry.getValue().rotation()));
            track.add("scale", writeVectors(entry.getValue().scale()));
            tracks.add(entry.getKey(), track);
        }
        out.add("boneTracks", tracks);
        JsonArray markers = new JsonArray();
        for (AnimationMarker marker : asset.markers()) {
            JsonObject value = new JsonObject();
            value.addProperty("time", marker.time());
            value.addProperty("name", marker.name());
            if (marker.sound() != null) value.add("sound", GSON.toJsonTree(marker.sound()));
            markers.add(value);
        }
        out.add("markers", markers);
        return out;
    }

    private static AnimationAsset readAsset(JsonObject in) {
        int version = required(in, "schemaVersion").getAsInt();
        if (version != AnimationAsset.CURRENT_SCHEMA_VERSION) throw new IllegalArgumentException("Unsupported asset schema: " + version);
        String rigId = required(in, "rigId").getAsString();
        RigDefinition rig = RigDefinitions.find(rigId)
                .orElseThrow(() -> new IllegalArgumentException("Unknown rig: " + rigId));
        AnimationAsset asset = new AnimationAsset(required(in, "id").getAsString(), required(in, "name").getAsString(),
                rig, required(in, "duration").getAsFloat(),
                AnimationLoopMode.valueOf(required(in, "loopMode").getAsString()));
        if(in.has("purpose")) {
            var raw=in.get("purpose");
            try {
                if(!raw.isJsonPrimitive() || !raw.getAsJsonPrimitive().isString()) throw new IllegalArgumentException("Purpose must be a string");
                asset.setPurpose(com.director.actor.animation.AnimationData.Purpose.valueOf(raw.getAsString()));
            } catch(IllegalArgumentException invalid) {
                LOGGER.warn("[AnimationAssetPersistence] 动画 {} 的用途字段无效，已恢复为 PERFORMANCE",asset.id());
            }
        }
        JsonObject tracks = required(in, "boneTracks").getAsJsonObject();
        for (var entry : tracks.entrySet()) {
            BoneTrack track = asset.getOrCreateBoneTrack(entry.getKey());
            JsonObject value = entry.getValue().getAsJsonObject();
            readVectors(required(value, "translation").getAsJsonArray(), track.translation(), asset.duration(), false);
            readQuaternions(required(value, "rotation").getAsJsonArray(), track.rotation(), asset.duration());
            readVectors(required(value, "scale").getAsJsonArray(), track.scale(), asset.duration(), true);
            for (var frame : track.translation().keyframes()) {
                if (frame.time() > asset.duration() || !frame.value().isFinite())
                    throw new IllegalArgumentException("Invalid translation keyframe");
            }
            for (var frame : track.rotation().keyframes()) {
                if (frame.time() > asset.duration() || !frame.value().isFinite())
                    throw new IllegalArgumentException("Invalid rotation keyframe");
            }
            for (var frame : track.scale().keyframes()) {
                var scale = frame.value();
                if (frame.time() > asset.duration() || !scale.isFinite()
                        || scale.x <= 0 || scale.y <= 0 || scale.z <= 0)
                    throw new IllegalArgumentException("Invalid scale keyframe");
            }
        }
        if (in.has("markers")) {
            for (JsonElement markerElement : in.getAsJsonArray("markers")) {
                JsonObject marker = markerElement.getAsJsonObject();
                var sound = GSON.fromJson(marker.get("sound"), AnimationMarker.Sound.class);
                asset.addMarker(new AnimationMarker(required(marker, "time").getAsFloat(),
                        required(marker, "name").getAsString(), sound));
            }
        }
        return asset;
    }

    private static JsonArray writeVectors(KeyframeTrack<Vector3f> track) {
        JsonArray out = new JsonArray();
        for (ChannelKeyframe<Vector3f> frame : track.keyframes()) {
            Vector3f v = frame.value();
            JsonObject value = frame(frame);
            value.addProperty("x", v.x); value.addProperty("y", v.y); value.addProperty("z", v.z);
            out.add(value);
        }
        return out;
    }

    private static JsonArray writeQuaternions(KeyframeTrack<Quaternionf> track) {
        JsonArray out = new JsonArray();
        for (ChannelKeyframe<Quaternionf> frame : track.keyframes()) {
            Quaternionf q = frame.value();
            JsonObject value = frame(frame);
            value.addProperty("x", q.x); value.addProperty("y", q.y); value.addProperty("z", q.z); value.addProperty("w", q.w);
            out.add(value);
        }
        return out;
    }

    private static JsonObject frame(ChannelKeyframe<?> frame) {
        JsonObject out = new JsonObject();
        out.addProperty("time", frame.time());
        out.addProperty("interpolation", frame.interpolation().name());
        if (frame.ease() != null) {
            JsonObject ease = new JsonObject();
            ease.addProperty("x1", frame.ease().x1());
            ease.addProperty("y1", frame.ease().y1());
            ease.addProperty("x2", frame.ease().x2());
            ease.addProperty("y2", frame.ease().y2());
            out.add("ease", ease);
        }
        return out;
    }

    private static BezierEase readEase(JsonObject frame) {
        if (!frame.has("ease")) return null;
        var ease = frame.getAsJsonObject("ease");
        return new BezierEase(required(ease, "x1").getAsFloat(), required(ease, "y1").getAsFloat(),
                required(ease, "x2").getAsFloat(), required(ease, "y2").getAsFloat());
    }

    private static void readVectors(JsonArray values, KeyframeTrack<Vector3f> track, float duration, boolean scaling) {
        for (JsonElement element : values) {
            JsonObject value = element.getAsJsonObject();
            float time = required(value, "time").getAsFloat();
            requireKeyTime(time, duration, track);
            Vector3f vector = new Vector3f(required(value, "x").getAsFloat(), required(value, "y").getAsFloat(), required(value, "z").getAsFloat());
            if (!vector.isFinite() || scaling && (vector.x <= 0 || vector.y <= 0 || vector.z <= 0))
                throw new IllegalArgumentException("Invalid vector keyframe");
            track.put(time, vector,
                    InterpolationMode.valueOf(required(value, "interpolation").getAsString()), readEase(value));
        }
    }

    private static void readQuaternions(JsonArray values, KeyframeTrack<Quaternionf> track, float duration) {
        for (JsonElement element : values) {
            JsonObject value = element.getAsJsonObject();
            float time = required(value, "time").getAsFloat();
            requireKeyTime(time, duration, track);
            Quaternionf rotation = new Quaternionf(required(value, "x").getAsFloat(), required(value, "y").getAsFloat(),
                    required(value, "z").getAsFloat(), required(value, "w").getAsFloat());
            if (!rotation.isFinite() || !Float.isFinite(rotation.lengthSquared()) || rotation.lengthSquared() <= 0)
                throw new IllegalArgumentException("Invalid quaternion keyframe");
            track.put(time, rotation,
                    InterpolationMode.valueOf(required(value, "interpolation").getAsString()), readEase(value));
        }
    }

    private static void requireKeyTime(float time, float duration, KeyframeTrack<?> track) {
        if (!Float.isFinite(time) || time < 0 || time > duration)
            throw new IllegalArgumentException("Keyframe time outside animation duration");
        if (track.findAt(time).isPresent()) throw new IllegalArgumentException("Duplicate animation keyframe time: " + time);
    }

    private static JsonElement required(JsonObject object, String name) {
        if (object == null || !object.has(name) || object.get(name).isJsonNull())
            throw new IllegalArgumentException("Missing animation asset field: " + name);
        return object.get(name);
    }

    private static Path worldFile() {
        try {
            Path save = WorldIdentifier.getWorldSavePath();
            return save == null ? null : save.resolve("director").resolve(FILE_NAME);
        } catch (RuntimeException e) {
            LOGGER.warn("[AnimationAssetPersistence] 无法解析世界目录", e);
            return null;
        }
    }
}
