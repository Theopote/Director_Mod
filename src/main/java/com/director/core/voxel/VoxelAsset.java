package com.director.core.voxel;

import com.director.core.voxel.VoxelGraphic.Pose;
import com.director.timeline.model.TimelineInterpolation;
import java.util.*;

/** Immutable, self-contained source. Key times are relative to the start of the template. */
public record VoxelAsset(UUID id, String name, Kind kind, VoxelGraphic graphic, float duration,
                         VoxelEffects effects, List<Key> keys, boolean favorite, String category, VoxelGrid grid) {
    public enum Kind { GRAPHIC, ANIMATION, STYLE }
    public record Key(float time, Pose pose, TimelineInterpolation interpolation,VoxelChannels channels) {
        public Key(float time,Pose pose,TimelineInterpolation interpolation) {
            this(time,pose,interpolation,VoxelChannels.ALL);
        }
        public Key {
            if (channels==null) channels=VoxelChannels.ALL;
            if (!(time >= 0) || pose == null || interpolation == null) throw new IllegalArgumentException();
        }
    }

    public VoxelAsset {
        Objects.requireNonNull(id);
        Objects.requireNonNull(effects);
        Objects.requireNonNull(graphic);
        if (grid==null) grid=VoxelGrid.defaults(graphic);
        Objects.requireNonNull(kind);
        name = name.strip().replace((char)0,' ').strip();
        category = category.replace((char)0,' ').strip();
        if (name.isEmpty() || name.length()>256 || category.length()>96 || !(duration>0 && Float.isFinite(duration))
                || kind == Kind.STYLE && (graphic.image()!=null || graphic.structure()!=null))
            throw new IllegalArgumentException();
        keys = List.copyOf(keys);
        if (keys.size()>4096 || kind!=Kind.ANIMATION && !keys.isEmpty()) throw new IllegalArgumentException();
        float last = -1;
        for (var key:keys) {
            if (key.time() <= last || key.time()>duration) throw new IllegalArgumentException();
            last = key.time();
        }
    }

    public static List<VoxelAsset> checked(List<VoxelAsset> assets) {
        var ids = new HashSet<UUID>();
        if (assets.size()>512) throw new IllegalArgumentException();
        for (var asset:assets) if (!ids.add(asset.id)) throw new IllegalArgumentException();
        return List.copyOf(assets);
    }

    public static VoxelAsset capture(VoxelClip clip, Kind kind, String name) {
        var g = clip.graphic();
        boolean motion = kind == Kind.ANIMATION;
        List<Key> keys = new ArrayList<>();
        if (motion) for (var item:clip.getClipKeyframes()) {
            var key = (VoxelKeyframe)item;
            keys.add(new Key(key.getTime()-clip.getStartTime(),key.value(),key.getInterpolation(),key.channels()));
        }
        return new VoxelAsset(UUID.randomUUID(), name, kind, motion ? g : g.withPoses(g.from(),g.from()),
                motion ? clip.getEndTime()-clip.getStartTime() : 5, motion ? clip.effects() : VoxelEffects.NONE,
                keys, false, "",clip.grid());
    }

    public VoxelAsset metadata(UUID uuid, String label, boolean star, String group) {
        return new VoxelAsset(uuid,label,kind,graphic,duration,effects,keys,star,group,grid);
    }

    public VoxelGraphic applyTo(VoxelGraphic target) {
        if (kind!=Kind.STYLE) return graphic.withPoses(target.from(),target.to());
        if (target.structure()!=null || target.image()!=null) throw new IllegalArgumentException();
        return graphic.edit(target.text(),graphic.style(),graphic.depth(),graphic.material(),graphic.finish(),
                target.from(),target.to(),target.anchor()).withPalette(graphic.palette(),graphic.weights())
                .withLayers(graphic.layers()).withPivot(target.pivot());
    }

    private Pose relocate(Pose pose, Pose anchor) {
        var origin = graphic.from();
        if (origin.equals(anchor)) return pose;
        return new Pose(anchor.x()+(pose.x()-origin.x()),anchor.y()+(pose.y()-origin.y()),
                anchor.z()+(pose.z()-origin.z()),pose.yaw(),pose.scale(),pose.pitch(),pose.roll(),pose.scaleY(),pose.scaleZ());
    }

    public VoxelClip instantiate(float start, Pose anchor, boolean linked) {
        if (!(start>=0 && Float.isFinite(start+duration) && start+duration>start) || kind==Kind.STYLE)
            throw new IllegalArgumentException();
        var clip = new VoxelClip(name,start,start+duration,grid.snap(graphic.withPoses(
                relocate(graphic.from(),anchor),relocate(graphic.to(),anchor))));
        clip.setGrid(grid);
        clip.setEffects(effects);
        float last = -1;
        for (var key:keys) {
            float time = start+key.time;
            if (time<=last) throw new IllegalArgumentException();
            var frame = new VoxelKeyframe(time,grid.snap(graphic,relocate(key.pose,anchor)));
            frame.setInterpolation(key.interpolation);
            frame.setChannels(key.channels);
            clip.addKeyframe(frame);
            last = time;
        }
        if (linked) clip.bindAsset(id);
        return clip;
    }
}
