package com.director.ui.properties.adapters;

import com.director.core.container.commands.DeleteWorldBlocksCommand;
import com.director.core.container.commands.PlaceVoxelCommand;
import com.director.core.voxel.VoxelClip;
import com.director.timeline.model.TimelineModel;
import com.director.ui.timeline.commands.TimelineCommand;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import imgui.ImGui;
import imgui.flag.ImGuiWindowFlags;
import static com.director.ui.properties.adapters.VoxelPropertyAdapter.tr;

/** Only a confirmed, unchanged preview may reach the shared undo stack. */
public final class VoxelPlacementDialog {
    private boolean unit, overwrite, convert, accepted;
    private PlaceVoxelCommand plan;
    private VoxelClip owner;
    private java.util.List<String> materials = java.util.List.of();
    private VoxelClip snapshot;
    private VoxelClip targetSnapshot;
    private boolean incoming;
    private float time;
    private String error;
    private static VoxelClip visible;
    private static PlaceVoxelCommand frame;

    public static void clearPreview() {
        visible = null;
        frame = null;
    }

    public static PlaceVoxelCommand consume(VoxelClip clip) {
        if (visible != clip) return null;
        var result = frame;
        frame = null;
        visible = null;
        return result;
    }

    private void refresh(VoxelClip clip) {
        clearPreview();
        plan = null;
        materials = java.util.List.of();
        error = null;
        accepted = false;
        try {
            var next = new PlaceVoxelCommand(clip,time,unit,overwrite,convert);
            var counts = new java.util.LinkedHashMap<net.minecraft.block.BlockState,Integer>();
            next.targets().values().forEach(state -> counts.merge(state,1,Integer::sum));
            materials = counts.entrySet().stream()
                    .sorted(java.util.Map.Entry.<net.minecraft.block.BlockState,Integer>comparingByValue().reversed())
                    .map(entry -> entry.getValue()+" × "+entry.getKey()).toList();
            plan = next;
        } catch (IllegalArgumentException e) {
            error = tr("placementLimit");
        } catch (RuntimeException e) {
            error = com.director.i18n.DirectorI18n.translate(DeleteWorldBlocksCommand.errorKey(e));
        }
    }

    static boolean usesFaceMaterials(VoxelClip clip) {
        var g = clip.graphic();
        return g.structure()==null && g.image()==null && g.layers()==null && g.palette()==null
                && (g.finish().side()!=g.material() || g.finish().back()!=g.material());
    }

    public void render(TimelineModel model, VoxelClip clip) {
        String title = tr("place")+"###VoxelPlacement";
        ImGui.separator();
        boolean excluded = !clip.getParentTrack().isSolo() && model.getTracks().stream().anyMatch(t ->
                t.getType()==clip.getParentTrack().getType() && t.isSolo() && t.isVisible() && !t.isMuted());
        var pose=clip.sample(model.getCurrentTime());
        if (!com.director.core.voxel.VoxelGrid.aligned(clip.graphic(),pose) || !pose.unit()
                || pose.pitch()!=0 || pose.roll()!=0 || com.director.core.voxel.VoxelMorph.active(clip,model.getCurrentTime()))
            ImGui.textWrapped(tr("gridPlace"));
        boolean unavailable = clip.hidden() || excluded || VoxelAnimationPreview.forClip(clip)!=null
                || VoxelAnimationPreview.geometryFor(clip)!=null
                || com.director.client.gizmo.GizmoManager.get().isDraggingHandle()
                || model.isPlaying() || model.isScrubbing() || model.getCurrentTime()<clip.getStartTime()
                || model.getCurrentTime()>=clip.getEndTime() || !clip.getParentTrack().isVisible() || clip.getParentTrack().isMuted();
        ImGui.beginDisabled(unavailable);
        boolean place = ImGui.button(tr("place"));
        boolean make = ImGui.button(tr("convert"));
        ImGui.endDisabled();
        if (place || make) {
            clearPreview();
            owner = clip;
            convert = make;
            unit = overwrite = false;
            time = model.getCurrentTime();
            snapshot = clip.snapshot();
            var target = com.director.core.voxel.VoxelMorph.target(clip);
            targetSnapshot = target == null ? null : target.snapshot();
            incoming = com.director.core.voxel.VoxelMorph.incoming(clip);
            refresh(clip);
            ImGui.openPopup(title);
        }
        if (!ImGui.beginPopupModal(title, ImGuiWindowFlags.AlwaysAutoResize)) {
            if (visible == clip) clearPreview();
            plan = null;
            owner = targetSnapshot = snapshot = null;
            return;
        }
        try {
            var target = com.director.core.voxel.VoxelMorph.target(clip);
            if (owner!=clip || unavailable || (target == null ? targetSnapshot != null : !target.hasSameStateAs(targetSnapshot))
                    || incoming != com.director.core.voxel.VoxelMorph.incoming(clip)
                    || snapshot == null || time != model.getCurrentTime() || !clip.hasSameStateAs(snapshot)
                    || model.isPlaying() || model.isScrubbing() || clip.getParentTrack().isLocked()
                    || com.director.export.video.VideoExportManager.getInstance().isExporting()) {
                close();
                return;
            }
            ImGui.textUnformatted(tr(convert ? "convert" : "place")+" · "+time+" s");
            ImGui.textUnformatted(tr("placementHint"));
            if (usesFaceMaterials(clip) || target!=null && usesFaceMaterials(target))
                ImGui.textColored(1f,.75f,.35f,1f,tr("facePlacementHint"));
            if (ImGui.checkbox(tr("unit"),unit)) { unit=!unit; refresh(clip); }
            if (ImGui.checkbox(tr("overwrite"),overwrite)) { overwrite=!overwrite; refresh(clip); }
            if (ImGui.button(tr("refresh"))) refresh(clip);
            if (plan != null) {
                visible = clip;
                frame = plan;
                ImGui.textUnformatted(plan.dimension()+" · "+plan.name());
                ImGui.textUnformatted(tr("targets")+" "+plan.targets().size()+"    "+tr("replaced")+" "+plan.replaced()
                        +"    "+tr("skipped")+" "+plan.skipped().size());
                if (ImGui.treeNode(tr("placementDetails"))) {
                    if (ImGui.beginChild("##voxelMaterials",0,com.director.ui.theme.UITheme.scaled(140f),true)) {
                        plan.reasons().forEach((reason,n) -> ImGui.textUnformatted(tr("skip"+reason.name())+" × "+n));
                        for (var line : materials) ImGui.textWrapped(line);
                    }
                    ImGui.endChild();
                    ImGui.treePop();
                }
                if (plan.targets().isEmpty()) ImGui.textUnformatted(tr("noCells"));
                else {
                    ImGui.textColored(1f,.55f,.22f,1f,tr("placeWarning"));
                    if (ImGui.checkbox(tr("accept"),accepted)) accepted=!accepted;
                    ImGui.beginDisabled(!accepted);
                    boolean confirm = ImGui.button(tr("confirm"));
                    ImGui.endDisabled();
                    if (confirm && accepted) {
                        if (TimelineCommandBridge.execute(plan)==TimelineCommand.Result.APPLIED) {
                            close();
                            return;
                        }
                        plan = null;
                        frame = null;
                        error = tr("refused");
                    }
                }
            }
            if (error != null) ImGui.textUnformatted(error);
            if (ImGui.button(tr("cancel"))) close();
        } finally { ImGui.endPopup(); }
    }

    private void close() {
        plan = frame = null;
        owner = targetSnapshot = visible = snapshot = null;
        ImGui.closeCurrentPopup();
    }
}
