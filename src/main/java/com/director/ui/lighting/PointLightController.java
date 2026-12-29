package com.director.ui.lighting;

import com.director.client.gizmo.*;
import com.director.client.input.DirectorInputSystem;
import com.director.core.DirectorServices;
import com.director.lighting.*;
import com.director.lighting.PointLightRuntime;
import com.director.timeline.model.TimelineModel;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import org.lwjgl.glfw.GLFW;
import java.util.List;
import java.util.Objects;

public final class PointLightController {
    private static final PointLightController INSTANCE=new PointLightController();
    private boolean active, placing, aimPicking, leftDown, rightDown;
    private TimelineModel owner;
    private ClientWorld world;
    private long revision;
    private PointLight dragBefore;
    private LightKeyframe dragKey;
    private LightTimelineClip dragClip;
    private boolean dragCreatedKey;
    private LightType placementType=LightType.POINT;
    private boolean placementSpotlight;
    private final java.util.ArrayList<LightPoint> draft=new java.util.ArrayList<>();
    private int anchorIndex=-1;
    // Phase 2.10-C (LS-02): Prevent next-frame auto-reactivation after explicit ESC/stop/tool-switch
    private boolean dismissedUntilSelectionChange;
    private Object dismissedSelectionPayload;
    // Phase 2.10-C (LS-05): Skip redundant Gizmo box/pivot updates when target has not moved
    private Vec3d lastGizmoPos;
    // Phase 2.10-C: Live world placement drop-point preview
    private Vec3d placementPreviewPos;
    private boolean placementPreviewValid;

    public LightType placementType() { return placementType; }
    public boolean isPlacementSpotlight() { return placing && placementSpotlight; }
    public List<LightPoint> draft() { return List.copyOf(draft); }
    public int selectedAnchorIndex() { return anchorIndex; }
    public Vec3d placementPreviewPos() { return active && placing && placementPreviewValid ? placementPreviewPos : null; }
    public boolean isPlacementPreviewValid() { return active && placing && placementPreviewValid; }
    public static PointLightController get() { return INSTANCE; }
    private PointLightController() {}
    public boolean isActive() { return active; }
    public boolean isPlacing() { return placing; }
    public boolean isAimPicking() { return active && aimPicking; }

    /**
     * Phase 2.10-C (LS-01 / LS-02 / LS-04): Pure predicate governing whether world light editing
     * may auto-activate from an existing light selection without stealing another world tool or
     * re-attaching after explicit dismissal.
     */
    public static boolean canAutoActivate(
            boolean directorScreenOpen,
            boolean exporting,
            boolean gizmoDragging,
            boolean otherToolOwnsGizmo,
            boolean nonSelectionToolActive,
            boolean placingActor,
            boolean draggingActor,
            boolean pickingCameraTarget,
            boolean hasSelectedLight,
            boolean multiSelected,
            boolean dismissedForCurrentSelection) {
        return directorScreenOpen
                && !exporting
                && !gizmoDragging
                && !otherToolOwnsGizmo
                && !nonSelectionToolActive
                && !placingActor
                && !draggingActor
                && !pickingCameraTarget
                && hasSelectedLight
                && !multiSelected
                && !dismissedForCurrentSelection;
    }

    /** Exact drop-point formula shared by placement preview and commit. */
    public static Vec3d computePlacementPosition(Vec3d hitPos, Vec3d faceNormal) {
        if (hitPos == null) return null;
        Vec3d n = faceNormal != null ? faceNormal : Vec3d.ZERO;
        return hitPos.add(n.multiply(0.35));
    }

    private void clearDismissal() {
        dismissedUntilSelectionChange = false;
        dismissedSelectionPayload = null;
    }

    private void clearPlacementPreview() {
        placementPreviewPos = null;
        placementPreviewValid = false;
    }

    private static Object currentSelectionPayload() {
        return DirectorServices.isInitialized()
                ? DirectorServices.get().uiSelection().getSelectionPayload() : null;
    }

    private boolean isOtherWorldToolActive() {
        String activeNonSel = com.director.ui.tools.ToolRegistry.get().getActiveNonSelectionToolId();
        if (activeNonSel != null && !com.director.ui.tools.ToolRegistry.SCENE_SELECT_TOOL_ID.equals(activeNonSel)) return true;
        if (com.director.ui.actor.selection.ActorSelectionHub.isPlacingActor()) return true;
        if (com.director.ui.actor.placement.ActorWorldDragPlacer.getInstance().isDragging()) return true;
        if (com.director.ui.camera.path.CameraLookAtTargetPicker.getInstance().isPicking()) return true;
        var gm = GizmoManager.get();
        return gm.isActive() && !ownsGizmo();
    }

    /** Result of a world ray-pick against visible lights or line-light anchors. */
    public record LightPickHit(PointLight light, int anchorIndex, double distanceSq) {}

    /** Picks the nearest visible light or line-light anchor along {@code (origin, dir)} (used by SceneObjectPickController). */
    public LightPickHit pickLightOrAnchor(Vec3d origin, Vec3d dir) {
        TimelineModel model = PointLightEditor.model();
        if (model == null || origin == null || dir == null) return null;
        var activeClipIds = new java.util.HashSet<java.util.UUID>();
        float currentTime = model.getCurrentTime();
        for (var activeClip : LightTimelineSampler.activeClips(model, currentTime)) {
            activeClipIds.add(activeClip.lightId());
        }
        Object selPayload = DirectorServices.isInitialized()
                ? DirectorServices.get().uiSelection().getSelectionPayload() : null;
        PointLight currentSelected = PointLightEditor.selected();
        var selIds = PointLightEditor.selectedIds(model);

        PointLight nearest = null;
        int nearestAnchor = -1;
        double bestDistSq = Double.POSITIVE_INFINITY;
        Vec3d rayEnd = origin.add(dir.multiply(256.0));
        for (PointLight asset : model.getPointLights()) {
            boolean isSel = selIds.contains(asset.id()) || (currentSelected != null && currentSelected.id().equals(asset.id()));
            if (!isSel && !PointLightMarkerRenderer.shouldRenderLightMarker(asset, currentSelected, activeClipIds)) continue;
            if (asset.rig().actorId() != null) continue;
            PointLight candidate = LightEditContext.resolveEffectiveLight(model, asset.id(), selPayload, currentTime);
            if (candidate == null) continue;
            var points = candidate.type() == LightType.LINE
                    ? LightGeometry.vertices(candidate)
                    : List.of(new LightPoint(candidate.x(), candidate.y(), candidate.z()));
            for (int i = 0; i < points.size(); i++) {
                var vertex = points.get(i);
                Vec3d p = new Vec3d(vertex.x(), vertex.y(), vertex.z());
                var hit = markerBox(p).raycast(origin, rayEnd);
                if (hit.isPresent()) {
                    double d = hit.get().squaredDistanceTo(origin);
                    if (d < bestDistSq) {
                        bestDistSq = d;
                        nearest = candidate;
                        nearestAnchor = candidate.type() == LightType.LINE ? i : -1;
                    }
                }
            }
        }
        return nearest != null ? new LightPickHit(nearest, nearestAnchor, bestDistSq) : null;
    }

    /** Selects a light (or specific line-light anchor) from world picking, highlights its timeline clip, and attaches its Gizmo. */
    public void selectFromWorld(PointLight target, int anchorIdx) {
        if (target == null) return;
        clearDismissal();
        PointLightParameterEditing.finish();
        finishDrag();
        enter();
        placing = false;
        aimPicking = false;
        draft.clear();
        clearPlacementPreview();

        TimelineModel model = PointLightEditor.model();
        Object payload = currentSelectionPayload();
        if (!(payload instanceof LightKeyframe key && key.value().id().equals(target.id()))) {
            LightTimelineClip matchingClip = findHighlightClipForLight(model, target.id());
            if (matchingClip != null && model != null && DirectorServices.isInitialized()) {
                PointLightEditor.clearMultiSelection();
                model.selectItem(matchingClip, false);
                DirectorServices.get().uiSelection().setSelection(com.director.ui.selection.SelectionType.CLIP, matchingClip);
            } else {
                select(target);
            }
        }
        anchorIndex = target.type() == LightType.LINE ? anchorIdx : -1;
        attach(target);
    }

    private static LightTimelineClip findHighlightClipForLight(TimelineModel model, java.util.UUID lightId) {
        if (model == null || lightId == null) return null;
        float now = model.getCurrentTime();
        for (var activeClip : LightTimelineSampler.activeClips(model, now)) {
            if (lightId.equals(activeClip.lightId())) {
                return activeClip;
            }
        }
        var refs = LightEditContext.findReferencingClips(model, lightId);
        return refs.isEmpty() ? null : refs.getFirst().clip();
    }

    public void startAimPicking() {
        clearDismissal();
        PointLightParameterEditing.finish();
        finishDrag();
        enter();
        placing = false;
        aimPicking = true;
        draft.clear();
        clearPlacementPreview();
    }
    public void cancelAimPicking() {
        aimPicking = false;
    }
    public void startPlacement() { startPlacement(LightType.POINT); }
    public void startSpotlightPlacement() {
        startPlacement(LightType.POINT);
        placementSpotlight = true;
    }
    public void startPlacement(LightType type) {
        clearDismissal();
        PointLightParameterEditing.finish();finishDrag();enter();placing=true;aimPicking=false;placementType=type;placementSpotlight=false;draft.clear();anchorIndex=-1;
        clearPlacementPreview();
        if(ownsGizmo()) { GizmoManager.get().deactivate(); lastGizmoPos = null; }
    }
    private void enter() {
        if (!active) {
            com.director.ui.actor.pose.ActorAnimationEditingLifecycle.cancelTransientWork();
            var actorGizmo=com.director.ui.actor.gizmo.ActorGizmoController.getInstance();
            if(actorGizmo.isDragging()) actorGizmo.cancelGizmoDrag();
            if (!GizmoManager.get().isActive() || ownsGizmo()) {
                GizmoManager.get().deactivate();
            }
            lastGizmoPos = null;
            active=true;
            owner=PointLightEditor.model(); world=MinecraftClient.getInstance().world;
            revision=owner==null?0:owner.getActorEditContextRevision();
            // Seed button state: the panel click that enters this mode must not select the world.
            var client=MinecraftClient.getInstance();
            leftDown=down(client,GLFW.GLFW_MOUSE_BUTTON_LEFT); rightDown=down(client,GLFW.GLFW_MOUSE_BUTTON_RIGHT);
        }
    }
    public void select(PointLight light) {
        clearDismissal();
        finishDrag(); enter(); placing=false; aimPicking=false; draft.clear(); clearPlacementPreview(); anchorIndex=-1; PointLightEditor.select(light); attach(light);
    }
    public void inspectTimeline() {
        clearDismissal();
        finishDrag();stop();clearDismissal();enter();placing=false;aimPicking=false;draft.clear();clearPlacementPreview();anchorIndex=-1;
        var light=PointLightEditor.selected();if(light!=null) attach(light);
    }

    /**
     * Phase 2.10-C (LS-02): Hierarchical ESC handling separating:
     * 1) cancel aim picking -> 2) cancel placement/draft -> 3) cancel active Gizmo drag -> 4) exit light editing.
     */
    public void handleEscape() {
        if (!active) return;
        PointLightParameterEditing.cancelAll();
        if (aimPicking) {
            aimPicking = false;
            return;
        }
        if (placing) {
            placing = false;
            placementSpotlight = false;
            draft.clear();
            clearPlacementPreview();
            PointLight sel = PointLightEditor.selected();
            if (sel == null) {
                stop();
            } else {
                attach(sel);
            }
            return;
        }
        if (dragBefore != null) {
            cancelDrag();
            return;
        }
        stop();
    }

    public void stop() {
        cancelDrag();PointLightParameterEditing.finish();
        active=false; placing=false; placementSpotlight=false; aimPicking=false; draft.clear(); clearPlacementPreview();
        anchorIndex=-1; owner=null; world=null; lastGizmoPos=null;
        dismissedUntilSelectionChange = true;
        dismissedSelectionPayload = currentSelectionPayload();
        if (ownsGizmo()) GizmoManager.get().deactivate();
    }
    /**
     * Event-driven scene RMB from {@link com.director.mixin.MouseMixin}.
     * Avoids poll edge loss when UI capture was sticky on the press frame.
     */
    public void onSceneRightPress() {
        if (!active) return;
        if (aimPicking) {
            aimPicking = false;
            rightDown = true;
            return;
        }
        if (!placing) return;
        if (com.director.export.video.VideoExportManager.getInstance().isExporting()) return;
        rightDown = true;
        tryPlaceAtCursor();
    }

    public void update() {
        var client=MinecraftClient.getInstance();
        if (client == null || client.world == null) {
            if (active) stop();
            clearDismissal();
            return;
        }
        boolean exporting = com.director.export.video.VideoExportManager.getInstance().isExporting();
        if (!active) {
            Object currentPayload = currentSelectionPayload();
            if (dismissedUntilSelectionChange && !Objects.equals(currentPayload, dismissedSelectionPayload)) {
                clearDismissal();
            }
            TimelineModel m = PointLightEditor.model();
            PointLight selected = PointLightEditor.selected();
            var gm = GizmoManager.get();
            boolean allow = canAutoActivate(
                    client.currentScreen instanceof com.director.ui.DirectorScreen,
                    exporting,
                    gm.isDraggingHandle(),
                    gm.isActive() && !ownsGizmo(),
                    com.director.ui.tools.ToolRegistry.get().hasNonSelectionActiveTool(),
                    com.director.ui.actor.selection.ActorSelectionHub.isPlacingActor(),
                    com.director.ui.actor.placement.ActorWorldDragPlacer.getInstance().isDragging(),
                    com.director.ui.camera.path.CameraLookAtTargetPicker.getInstance().isPicking(),
                    selected != null,
                    m != null && PointLightEditor.isMultiSelected(m),
                    dismissedUntilSelectionChange);
            if (!allow) return;
            enter();
            placing = false;
            aimPicking = false;
            attach(selected);
            return;
        }
        if (owner==null || (owner!=PointLightEditor.model() || owner.getActorEditContextRevision()!=revision) || world!=client.world) {
            stop();
            clearDismissal();
            return;
        }
        // Yield immediately if another world tool claimed ownership (LS-01)
        if (!placing && !aimPicking && dragBefore == null && isOtherWorldToolActive()) {
            stop();
            return;
        }
        boolean left=down(client,GLFW.GLFW_MOUSE_BUTTON_LEFT), right=down(client,GLFW.GLFW_MOUSE_BUTTON_RIGHT);
        if (exporting) {
            if (placing || aimPicking || dragBefore != null) {
                cancelDrag();
                placing = false;
                aimPicking = false;
                draft.clear();
                clearPlacementPreview();
            }
            if (ownsGizmo()) { GizmoManager.get().deactivate(); lastGizmoPos = null; }
            leftDown=left; rightDown=right;
            return;
        }
        PointLight light=PointLightEditor.selected();
        if (!placing && light==null) { stop(); clearDismissal(); return; }
        // LS-04: Suppress single-object Gizmo while multiple lights are selected
        boolean multiSelected = PointLightEditor.isMultiSelected(owner);
        if (multiSelected) {
            if (dragBefore != null) cancelDrag();
            if (ownsGizmo()) { GizmoManager.get().deactivate(); lastGizmoPos = null; }
        } else if (!placing && dragBefore == null && light != null) {
            attach(light);
        }
        if (light==null && ownsGizmo()) { cancelDrag(); GizmoManager.get().deactivate(); lastGizmoPos = null; }
        // Sync edges while blocked so a sticky WantCapture frame cannot permanently eat the press.
        boolean blockScene = DirectorServices.get().imgui().isPointerOverDirectorUi()
                || DirectorServices.get().imgui().isPrimaryWindowTextInputActive();
        if (blockScene) {
            clearPlacementPreview();
            leftDown=left; rightDown=right;
            return;
        }
        if (placing) {
            updatePlacementPreview();
        } else {
            clearPlacementPreview();
        }
        boolean leftPressed=left&&!leftDown;
        boolean rightPressed=right&&!rightDown;
        leftDown=left; rightDown=right;
        if (aimPicking) {
            if (rightPressed) {
                aimPicking = false;
                return;
            }
            if (leftPressed) {
                tryAimAtCursor(light);
                aimPicking = false;
            }
            return;
        }
        // RMB placement is event-driven via onSceneRightPress (MouseMixin); do not also poll-place.
        if(placing && placementType==LightType.LINE && leftPressed) {
            if(draft.size()>=2) { var created=PointLight.createLine(draft);PointLightEditor.change(owner,null,created);select(created); }
            return;
        }
        boolean universalSelectActive = com.director.ui.tools.ToolRegistry.SCENE_SELECT_TOOL_ID.equals(
                com.director.ui.tools.ToolRegistry.get().getActiveNonSelectionToolId());
        if (!universalSelectActive && leftPressed && !GizmoManager.get().isHot() && !GizmoManager.get().isDraggingHandle()) {
            var ray=DirectorInputSystem.computeImGuiRay();
            if (ray==null) return;
            var activeClipIds = new java.util.HashSet<java.util.UUID>();
            float currentTime = owner.getCurrentTime();
            for (var activeClip : LightTimelineSampler.activeClips(owner, currentTime)) {
                activeClipIds.add(activeClip.lightId());
            }
            Object selPayload = com.director.core.DirectorServices.isInitialized()
                    ? com.director.core.DirectorServices.get().uiSelection().getSelectionPayload() : null;
            var selIds = PointLightEditor.selectedIds(owner);
            PointLight nearest=null;int nearestAnchor=-1; double distance=Double.POSITIVE_INFINITY;
            for (PointLight asset:owner.getPointLights()) {
                boolean isSel = selIds.contains(asset.id()) || (light != null && light.id().equals(asset.id()));
                if (!isSel && !PointLightMarkerRenderer.shouldRenderLightMarker(asset, light, activeClipIds)) continue;
                if (asset.rig().actorId() != null) continue;
                PointLight candidate = LightEditContext.resolveEffectiveLight(owner, asset.id(), selPayload, currentTime);
                if (candidate == null) continue;
                var points=candidate.type()==LightType.LINE?LightGeometry.vertices(candidate):List.of(new LightPoint(candidate.x(),candidate.y(),candidate.z()));
                for(int i=0;i<points.size();i++) {
                    var vertex=points.get(i);Vec3d p=new Vec3d(vertex.x(),vertex.y(),vertex.z());
                    var intersection=markerBox(p).raycast(ray.origin(),ray.origin().add(ray.direction().multiply(256)));
                    if(intersection.isPresent()) {
                        double d=intersection.get().squaredDistanceTo(ray.origin());
                        if(d<distance) { distance=d;nearest=candidate;nearestAnchor=candidate.type()==LightType.LINE?i:-1; }
                    }
                }
            }
            if(nearest!=null) {
                var payload=com.director.core.DirectorServices.get().uiSelection().getSelectionPayload();
                if(!(payload instanceof LightKeyframe key && key.value().id().equals(nearest.id()))) select(nearest);
                anchorIndex=nearestAnchor;attach(nearest);
            }
            else { stop(); PointLightEditor.clearMultiSelection(); com.director.core.DirectorServices.get().uiSelection().clearSelection(); }
        }
    }
    /**
     * Phase 2.10-F.1 (F1-04): Authoritative predicate determining whether a world transform Gizmo may be
     * attached/dragged for {@code lightId} at {@code time}. Delegates directly to {@link LightEditContext}
     * so world Gizmo visibility and drag permissions never diverge from the Properties panel.
     */
    public static boolean canAttachTransformGizmo(
            TimelineModel model,
            java.util.UUID lightId,
            Object selectionPayload,
            float time,
            int selectedCount,
            boolean exporting) {
        if (model == null || lightId == null || exporting || selectedCount > 1) return false;
        PointLight asset = model.getPointLight(lightId);
        if (asset == null || asset.rig().actorId() != null) return false;
        if (LightEditContext.isLightGroupLocked(model, asset)) return false;

        var editCtx = LightEditContext.resolveEditContext(model, lightId, selectionPayload, time, selectedCount);
        if (!editCtx.animatableEditable()) {
            return false;
        }
        if (selectionPayload instanceof LightTimelineClip selClip && lightId.equals(selClip.lightId())) {
            if (LightEditContext.isClipEditLocked(model, null, selClip)) return false;
        } else if (selectionPayload instanceof LightKeyframe selKf && lightId.equals(selKf.value().id())) {
            for (var track : model.getTracks()) {
                for (var clip : track.getClips()) {
                    if (clip instanceof LightTimelineClip lc && lc.getClipKeyframes().contains(selKf)) {
                        if (LightEditContext.isClipEditLocked(model, track, lc)) return false;
                    }
                }
            }
        }
        if (!LightEditContext.isPinnedToSelectedKeyframe(model, lightId, selectionPayload, time)) {
            var autoRes = LightEditContext.resolveAutoKeyTarget(model, lightId, selectionPayload, time);
            if (autoRes.status() == LightEditContext.AutoKeyStatus.LOCKED
                    || autoRes.status() == LightEditContext.AutoKeyStatus.AMBIGUOUS) {
                return false;
            }
        }
        return true;
    }

    private void attach(PointLight light) {
        if (light == null || owner == null) {
            if (ownsGizmo()) { GizmoManager.get().deactivate(); lastGizmoPos = null; }
            return;
        }
        Object payload = currentSelectionPayload();
        int selCount = PointLightEditor.selectedIds(owner).size();
        boolean exporting = com.director.export.video.VideoExportManager.getInstance().isExporting();
        if (!canAttachTransformGizmo(owner, light.id(), payload, owner.getCurrentTime(), selCount, exporting)) {
            if (ownsGizmo()) { GizmoManager.get().deactivate(); lastGizmoPos = null; }
            return;
        }
        var gm=GizmoManager.get();
        if (gm.isDraggingHandle()) return;
        Vec3d target = targetPosition(light);
        if (!ownsGizmo()) {
            gm.activate(GizmoType.TRANSFORM,markerBox(target),target);
            gm.getContext().setMode(GizmoMode.TRANSLATE);
            gm.getController().setRotationHandles(List.of());
            gm.getController().setTransformApplier(new PointLightTransformApplier(this));
            lastGizmoPos = target;
        } else if (lastGizmoPos == null || lastGizmoPos.squaredDistanceTo(target) > 1e-10) {
            gm.setTargetBox(markerBox(target));
            gm.setPivot(target);
            lastGizmoPos = target;
        }
    }
    private boolean ownsGizmo() {
        var gm=GizmoManager.get();
        return gm.isActive() && gm.getController()!=null && gm.getController().getTransformApplier() instanceof PointLightTransformApplier;
    }
    boolean beginDrag() {
        PointLightParameterEditing.finish();
        if (!active || owner == null || (owner!=PointLightEditor.model() || owner.getActorEditContextRevision()!=revision) || world!=MinecraftClient.getInstance().world) return false;
        if (PointLightEditor.isMultiSelected(owner)) return false;
        dragKey=null;dragClip=null;dragCreatedKey=false;
        PointLight selected = PointLightEditor.selected();
        if (selected == null) return false;
        var payload=com.director.core.DirectorServices.get().uiSelection().getSelectionPayload();
        float time = owner.getCurrentTime();
        boolean exporting = com.director.export.video.VideoExportManager.getInstance().isExporting();
        if (!canAttachTransformGizmo(owner, selected.id(), payload, time, PointLightEditor.selectedIds(owner).size(), exporting)) {
            return false;
        }
        // LS-03: Only write directly to a selected LightKeyframe when paused AT that keyframe's timestamp;
        // otherwise follow live auto-key target resolution so display and write target stay 100% consistent.
        if (LightEditContext.isPinnedToSelectedKeyframe(owner, selected.id(), payload, time)) {
            LightKeyframe key = (LightKeyframe) payload;
            for(var track:owner.getTracks()) for(var clip:track.getClips())
                if(clip instanceof LightTimelineClip light && light.getClipKeyframes().contains(key)) {
                    if(track.isLocked()) return false;dragKey=key;dragClip=light;
                }
            if(dragClip==null) return false;
            dragBefore = key.value();
            return dragBefore != null;
        }

        // LT-02 / LT-03 / LS-03: Unambiguous auto-keying target resolution when animated clips exist
        var resolution = LightEditContext.resolveAutoKeyTarget(owner, selected.id(), payload, time);
        if (resolution.status() == LightEditContext.AutoKeyStatus.AMBIGUOUS
                || resolution.status() == LightEditContext.AutoKeyStatus.LOCKED) {
            return false;
        }
        if (resolution.status() == LightEditContext.AutoKeyStatus.TARGET) {
            LightTimelineClip activeClip = resolution.clip();
            var existing = activeClip.findKeyframeAt(time, 1e-4f);
            if (existing instanceof LightKeyframe lk) {
                dragKey = lk;
                dragClip = activeClip;
                dragBefore = lk.value();
            } else {
                PointLight rawSampled = activeClip.sample(selected, time);
                PointLight sampled = rawSampled
                        .withRig(selected.rig().withCone(rawSampled.rig().angle(), rawSampled.rig().softness()))
                        .inGroup(selected.group());
                LightKeyframe created = new LightKeyframe(time, sampled);
                activeClip.addKeyframe(created);
                dragKey = created;
                dragClip = activeClip;
                dragCreatedKey = true;
                dragBefore = sampled;
            }
            return true;
        }
        dragBefore = selected;
        return true;
    }
    void move(Vec3d delta) {
        if (dragBefore==null || (owner!=PointLightEditor.model() || owner.getActorEditContextRevision()!=revision) || world!=MinecraftClient.getInstance().world) return;
        var current=dragKey==null?owner.getPointLight(dragBefore.id()):dragKey.value();
        if(current==null || !current.id().equals(PointLightEditor.selected()==null?null: Objects.requireNonNull(PointLightEditor.selected()).id())) return;
        Vec3d p=targetPosition(current).add(delta);
        var next=anchorIndex>=0 && current.type()==LightType.LINE
            ? current.withAnchor(anchorIndex,new LightPoint(p.x,p.y,p.z)) : current.at(p.x,p.y,p.z);
        if(dragKey==null) owner.replacePointLight(current.id(),next);
        else { dragKey.setValue(next); PointLightRuntime.invalidateLogicCache(); }
        PointLightRuntime.update(owner);
        GizmoManager.get().setTargetBox(markerBox(p));
        GizmoManager.get().setPivot(p);
        lastGizmoPos = p;
    }
    void finishDrag() {
        PointLight before=dragBefore;dragBefore=null;
        boolean created = dragCreatedKey; dragCreatedKey = false;
        if(dragKey!=null) {
            var key=dragKey;var clip=dragClip;dragKey=null;dragClip=null;
            if(before!=null && owner==PointLightEditor.model() && owner.getActorEditContextRevision()==revision
                && world==MinecraftClient.getInstance().world && clip!=null && LightLifecycle.containsClip(owner,clip)
                && clip.getClipKeyframes().contains(key)) {
                var after=key.value();var model=owner;
                if (created) {
                    clip.removeKeyframe(key.getId());
                    if (!before.equals(after)) {
                        com.director.ui.timeline.commands.TimelineCommandBridge.execute(
                                new com.director.ui.timeline.commands.StateChangeCommand(model, "Auto-key move light",
                                        () -> {
                                            clip.removeKeyframe(key.getId());
                                            PointLightParameterEditing.clearStaleKeyframeSelection(key);
                                            PointLightRuntime.invalidateLogicCache();
                                            PointLightRuntime.update(model);
                                        },
                                        () -> {
                                            key.setValue(after);
                                            clip.addKeyframe(key);
                                            PointLightRuntime.invalidateLogicCache();
                                            PointLightRuntime.update(model);
                                        }));
                        model.selectItem(key, false);
                        com.director.core.DirectorServices.get().uiSelection().setSelection(com.director.ui.selection.SelectionType.KEYFRAME, key);
                    } else {
                        PointLightRuntime.invalidateLogicCache();
                        PointLightRuntime.update(model);
                    }
                } else if (!before.equals(after)) {
                    com.director.ui.timeline.commands.TimelineCommandBridge.execute(new com.director.ui.timeline.commands.StateChangeCommand(model,"Move light keyframe",
                        () -> {key.setValue(before);PointLightRuntime.invalidateLogicCache();PointLightRuntime.update(model);},
                        () -> {key.setValue(after);PointLightRuntime.invalidateLogicCache();PointLightRuntime.update(model);}));
                }
            }
            return;
        }
        if (before!=null && owner!=null && owner==PointLightEditor.model() && owner.getActorEditContextRevision()==revision && world==MinecraftClient.getInstance().world)
            PointLightEditor.change(owner,before,owner.getPointLight(before.id()));
    }
    public void cancelDrag() {
        PointLight before=dragBefore;dragBefore=null;
        boolean created = dragCreatedKey; dragCreatedKey = false;
        if(dragKey!=null) {
            if(before!=null && owner==PointLightEditor.model() && owner.getActorEditContextRevision()==revision && dragClip!=null
                && LightLifecycle.containsClip(owner,dragClip) && dragClip.getClipKeyframes().contains(dragKey)) {
                if (created) dragClip.removeKeyframe(dragKey.getId());
                else dragKey.setValue(before);
                PointLightRuntime.invalidateLogicCache();
            }
            dragKey=null;dragClip=null;PointLightParameterEditing.finish();PointLightRuntime.update(owner);return;
        }
        if (before!=null && owner!=null && owner==PointLightEditor.model() && owner.getActorEditContextRevision()==revision && world==MinecraftClient.getInstance().world) {
            // A timeline reset/deletion must never resurrect an obsolete light.
            if(owner.getPointLight(before.id())!=null) owner.replacePointLight(before.id(),before);
            PointLightRuntime.update(owner);
        }
    }
    private Vec3d targetPosition(PointLight light) {
        if (dragBefore == null && owner != null) {
            Object payload = com.director.core.DirectorServices.isInitialized()
                    ? com.director.core.DirectorServices.get().uiSelection().getSelectionPayload() : null;
            PointLight effective = LightEditContext.resolveEffectiveLight(owner, light.id(), payload, owner.getCurrentTime());
            if (effective != null) light = effective;
        }
        if(anchorIndex>=0 && light.type()==LightType.LINE && anchorIndex<light.anchors().size()) {
            var p=light.anchors().get(anchorIndex);return new Vec3d(light.x()+p.x(),light.y()+p.y(),light.z()+p.z());
        }
        return position(light);
    }
    private void tryAimAtCursor(PointLight selected) {
        if (selected == null || owner == null) return;
        if (LightEditContext.isLightGroupLocked(owner, selected)) return;
        var hit = DirectorInputSystem.raycastFromImGui();
        if (hit == null || hit.getType() != HitResult.Type.BLOCK) return;

        var payload = com.director.core.DirectorServices.get().uiSelection().getSelectionPayload();
        float time = owner.getCurrentTime();
        PointLight effective = LightEditContext.resolveEffectiveLight(owner, selected.id(), payload, time);
        if (effective == null) return;
        float[] yawPitch = PointLightMarkerRenderer.computeAimYawPitch(position(effective), hit.getPos());
        if (yawPitch == null) return;
        PointLight aimed = effective.area(effective.width(), effective.height(), yawPitch[0], yawPitch[1]);
        if (aimed.equals(effective)) return;

        if (LightEditContext.isPinnedToSelectedKeyframe(owner, selected.id(), payload, time)) {
            LightKeyframe lk = (LightKeyframe) payload;
            for (var track : owner.getTracks()) for (var clip : track.getClips()) {
                if (clip instanceof LightTimelineClip lc && lc.getClipKeyframes().contains(lk) && !track.isLocked()) {
                    PointLightParameterEditing.previewKey(owner, lc, lk, aimed);
                    PointLightParameterEditing.finish();
                    return;
                }
            }
            return;
        }
        var resolution = LightEditContext.resolveAutoKeyTarget(owner, selected.id(), payload, time);
        if (resolution.status() == LightEditContext.AutoKeyStatus.AMBIGUOUS
                || resolution.status() == LightEditContext.AutoKeyStatus.LOCKED) {
            return;
        }
        if (resolution.status() == LightEditContext.AutoKeyStatus.TARGET) {
            PointLightParameterEditing.previewAutoKey(owner, resolution.track(), resolution.clip(), time, aimed);
            PointLightParameterEditing.finish();
            return;
        }
        PointLightEditor.change(owner, selected, selected.area(selected.width(), selected.height(), yawPitch[0], yawPitch[1]));
    }

    private void updatePlacementPreview() {
        var hit = DirectorInputSystem.raycastFromImGui();
        if (hit == null || hit.getType() != HitResult.Type.BLOCK) {
            clearPlacementPreview();
            return;
        }
        placementPreviewPos = computePlacementPosition(hit.getPos(), Vec3d.of(hit.getSide().getVector()));
        placementPreviewValid = placementPreviewPos != null;
    }

    private void tryPlaceAtCursor() {
        var hit=DirectorInputSystem.raycastFromImGui();
        if (hit==null || hit.getType()!=HitResult.Type.BLOCK) return;
        Vec3d p=computePlacementPosition(hit.getPos(), Vec3d.of(hit.getSide().getVector()));
        if (p == null) return;
        if(placementType==LightType.LINE) {
            if(draft.size()<128 && (draft.isEmpty() || new Vec3d(draft.getLast().x(),draft.getLast().y(),draft.getLast().z()).squaredDistanceTo(p)>1e-6))
                draft.add(new LightPoint(p.x,p.y,p.z));
            return;
        }
        Vec3d n=Vec3d.of(hit.getSide().getVector());
        float surfaceYaw = (float) Math.toDegrees(Math.atan2(n.x, n.z));
        float surfacePitch = (float) -Math.toDegrees(Math.asin(Math.max(-1.0, Math.min(1.0, n.y))));
        PointLight created = placementType == LightType.AREA
            ? PointLight.createArea(p.x, p.y, p.z, surfaceYaw, surfacePitch)
            : placementSpotlight
            ? PointLight.createSpotlight(p.x, p.y, p.z, surfaceYaw, surfacePitch)
            : PointLight.create(p.x, p.y, p.z);
        PointLightEditor.change(owner,null,created); select(created);
    }

    private static Box markerBox(Vec3d p) { return new Box(p.x-.25,p.y-.25,p.z-.25,p.x+.25,p.y+.25,p.z+.25); }
    public static Vec3d position(PointLight light) { return new Vec3d(light.x(),light.y(),light.z()); }
    public static Box box(PointLight light) { Vec3d p=position(light);return new Box(p.x-.25,p.y-.25,p.z-.25,p.x+.25,p.y+.25,p.z+.25); }
    private static boolean down(MinecraftClient client,int button) {
        return client.getWindow()!=null && GLFW.glfwGetMouseButton(client.getWindow().getHandle(),button)==GLFW.GLFW_PRESS;
    }
}
