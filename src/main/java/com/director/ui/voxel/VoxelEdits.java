package com.director.ui.voxel;

import com.director.core.voxel.*;
import com.director.timeline.model.*;
import com.director.ui.timeline.commands.*;
import java.io.IOException;
import java.util.*;

/** Build the entire edit before executing. Failed validation leaves every instance untouched. */
public final class VoxelEdits {
    private VoxelEdits() {}

    public static List<VoxelClip> scene(TimelineModel model) {
        return model.getTracks().stream().filter(t -> t.getType()==TrackType.VOXEL)
                .flatMap(t -> t.getClips().stream()).filter(VoxelClip.class::isInstance)
                .map(VoxelClip.class::cast).toList();
    }

    public static List<VoxelClip> linked(TimelineModel model, UUID id) {
        return scene(model).stream().filter(c -> id.equals(c.sourceAsset())).toList();
    }

    private record Instance(VoxelClip clip, VoxelGraphic shape, UUID link, Map<UUID,VoxelGraphic.Pose> poses) {
        Instance(VoxelClip clip,VoxelGraphic shape,UUID link) { this(clip,shape,link,Map.of()); }
        Instance(VoxelClip clip) { this(clip,clip.graphic(),clip.sourceAsset()); }
        void install() {
            if (clip.graphic()!=shape) clip.setGraphic(shape);
            clip.bindAsset(link);
            if (!poses.isEmpty()) for (var item:clip.getClipKeyframes()) {
                var pose=poses.get(item.getId());
                if (pose!=null) ((VoxelKeyframe)item).setValue(pose);
            }
        }
    }

    public static TimelineCommand change(TimelineModel model,String label,List<VoxelAsset> library,
                                         List<VoxelClip> targets,VoxelAsset asset,boolean link) {
        var old = model.getVoxelAssets();
        var next = VoxelAsset.checked(library);
        if (link && (asset==null || asset.kind()==VoxelAsset.Kind.STYLE || !next.contains(asset)))
            throw new IllegalArgumentException();
        var before = new ArrayList<Instance>();
        var after = new ArrayList<Instance>();
        for (var clip:targets) {
            var track = model.findTrackForClip(clip);
            if (track==null || track.isLocked()) throw new IllegalArgumentException();
            var graphic = asset==null ? clip.graphic() : asset.applyTo(clip.graphic());
            var id = link ? asset.id() : null;
            if (!graphic.equals(clip.graphic()) || !Objects.equals(clip.sourceAsset(),id)) {
                var oldKeys=new HashMap<UUID,VoxelGraphic.Pose>();
                var newKeys=new HashMap<UUID,VoxelGraphic.Pose>();
                var grid=clip.grid();
                if (asset!=null && grid.mode()==VoxelGrid.Mode.WORLD && (graphic.width()!=clip.graphic().width()
                        || graphic.height()!=clip.graphic().height() || graphic.depth()!=clip.graphic().depth()
                        || !java.util.Objects.equals(graphic.pivot(),clip.graphic().pivot()) || graphic.anchor()!=clip.graphic().anchor())) {
                    graphic=grid.snap(graphic);
                    for (var item:clip.getClipKeyframes()) {
                        var pose=((VoxelKeyframe)item).value();
                        oldKeys.put(item.getId(),pose);
                        newKeys.put(item.getId(),grid.snap(graphic,pose));
                    }
                }
                before.add(new Instance(clip,clip.graphic(),clip.sourceAsset(),oldKeys));
                after.add(new Instance(clip,graphic,id,newKeys));
            }
        }
        if (before.isEmpty() && old.equals(next)) return null;
        return new StateChangeCommand(model,label,
                () -> { model.setVoxelAssets(old); before.forEach(Instance::install); },
                () -> { model.setVoxelAssets(next); after.forEach(Instance::install); });
    }

    public static TimelineCommand visibility(TimelineModel model,String label,List<VoxelClip> targets,boolean hidden) {
        var changed=targets.stream().filter(c -> c.hidden()!=hidden).toList();
        if (changed.isEmpty()) return null;
        for (var c:changed) if (model.findTrackForClip(c)==null || c.getParentTrack().isLocked())
            throw new IllegalArgumentException();
        return new StateChangeCommand(model,label,() -> changed.forEach(c -> c.setHidden(!hidden)),
                () -> changed.forEach(c -> c.setHidden(hidden)));
    }

    public static TimelineCommand palette(TimelineModel model,String label,List<VoxelClip> targets,
                                          List<VoxelStructure.State> blocks,List<Integer> weights) {
        var before = new ArrayList<Instance>();
        var after = new ArrayList<Instance>();
        for (var clip:targets) {
            var track = model.findTrackForClip(clip);
            var g = clip.graphic();
            if (track==null || track.isLocked() || g.image()!=null
                    || g.structure()!=null && g.structure().geometry()==null) throw new IllegalArgumentException();
            var changed = g.withPalette(blocks,weights);
            if (changed.equals(g)) continue;
            before.add(new Instance(clip));
            after.add(new Instance(clip,changed,null));
        }
        if (before.isEmpty()) return null;
        return new StateChangeCommand(model,label,() -> before.forEach(Instance::install),() -> after.forEach(Instance::install));
    }

    public static TimelineCommand delete(TimelineModel model,String label,List<VoxelClip> targets) {
        var old = new LinkedHashMap<TimelineTrack,List<TimelineClip>>();
        var next = new LinkedHashMap<TimelineTrack,List<TimelineClip>>();
        for (var clip:targets) {
            var track = model.findTrackForClip(clip);
            if (track==null || track.isLocked()) throw new IllegalArgumentException();
            old.computeIfAbsent(track,t -> List.copyOf(t.getClips()));
        }
        old.forEach((t,list) -> next.put(t,list.stream().filter(c -> !targets.contains(c)).toList()));
        return new StateChangeCommand(model,label,
                () -> { old.forEach(TimelineTrack::replaceClips); model.markDurationDirtyAndReconcile(); },
                () -> { next.forEach(TimelineTrack::replaceClips); model.clearSelection(); model.markDurationDirtyAndReconcile(); });
    }

    public static TimelineCommand local(VoxelAssetFiles files,List<VoxelAsset> values,String label) {
        var before = files.items();
        var after = VoxelAsset.checked(values);
        return new TimelineCommand() {
            private Result write(List<VoxelAsset> expected,List<VoxelAsset> target) {
                if (!files.items().equals(expected)) return Result.REJECTED;
                try {
                    files.save(target);
                    return Result.APPLIED;
                } catch (IOException | RuntimeException failure) {
                    return Result.REJECTED;
                }
            }
            public Result executeResult() { return write(before,after); }
            public Result undoResult() { return write(after,before); }
            public void execute() { executeResult(); }
            public void undo() { undoResult(); }
            public String getDescription() { return label; }
        };
    }
}
