package com.director.ui.voxel;

import com.director.core.DirectorServices;
import com.director.core.voxel.*;
import com.director.timeline.model.*;
import com.director.ui.timeline.commands.*;
import com.director.ui.selection.SelectionType;
import com.director.export.video.VideoExportManager;

public final class VoxelCreation {
    private VoxelCreation() {}
    private static String tr(String key) { return com.director.i18n.DirectorI18n.translate(key); }

    public static void create(TimelineModel model,TimelineTrack track,float time,boolean image,VoxelGeometry.Kind kind) {
        if (VideoExportManager.getInstance().isExporting()) return;
        var session = model.voxelSession();
        if (track!=null && (track.isLocked() || !model.getTracks().contains(track))) return;
        var client = net.minecraft.client.MinecraftClient.getInstance();
        var camera = client.gameRenderer.getCamera();
        var pos = camera.getPos().add(net.minecraft.util.math.Vec3d.fromPolar(camera.getPitch(), camera.getYaw()).multiply(8));
        var pose = new VoxelGraphic.Pose(pos.x, pos.y - (image ? 0 : .75), pos.z, 180 - camera.getYaw() % 360, .125f);
        if (kind!=null) {
            var label = tr("gui.director.voxel.geometryKinds").split(",")[kind.ordinal()];
            createGraphic(model,track,time,VoxelGeometry.defaults(kind).generate(label,VoxelGraphic.Material.WHITE,
                    pose,pose,VoxelGraphic.Anchor.CENTER));
            return;
        }
        if (!image) {
            createGraphic(model,track,time,VoxelGraphic.create("Director", 12, 1, VoxelGraphic.Material.WHITE, pose, pose));
            return;
        }
        String file;
        try (var stack = org.lwjgl.system.MemoryStack.stackPush()) {
            var filters = stack.mallocPointer(3);
            filters.put(stack.UTF8("*.png")).put(stack.UTF8("*.jpg")).put(stack.UTF8("*.jpeg")).flip();
            file = org.lwjgl.util.tinyfd.TinyFileDialogs.tinyfd_openFileDialog(
                    tr("gui.director.voxel.import"), "", filters, "PNG / JPEG", false);
        }
        if (file == null || file.isBlank()) return;
        var world = client.world;
        var editor = client.currentScreen;
        java.util.concurrent.CompletableFuture.supplyAsync(() -> {
            try {
                var path = java.nio.file.Path.of(file);
                var source = com.director.core.voxel.VoxelImage.read(path);
                double ratio = Math.min(1d, 48d/Math.max(source.width(),source.height()));
                int w = Math.max(1,(int)Math.round(source.width()*ratio));
                int h = Math.max(1,(int)Math.round(source.height()*ratio));
                String name = path.getFileName().toString();
                return source.generate(name.length() > 120 ? "Image" : name, w,h,true,
                        com.director.core.voxel.VoxelImage.Mode.FLAT,1,1,65535,pose,pose,VoxelGraphic.Anchor.CENTER);
            } catch (java.io.IOException e) { throw new java.io.UncheckedIOException(e); }
        }).whenComplete((graphic, failure) -> client.execute(() -> {
            if (session != model.voxelSession() || client.world != world || client.currentScreen != editor
                    || DirectorServices.get().containerTimeline().getTimelineModel() != model
                    || track!=null && (track.isLocked() || !model.getTracks().contains(track))
                    || VideoExportManager.getInstance().isExporting()) return;
            if (failure != null) {
                org.slf4j.LoggerFactory.getLogger(VoxelCreation.class).warn("Voxel image import failed", failure);
                if (client.player != null) client.player.sendMessage(net.minecraft.text.Text.translatable("gui.director.voxel.importError"),false);
                return;
            }
            createGraphic(model,track,time,graphic);
        }));
    }


    /** Fit a new clip in the clicked gap without shifting it or touching neighbours. */
    public static float endAt(TimelineTrack track,float start) {
        if (!Float.isFinite(start) || start<0) return Float.NaN;
        float end=start+5;
        if (track!=null) {
            if (track.isLocked() || track.getType()!=TrackType.VOXEL) return Float.NaN;
            for (var clip:track.getClips()) {
                if (clip.getEndTime()<=start) continue;
                if (clip.getStartTime()<=start) return Float.NaN;
                end=Math.min(end,clip.getStartTime());
            }
        }
        return end-start>=.05f ? end : Float.NaN;
    }

    public static void createGraphic(TimelineModel model, TimelineTrack track, float time, VoxelGraphic graphic) {
        float start = Math.max(0,time);
        float end=endAt(track,start);
        if (!Float.isFinite(end)) {
            noSpace();
            return;
        }
        insert(model,track,new VoxelClip(graphic.text(),start,end,graphic));
    }

    public static VoxelGraphic.Pose cameraAnchor() {
        var camera = net.minecraft.client.MinecraftClient.getInstance().gameRenderer.getCamera();
        var pos = camera.getPos().add(net.minecraft.util.math.Vec3d.fromPolar(camera.getPitch(),camera.getYaw()).multiply(8));
        return new VoxelGraphic.Pose(pos.x,pos.y,pos.z,0,1);
    }

    public static void select(TimelineModel model,VoxelClip clip,boolean locate) {
        if (locate) {
            model.setPlaying(false);
            model.setCurrentTime(clip.getStartTime());
        }
        model.selectItem(clip,false);
        DirectorServices.get().uiSelection().setSelection(SelectionType.CLIP,clip);
    }

    public static TimelineCommand insertion(TimelineModel model, TimelineTrack destination, VoxelClip clip) {
        if (destination==null) {
            for (var track:model.getTracks()) {
                if (track.getType()==TrackType.VOXEL && !track.isLocked() && track.isVisible() && !track.isMuted()
                        && !track.hasTimeOverlap(clip.getStartTime(),clip.getEndTime(),null) && track.canAddClip(clip)) {
                    destination=track;
                    break;
                }
            }
        }
        if (destination==null) {
            var track = new TimelineTrack(com.director.i18n.TrackI18n.name(TrackType.VOXEL)+" · "+clip.getLabel(),TrackType.VOXEL);
            return track.addClip(clip) ? new AddTrackCommand(model,track) : null;
        }
        if (!model.getTracks().contains(destination) || destination.getType()!=TrackType.VOXEL || destination.isLocked()
                || destination.hasTimeOverlap(clip.getStartTime(),clip.getEndTime(),null) || !destination.canAddClip(clip)) return null;
        return new InsertClipCommand(model,destination,clip,ignored -> {});
    }

    private static void noSpace() {
        var client=net.minecraft.client.MinecraftClient.getInstance();
            if (client.inGameHud!=null) client.inGameHud.setOverlayMessage(
                    net.minecraft.text.Text.translatable("gui.director.graphics.noSpace"),false);
    }

    public static boolean insert(TimelineModel model, TimelineTrack destination, VoxelClip clip) {
        if (VideoExportManager.getInstance().isExporting() || model.isScrubbing()
                || DirectorServices.get().containerTimeline().getTimelineModel()!=model) return false;
        if (TimelineCommandBridge.execute(insertion(model,destination,clip))!=TimelineCommand.Result.APPLIED) {
            noSpace();
            return false;
        }
        select(model,clip,true);
        return true;
    }
}
