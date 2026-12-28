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
    private final java.util.ArrayList<LightPoint> draft=new java.util.ArrayList<>();
    private int anchorIndex=-1;
    public LightType placementType() { return placementType; }
    public List<LightPoint> draft() { return List.copyOf(draft); }
    public static PointLightController get() { return INSTANCE; }
    private PointLightController() {}
    public boolean isActive() { return active; }
    public boolean isPlacing() { return placing; }
    public boolean isAimPicking() { return active && aimPicking; }
    public void startAimPicking() {
        PointLightParameterEditing.finish();
        finishDrag();
        enter();
        placing = false;
        aimPicking = true;
        draft.clear();
    }
    public void cancelAimPicking() {
        aimPicking = false;
    }
    public void startPlacement() { startPlacement(LightType.POINT); }
    public void startPlacement(LightType type) {
        PointLightParameterEditing.finish();finishDrag();enter();placing=true;aimPicking=false;placementType=type;draft.clear();anchorIndex=-1;
        if(ownsGizmo()) GizmoManager.get().deactivate();
    }
    private void enter() {
        if (!active) {
            com.director.ui.actor.pose.ActorAnimationEditingLifecycle.cancelTransientWork();
            var actorGizmo=com.director.ui.actor.gizmo.ActorGizmoController.getInstance();
            if(actorGizmo.isDragging()) actorGizmo.cancelGizmoDrag();
            GizmoManager.get().deactivate();
            active=true;
            owner=PointLightEditor.model(); world=MinecraftClient.getInstance().world;
            revision=owner==null?0:owner.getActorEditContextRevision();
            // Seed button state: the panel click that enters this mode must not select the world.
            var client=MinecraftClient.getInstance();
            leftDown=down(client,GLFW.GLFW_MOUSE_BUTTON_LEFT); rightDown=down(client,GLFW.GLFW_MOUSE_BUTTON_RIGHT);
        }
    }
    public void select(PointLight light) {
        finishDrag(); enter(); placing=false; aimPicking=false; draft.clear();anchorIndex=-1;PointLightEditor.select(light); attach(light);
    }
    public void inspectTimeline() {
        finishDrag();stop();enter();placing=false;aimPicking=false;draft.clear();anchorIndex=-1;
        var light=PointLightEditor.selected();if(light!=null) attach(light);
    }
    public void stop() {
        cancelDrag();PointLightParameterEditing.finish(); active=false; placing=false; aimPicking=false; draft.clear();anchorIndex=-1;owner=null; world=null;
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
            return;
        }
        if (!active) {
            if (com.director.export.video.VideoExportManager.getInstance().isExporting()
                    || !(client.currentScreen instanceof com.director.ui.DirectorScreen)
                    || GizmoManager.get().isDraggingHandle()) {
                return;
            }
            PointLight selected = PointLightEditor.selected();
            if (selected == null) return;
            enter();
            placing = false;
            aimPicking = false;
            attach(selected);
            return;
        }
        if (owner==null || (owner!=PointLightEditor.model() || owner.getActorEditContextRevision()!=revision) || world!=client.world) { stop(); return; }
        boolean left=down(client,GLFW.GLFW_MOUSE_BUTTON_LEFT), right=down(client,GLFW.GLFW_MOUSE_BUTTON_RIGHT);
        if (!DirectorServices.get().imgui().isPrimaryWindowTextInputActive()
                && GLFW.glfwGetKey(client.getWindow().getHandle(),GLFW.GLFW_KEY_ESCAPE)==GLFW.GLFW_PRESS) {
            stop();
            PointLightEditor.clearMultiSelection();
            if (DirectorServices.isInitialized() && PointLightEditor.selected() != null) {
                DirectorServices.get().uiSelection().clearSelection();
            }
            return;
        }
        if (com.director.export.video.VideoExportManager.getInstance().isExporting()) {
            leftDown=left; rightDown=right;
            return;
        }
        PointLight light=PointLightEditor.selected();
        if (!placing && light==null) { stop(); return; }
        if (!placing && dragBefore == null) attach(light);
        if (light==null && ownsGizmo()) { cancelDrag(); GizmoManager.get().deactivate(); }
        // Sync edges while blocked so a sticky WantCapture frame cannot permanently eat the press.
        boolean blockScene = DirectorServices.get().imgui().isPointerOverDirectorUi()
                || DirectorServices.get().imgui().isPrimaryWindowTextInputActive();
        if (blockScene) {
            leftDown=left; rightDown=right;
            return;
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
        if (leftPressed && !GizmoManager.get().isHot() && !GizmoManager.get().isDraggingHandle()) {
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
    private void attach(PointLight light) {
        var asset=owner==null?null:owner.getPointLight(light.id());
        if(asset!=null && asset.rig().actorId()!=null) {
            if(ownsGizmo()) GizmoManager.get().deactivate();
            return;
        }
        var gm=GizmoManager.get();
        if (gm.isDraggingHandle()) return;
        if (!ownsGizmo()) {
            gm.activate(GizmoType.TRANSFORM,markerBox(targetPosition(light)),targetPosition(light));
            gm.getContext().setMode(GizmoMode.TRANSLATE);
            gm.getController().setRotationHandles(List.of());
            gm.getController().setTransformApplier(new PointLightTransformApplier(this));
        } else { gm.setTargetBox(markerBox(targetPosition(light)));gm.setPivot(targetPosition(light)); }
    }
    private boolean ownsGizmo() {
        var gm=GizmoManager.get();
        return gm.isActive() && gm.getController()!=null && gm.getController().getTransformApplier() instanceof PointLightTransformApplier;
    }
    boolean beginDrag() {
        PointLightParameterEditing.finish();
        if (!active || (owner!=PointLightEditor.model() || owner.getActorEditContextRevision()!=revision) || world!=MinecraftClient.getInstance().world) return false;
        dragKey=null;dragClip=null;dragCreatedKey=false;
        var payload=com.director.core.DirectorServices.get().uiSelection().getSelectionPayload();
        if(payload instanceof LightKeyframe key) {
            for(var track:owner.getTracks()) for(var clip:track.getClips())
                if(clip instanceof LightTimelineClip light && light.getClipKeyframes().contains(key)) {
                    if(track.isLocked()) return false;dragKey=key;dragClip=light;
                }
            if(dragClip==null) return false;
            dragBefore = key.value();
            return dragBefore != null;
        }
        PointLight selected = PointLightEditor.selected();
        if (selected == null) return false;
        if (LightEditContext.isLightGroupLocked(owner, selected)) return false;

        // LT-02 / LT-03: Unambiguous auto-keying target resolution when animated clips exist
        float time = owner.getCurrentTime();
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
                PointLight sampled = activeClip.sample(selected, time).withRig(selected.rig()).inGroup(selected.group());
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

        if (payload instanceof LightKeyframe lk) {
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

    private void tryPlaceAtCursor() {
        var hit=DirectorInputSystem.raycastFromImGui();
        if (hit==null || hit.getType()!=HitResult.Type.BLOCK) return;
        Vec3d p=hit.getPos().add(Vec3d.of(hit.getSide().getVector()).multiply(.35));
        if(placementType==LightType.LINE) {
            if(draft.size()<128 && (draft.isEmpty() || new Vec3d(draft.getLast().x(),draft.getLast().y(),draft.getLast().z()).squaredDistanceTo(p)>1e-6))
                draft.add(new LightPoint(p.x,p.y,p.z));
            return;
        }
        Vec3d n=Vec3d.of(hit.getSide().getVector());
        PointLight created=placementType==LightType.AREA
            ? PointLight.createArea(p.x,p.y,p.z,(float)Math.toDegrees(Math.atan2(n.x,n.z)),(float)-Math.toDegrees(Math.asin(n.y)))
            : PointLight.create(p.x,p.y,p.z);
        PointLightEditor.change(owner,null,created); select(created);
    }

    private static Box markerBox(Vec3d p) { return new Box(p.x-.25,p.y-.25,p.z-.25,p.x+.25,p.y+.25,p.z+.25); }
    public static Vec3d position(PointLight light) { return new Vec3d(light.x(),light.y(),light.z()); }
    public static Box box(PointLight light) { Vec3d p=position(light);return new Box(p.x-.25,p.y-.25,p.z-.25,p.x+.25,p.y+.25,p.z+.25); }
    private static boolean down(MinecraftClient client,int button) {
        return client.getWindow()!=null && GLFW.glfwGetMouseButton(client.getWindow().getHandle(),button)==GLFW.GLFW_PRESS;
    }
}
