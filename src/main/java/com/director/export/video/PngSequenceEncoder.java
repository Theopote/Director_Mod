package com.director.export.video;

import com.google.gson.*;
import com.director.timeline.playback.camera.CameraSample;
import net.minecraft.client.texture.NativeImage;
import java.io.IOException;
import java.nio.file.*;
import java.util.UUID;

/** Per-frame publication and checksums survive cancellation and process restarts. */
public final class PngSequenceEncoder implements VideoEncoder {
    private static final Gson GSON = new Gson();
    private Path directory;
    private VideoExportSettings settings;
    private JsonObject manifest;
    private int expected, next, pad;
    private final Runnable checkCanceled;
    public PngSequenceEncoder() { this(()->{}); }
    public PngSequenceEncoder(Runnable checkCanceled) { this.checkCanceled=java.util.Objects.requireNonNull(checkCanceled); }
    public int remainingFrames() throws IOException {
        int remaining=0;
        for(int i=0;i<expected;i++) { checkCanceled.run(); if(!frameValid(i))remaining++; }
        return remaining;
    }

    public static void validateExistingTarget(Path requested) throws IOException {
        Path target = StagedVideoOutput.sequenceTarget(requested);
        if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) return;
        if (!Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS)) throw new IOException("序列目标不是普通目录");
        try (var files = Files.list(target)) {
            for (Path file : files.toList()) {
                String name = file.getFileName().toString();
                if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)
                        || !(name.equals("export.json") || name.matches("frame_[0-9]+\\.(png|json|exr)")
                        || name.matches("\\.director-frame-[a-zA-Z0-9-]+\\.tmp")))
                    throw new IOException("序列目录含非导出文件，请选择其他目录：" + file);
            }
        }
    }
    @Override public void init(VideoExportSettings settings, int totalFrames) throws IOException {
        checkCanceled.run();
        if (directory != null || settings == null || totalFrames <= 0 || settings.getOutputPathAsPath() == null)
            throw new IOException("序列设置无效");
        Path target = StagedVideoOutput.sequenceTarget(settings.getOutputPathAsPath()).toAbsolutePath().normalize();
        validateExistingTarget(settings.getOutputPathAsPath());
        this.settings = settings.copy(); expected = totalFrames; pad = Math.max(5, Integer.toString(expected).length());
        JsonObject configuration = GSON.toJsonTree(settings).getAsJsonObject();
        for (String key : new String[] {"outputPath", "resumeSequence", "sceneTimeoutSeconds", "waitForScene", "enableAudio"}) configuration.remove(key);
        configuration.addProperty("identity", settings.exportIdentity); configuration.addProperty("totalFrames", expected);
        // Gson Float primitives compare their binary approximation with parsed JSON doubles.
        // Normalize through the on-disk representation before comparing fractional frame ranges.
        configuration = JsonParser.parseString(GSON.toJson(configuration)).getAsJsonObject();
        if (settings.resumeSequence) {
            try { manifest = JsonParser.parseString(Files.readString(target.resolve("export.json"))).getAsJsonObject(); }
            catch (IOException | RuntimeException invalid) { throw new IOException("找不到有效续导清单，请新建导出", invalid); }
            if (!manifest.has("schema") || manifest.get("schema").getAsInt() != 1 || !configuration.equals(manifest.get("configuration")))
                throw new IOException("续导的项目、世界、资源或配置不匹配，请选择新目录");
        } else {
            if (Files.exists(target, LinkOption.NOFOLLOW_LINKS))
                Files.move(target, target.resolveSibling(target.getFileName() + ".previous-" + UUID.randomUUID()));
            Files.createDirectories(target);
            manifest = new JsonObject(); manifest.addProperty("schema", 1); manifest.add("configuration", configuration);
            manifest.addProperty("depth", "Z FLOAT32 radial distance in world units; background=+Infinity; opaque surfaces; nearest sample");
        }
        directory = target; manifest.addProperty("complete", false); saveManifest();
    }
    private String stem(int index) { return String.format(java.util.Locale.ROOT, "frame_%0" + pad + "d", index + 1); }
    private Path file(int index, String extension) { return directory.resolve(stem(index) + extension); }
    private void saveManifest() throws IOException {
        SequenceFiles.write(directory.resolve("export.json"), p -> Files.writeString(p, GSON.toJson(manifest)));
    }
    public CameraSample savedPlayerCamera() {
        if(!manifest.has("playerCamera"))return null;
        CameraSample camera=GSON.fromJson(manifest.get("playerCamera"), CameraSample.class);
        if(camera==null || camera.position()==null || !Double.isFinite(camera.position().x)
                || !Double.isFinite(camera.position().y) || !Double.isFinite(camera.position().z)
                || !Float.isFinite(camera.yaw()) || !Float.isFinite(camera.pitch()) || !Float.isFinite(camera.fov())
                || camera.fov()<=0 || camera.fov()>=180)throw new IllegalArgumentException("续导清单中的玩家镜头无效");
        return camera;
    }
    public void savePlayerCamera(CameraSample camera) throws IOException {
        if (camera != null && !manifest.has("playerCamera")) { manifest.add("playerCamera", GSON.toJsonTree(camera)); saveManifest(); }
    }
    public boolean skipCompletedFrame(int index) throws IOException {
        checkCanceled.run();
        if (index != next || index >= expected) throw new IOException("序列帧号不连续");
        if (!settings.resumeSequence) return false;
        if(frameValid(index)) { next++; return true; }
        return false;
    }
    private boolean frameValid(int index) {
        try {
            if(!Files.isRegularFile(file(index,".png"),LinkOption.NOFOLLOW_LINKS)
                    || !Files.isRegularFile(file(index,".json"),LinkOption.NOFOLLOW_LINKS))return false;
            JsonObject record = JsonParser.parseString(Files.readString(file(index, ".json"))).getAsJsonObject();
            if (!SequenceFiles.hash(file(index, ".png")).equals(record.get("png").getAsString())) return false;
            try (var input = Files.newInputStream(file(index, ".png")); NativeImage image = NativeImage.read(input)) {
                if (image.getWidth() != settings.width || image.getHeight() != settings.height) return false;
            }
            if (settings.exportDepth && !SequenceFiles.hash(file(index, ".exr")).equals(record.get("exr").getAsString())) return false;
            return true;
        } catch (IOException | RuntimeException invalid) { return false; }
    }
    @Override public void encodeFrame(NativeImage image, int index) throws IOException { encodeFrame(image, null, index); }
    public void encodeFrame(NativeImage image, float[] depth, int index) throws IOException {
        checkCanceled.run();
        if (directory == null || index != next || index >= expected || image == null
                || image.getWidth() != settings.width || image.getHeight() != settings.height) throw new IOException("PNG 帧号或尺寸无效");
        if (settings.exportDepth && (depth == null || depth.length != settings.width * settings.height)) throw new IOException("缺少匹配的深度通道");
        SequenceFiles.write(file(index, ".png"), p -> image.writeTo(p.toFile()));
        JsonObject record = new JsonObject(); record.addProperty("png", SequenceFiles.hash(file(index, ".png")));
        if (settings.exportDepth) {
            checkCanceled.run();
            SequenceFiles.write(file(index, ".exr"), p -> DepthExrWriter.write(p, settings.width, settings.height, depth));
            record.addProperty("exr", SequenceFiles.hash(file(index, ".exr")));
        }
        SequenceFiles.write(file(index, ".json"), p -> Files.writeString(p, GSON.toJson(record))); next++;
    }
    @Override public void finish() throws IOException {
        if (directory == null || next != expected) throw new IOException("PNG 序列帧数不完整");
        manifest.addProperty("complete", true); saveManifest();
    }
    @Override public void abort() { /* Completed frames must survive. */ }
}
