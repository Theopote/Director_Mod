package com.director.ui.properties.adapters;

import com.director.core.DirectorServices;
import com.director.i18n.ActorPropertyAdapterI18n;
import com.director.i18n.DirectorLang;
import com.director.ui.actor.pick.ActorViewportRay;
import com.director.ui.properties.IPropertyAdapter;
import com.director.ui.properties.PropertyRow;
import com.director.ui.properties.Card;
import com.director.ui.properties.actor.ActorClipInspectorGesture;
import com.director.ui.theme.Icons;
import com.director.ui.theme.UITheme;
import com.director.timeline.model.entity.EntityLookAtClip;
import imgui.ImGui;
import imgui.type.ImInt;
import imgui.type.ImString;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.BlockPos;
import org.joml.Vector3f;
import org.lwjgl.glfw.GLFW;
import java.util.Objects;
import java.util.UUID;

/**
 * LookAt property card — ordinary: target, strength, body assist; advanced: angle limits.
 * Reuses existing data model; no new Dockspace window.
 */
public class EntityLookAtClipPropertyAdapter implements IPropertyAdapter<EntityLookAtClip> {
    private static final float DEFAULT_BODY_SHARE = 0.35f;
    private final ActorClipInspectorGesture gesture = new ActorClipInspectorGesture();
    private final ImString entityUuid = new ImString(64);
    private EntityLookAtClip uuidSource;
    private UUID cachedTarget;
    private int uuidFrame = -1;
    /** One-shot world block pick for WORLD_POINT targets (same idea as orbit path pick). */
    private static volatile EntityLookAtClipPropertyAdapter activeWorldPicker;
    private boolean pickingWorldPoint;
    private EntityLookAtClip pickingClip;
    private boolean lastLeftMouseDown;

    public static boolean isAnyWorldPointPicking() {
        var picker = activeWorldPicker;
        return picker != null && picker.pickingWorldPoint;
    }

    public static void cancelActiveWorldPick() {
        var picker = activeWorldPicker;
        if (picker != null) {
            picker.cancelWorldPick();
        }
    }
    @Override public Class<EntityLookAtClip> getTargetType() { return EntityLookAtClip.class; }
    @Override public boolean renderProperties(EntityLookAtClip source) {
        return renderInterval(source, null);
    }

    public boolean renderInterval(EntityLookAtClip source, com.director.timeline.model.entity.EntitySpawnClip spawn) {
        if (source != null && ImGui.isKeyPressed(imgui.flag.ImGuiKey.Escape)) {
            if (pickingWorldPoint) cancelWorldPick();
            else entityUuid.set(source.getTargetEntityUuid() == null ? "" : source.getTargetEntityUuid().toString());
        }
        var draft = gesture.begin(source, spawn);
        if (!(draft instanceof EntityLookAtClip clip)) { gesture.end(); return false; }
        if (pickingClip != null && pickingClip != source && pickingClip != clip) cancelWorldPick();
        handleWorldPointPick(clip);
        if (source != null && (uuidFrame != ImGui.getFrameCount() - 1 || uuidSource != source || !Objects.equals(cachedTarget, source.getTargetEntityUuid()))) {
            uuidSource = source;
            cachedTarget = source.getTargetEntityUuid();
            entityUuid.set(cachedTarget == null ? "" : cachedTarget.toString());
        }
        uuidFrame = ImGui.getFrameCount();
        UITheme.title(Icons.SMILE + " " + ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.LookAt.TITLE));
        if (source != null) {
            ImGui.text(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.START_FMT, source.getStartTime()));
            ImGui.text(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.END_FMT, source.getEndTime()));
        }
        if (Card.begin("entity_look_at_clip.section_target_mode", ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.LookAt.SECTION_TARGET_MODE))) {
            var modes = EntityLookAtClip.TargetMode.values(); var index = new ImInt(clip.getMode().ordinal());
            PropertyRow.field(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.LookAt.TARGET_MODE));
            boolean changed = ImGui.combo("##lookClipMode", index, ActorPropertyAdapterI18n.lookAtTargetModeLabels());
            if (changed) {
                clip.setMode(modes[index.get()]);
                if (modes[index.get()] != EntityLookAtClip.TargetMode.WORLD_POINT) cancelWorldPick();
            }
            gesture.observe("mode", changed);
        }
        Card.end();
        if (Card.begin("entity_look_at_clip.section_target", ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.LookAt.SECTION_TARGET))) {
            if (clip.getMode() == EntityLookAtClip.TargetMode.WORLD_POINT) {
                Vector3f point = clip.getWorldPoint(); float[] xyz = {point.x, point.y, point.z};
                PropertyRow.field(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.LookAt.WORLD_COORDS));
                boolean changed = ImGui.dragFloat3("##lookClipWorldPoint", xyz, 0.1f, 0f, 0f, "%.2f");
                if (changed) clip.setWorldPoint(xyz[0], xyz[1], xyz[2]);
                gesture.observe("point", changed);
                boolean picking = pickingWorldPoint && (pickingClip == source || pickingClip == clip);
                if (ImGui.button((picking
                        ? ActorPropertyAdapterI18n.tr("gui.director.actor.look_at.pick_cancel")
                        : ActorPropertyAdapterI18n.tr("gui.director.actor.look_at.pick_block"))
                        + "##lookAtPickBlock")) {
                    if (picking) cancelWorldPick();
                    else {
                        pickingWorldPoint = true;
                        pickingClip = source != null ? source : clip;
                        lastLeftMouseDown = false;
                        activeWorldPicker = this;
                    }
                }
                if (picking) {
                    ImGui.textColored(1f, 0.75f, 0.2f, 1f,
                            ActorPropertyAdapterI18n.tr("gui.director.actor.look_at.pick_hint"));
                }
            } else if (clip.getMode() == EntityLookAtClip.TargetMode.CAMERA) {
                ImGui.text(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.LookAt.LOOK_AT_CAMERA));
                ImGui.textDisabled(ActorPropertyAdapterI18n.tr("gui.director.actor.look_at.camera_combo_hint"));
            } else if (clip.getTargetEntityUuid() != null) {
                var registry = com.director.actor.ActorRegistryManager.getInstance();
                String name = registry.getActor(clip.getTargetEntityUuid()).map(com.director.actor.Actor::getName)
                        .orElse(null);
                if (name != null) {
                    ImGui.text(ActorPropertyAdapterI18n.tr("gui.director.actor.look_at.target_named", name));
                } else {
                    ImGui.textColored(1f, 0.55f, 0.2f, 1f,
                            ActorPropertyAdapterI18n.tr("gui.director.actor.look_at.target_missing"));
                }
            } else {
                ImGui.textDisabled(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.LookAt.NO_TARGET_ENTITY));
            }
            if (clip.getMode() == EntityLookAtClip.TargetMode.ENTITY_UUID) {
                var registry = com.director.actor.ActorRegistryManager.getInstance();
                String label = registry.getActor(clip.getTargetEntityUuid()).map(com.director.actor.Actor::getName)
                        .orElse(ActorPropertyAdapterI18n.tr("gui.director.actor.look_at.choose_actor"));
                PropertyRow.field(ActorPropertyAdapterI18n.tr("gui.director.actor.look_at.target_actor"));
                if (ImGui.beginCombo("##entity_look_at_clip_target_actor", label)) {
                    for (var actor : registry.getAllActors()) {
                        if (ImGui.selectable(actor.getName() + "##gazeActor" + actor.getActorId(),
                                actor.getActorId().equals(clip.getTargetEntityUuid()))) {
                            clip.setTargetEntityUuid(actor.getActorId());
                            entityUuid.set(actor.getActorId().toString());
                            gesture.requestCommit();
                        }
                    }
                    ImGui.endCombo();
                }
                if (ImGui.treeNode(ActorPropertyAdapterI18n.tr("gui.director.actor.look_at.advanced_id") + "##lookAtAdvId")) {
                    PropertyRow.field(ActorPropertyAdapterI18n.tr("gui.director.actor.clip_inspector.entity_uuid"));
                    ImGui.inputText("##lookClipEntityUuid", entityUuid);
                    if (ImGui.button(ActorPropertyAdapterI18n.tr("gui.director.actor.clip_inspector.apply_entity") + "##lookClipApplyEntity")) {
                        try {
                            String text = entityUuid.get().trim(); UUID parsed = UUID.fromString(text);
                            if (!parsed.toString().equalsIgnoreCase(text)) throw new IllegalArgumentException();
                            clip.setTargetEntityUuid(parsed); gesture.requestCommit();
                        } catch (IllegalArgumentException invalid) {
                            gesture.report(ActorPropertyAdapterI18n.tr("gui.director.actor.clip_inspector.invalid_uuid"));
                        }
                    }
                    ImGui.treePop();
                }
            }
        }
        Card.end();
        if (Card.begin("entity_look_at_clip.section_strength", ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.LookAt.SECTION_STRENGTH))) {
            float[] strength = {clip.getStrength()};
            PropertyRow.field(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.INTENSITY));
            boolean changed = ImGui.sliderFloat("##lookClipStrength", strength, 0, 1);
            if (com.director.ui.properties.NumericFieldReset.apply(strength, 1f)) changed = true;
            if (changed) clip.setStrength(strength[0]);
            gesture.observe("strength", changed);
            com.director.ui.properties.NumericFieldReset.hover(
                    ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.LookAt.STRENGTH_TOOLTIP), "1");
            float fadeLimit = Math.max(0.05f, clip.getLength());
            float[] fadeIn = {clip.getFadeIn()};
            changed = ImGui.sliderFloat(ActorPropertyAdapterI18n.tr("gui.director.actor.look_at.fade_in") + "##lookFadeIn",
                    fadeIn, 0f, fadeLimit, "%.2f s");
            if (com.director.ui.properties.NumericFieldReset.apply(fadeIn, 0f)) changed = true;
            if (changed && Float.isFinite(fadeIn[0])) clip.setFadeIn(Math.max(0f, fadeIn[0]));
            gesture.observe("lookFadeIn", changed);
            float[] fadeOut = {clip.getFadeOut()};
            changed = ImGui.sliderFloat(ActorPropertyAdapterI18n.tr("gui.director.actor.look_at.fade_out") + "##lookFadeOut",
                    fadeOut, 0f, fadeLimit, "%.2f s");
            if (com.director.ui.properties.NumericFieldReset.apply(fadeOut, 0f)) changed = true;
            if (changed && Float.isFinite(fadeOut[0])) clip.setFadeOut(Math.max(0f, fadeOut[0]));
            gesture.observe("lookFadeOut", changed);
            var settings = clip.getGazeSettings();
            boolean bodyOn = settings.bodyShare() > 0f;
            boolean bodyToggled = ImGui.checkbox(
                    ActorPropertyAdapterI18n.tr("gui.director.actor.look_at.body_assist") + "##gazeBodyAssist", bodyOn);
            if (bodyToggled) {
                float share = bodyOn ? 0f : DEFAULT_BODY_SHARE;
                clip.setGazeSettings(new com.director.actor.runtime.ActorGazeSettings(
                        settings.limited(), settings.maxYaw(), settings.maxPitch(), share));
                gesture.requestCommit();
            }
            if (ImGui.treeNode(ActorPropertyAdapterI18n.tr("gui.director.actor.look_at.advanced_limits") + "##gazeAdvLimits")) {
                boolean limit = ImGui.checkbox(ActorPropertyAdapterI18n.tr("gui.director.actor.constraints.gaze.limit") + "##gazeLimits",
                        settings.limited()) ? !settings.limited() : settings.limited();
                boolean limitsChanged = limit != settings.limited();
                gesture.observe("gazeLimitToggle", limitsChanged);
                float[] yaw = {settings.maxYaw()}, pitch = {settings.maxPitch()}, body = {settings.bodyShare()};
                boolean yawChanged = ImGui.sliderFloat(ActorPropertyAdapterI18n.tr("gui.director.actor.constraints.gaze.yaw") + "##gazeYaw", yaw, 1, 180);
                gesture.observe("gazeYaw", yawChanged);
                boolean pitchChanged = ImGui.sliderFloat(ActorPropertyAdapterI18n.tr("gui.director.actor.constraints.gaze.pitch") + "##gazePitch", pitch, 1, 90);
                gesture.observe("gazePitch", pitchChanged);
                boolean bodyChanged = ImGui.sliderFloat(ActorPropertyAdapterI18n.tr("gui.director.actor.constraints.gaze.body") + "##gazeBody", body, 0, 1);
                gesture.observe("gazeBody", bodyChanged);
                if (limitsChanged || yawChanged || pitchChanged || bodyChanged)
                    clip.setGazeSettings(new com.director.actor.runtime.ActorGazeSettings(limit, yaw[0], pitch[0], body[0]));
                ImGui.textWrapped(ActorPropertyAdapterI18n.tr("gui.director.actor.constraints.gaze.hint"));
                ImGui.treePop();
            }
        }
        Card.end();
        gesture.end();
        return false;
    }

    private void cancelWorldPick() {
        pickingWorldPoint = false;
        pickingClip = null;
        lastLeftMouseDown = false;
        if (activeWorldPicker == this) {
            activeWorldPicker = null;
        }
    }

    /** Click a block in the Minecraft world to fill WORLD_POINT (block center). */
    private void handleWorldPointPick(EntityLookAtClip clip) {
        if (!pickingWorldPoint || pickingClip == null || clip == null) return;
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || client.world == null || client.getWindow() == null) return;

        long window = client.getWindow().getHandle();
        if (GLFW.glfwGetKey(window, GLFW.GLFW_KEY_ESCAPE) == GLFW.GLFW_PRESS) {
            cancelWorldPick();
            return;
        }

        boolean leftDown = GLFW.glfwGetMouseButton(window, GLFW.GLFW_MOUSE_BUTTON_LEFT) == GLFW.GLFW_PRESS;
        if (DirectorServices.get().imgui().isPointerOverDirectorUi()) {
            lastLeftMouseDown = leftDown;
            return;
        }
        boolean justPressed = leftDown && !lastLeftMouseDown;
        lastLeftMouseDown = leftDown;
        if (!justPressed) return;

        var hit = ActorViewportRay.blockHit();
        if (hit == null && client.crosshairTarget instanceof net.minecraft.util.hit.BlockHitResult crosshair
                && crosshair.getType() == HitResult.Type.BLOCK) {
            hit = crosshair;
        }
        if (hit == null || hit.getType() != HitResult.Type.BLOCK) return;

        BlockPos pos = hit.getBlockPos();
        float x = pos.getX() + 0.5f;
        float y = pos.getY() + 0.5f;
        float z = pos.getZ() + 0.5f;
        Vector3f previous = clip.getWorldPoint();
        cancelWorldPick();
        if (previous != null && previous.x == x && previous.y == y && previous.z == z) return;
        clip.setWorldPoint(x, y, z);
        gesture.requestCommit();
    }
}
