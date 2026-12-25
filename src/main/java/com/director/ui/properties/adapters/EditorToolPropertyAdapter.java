package com.director.ui.properties.adapters;

import com.director.ui.feedback.InlineNotice;
import com.director.core.DirectorServices;
import com.director.actor.Actor;
import com.director.actor.ActorRegistryManager;
import com.director.actor.action.ActorActionType;
import com.director.actor.rig.ActorRigProfile;
import com.director.ui.actor.selection.ActorSelectionHub;
import com.director.ui.properties.IPropertyAdapter;
import com.director.ui.properties.PropertyRow;
import com.director.ui.properties.Card;
import com.director.ui.properties.PropertyContext;
import com.director.ui.properties.actor.ActorLiveTransformPropertyUI;
import com.director.ui.properties.actor.ActorPanelChrome;
import com.director.ui.properties.actor.RigProfileStylePropertyUI;
import com.director.ui.theme.Icons;
import com.director.ui.theme.UITheme;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.entity.ActorRouteClip;
import com.director.i18n.ActorPropertyAdapterI18n;
import com.director.i18n.DirectorI18n;
import com.director.i18n.DirectorLang;
import com.director.ui.actor.path.ActorPathController;
import com.director.ui.tools.EditorTool;
import com.director.ui.tools.ToolRegistry;
import imgui.ImGui;
import imgui.type.ImBoolean;
import imgui.type.ImFloat;
import imgui.type.ImInt;
import imgui.type.ImString;

import java.util.Objects;
import java.util.UUID;

public final class EditorToolPropertyAdapter implements IPropertyAdapter<EditorTool> {
    private final ActorLiveTransformPropertyUI liveTransform = new ActorLiveTransformPropertyUI();
    private final ImInt actionIndex = new ImInt(0);
    private final ImFloat actionIntensity = new ImFloat(1.0f);
    private final ImFloat actionDuration = new ImFloat(1.0f);
    private final ImBoolean actionLoop = new ImBoolean(true);
    private final ImFloat poseDuration = new ImFloat(1.0f);
    private final ImBoolean poseBody = new ImBoolean(false);
    private final ImBoolean poseHead = new ImBoolean(true);
    private final ImBoolean poseArms = new ImBoolean(false);
    private final ImBoolean poseLegs = new ImBoolean(false);
    private final ImFloat poseHeadPitchDeg = new ImFloat(0.0f);
    private final ImFloat poseHeadYawDeg = new ImFloat(0.0f);
    private final ImFloat poseBodyPitchDeg = new ImFloat(0.0f);
    private final ImFloat poseBodyYawDeg = new ImFloat(0.0f);
    private final ImFloat poseBodyRollDeg = new ImFloat(0.0f);
    private final ImFloat poseLeftArmDeg = new ImFloat(0.0f);
    private final ImFloat poseRightArmDeg = new ImFloat(0.0f);
    private final ImFloat poseLeftLegDeg = new ImFloat(0.0f);
    private final ImFloat poseRightLegDeg = new ImFloat(0.0f);
    private final ImBoolean animationAutoKeyframe = new ImBoolean(false);
    private final ImString animationAssetId = new ImString("project:actor_animation", 128);
    private final ImInt animationInterpolation = new ImInt(2);
    private final ImFloat animationAssetDuration = new ImFloat(5f);
    private final ImInt animationBoneGizmoMode = new ImInt(0);
    private UUID pathTargetActorId;
    private UUID lastObservedHubActorId;

    @Override
    public Class<EditorTool> getTargetType() {
        return EditorTool.class;
    }

    @Override
    public boolean supports(PropertyContext context, Object target) {
        return context == PropertyContext.TOOL && target instanceof EditorTool;
    }

    @Override
    public String getAdapterName() {
        return Icons.TOOLBOX + " " + tr(DirectorLang.Properties.AdapterEditorTool.ADAPTER_NAME);
    }

    @Override
    public int getPriority() {
        return 50;
    }

    @Override
    public boolean renderProperties(EditorTool tool) {
        if (tool == null) {
            ImGui.textDisabled(tr(DirectorLang.Properties.AdapterEditorTool.NO_TOOL_SELECTED));
            return false;
        }

        renderToolHeader(tool);
        if (ToolRegistry.isActorToolId(tool.id())) {
            renderActorToolProperties(tool);
        } else {
            renderGenericToolProperties(tool);
        }
        return false;
    }

    private void renderToolHeader(EditorTool tool) {
        UITheme.label(tool.icon() + " " + tool.getDisplayName(), UITheme.DarkTheme.TEXT_SELECTED);
        if (tool.getDescription() != null && !tool.getDescription().isBlank()) {
            ImGui.textWrapped(tool.getDescription());
        }
        ImGui.spacing();
        ImGui.separator();
    }

    private void renderGenericToolProperties(EditorTool tool) {
        if (Card.begin("editor_tool.section_status", tr(DirectorLang.Properties.AdapterEditorTool.SECTION_STATUS))) {
            ImGui.text(tr(DirectorLang.Properties.AdapterEditorTool.ID_FMT, tool.id()));
            ImGui.text(tr(DirectorLang.Properties.AdapterEditorTool.GROUP_FMT, tool.getGroup()));
            ImGui.text(tool.isEnabled()
                    ? tr(DirectorLang.Properties.AdapterEditorTool.STATUS_AVAILABLE)
                    : tr(DirectorLang.Properties.AdapterEditorTool.STATUS_UNAVAILABLE));
        }
        Card.end();
    }

    private void renderActorToolProperties(EditorTool tool) {
        Actor actor = resolveSelectedActor();
        String unavailable = actorToolUnavailableReason(tool, actor);
        if (!unavailable.isEmpty()) {
            InlineNotice.draw(InlineNotice.Level.WARNING, unavailable);
            ImGui.separator();
        }
        if (Card.begin("editor_tool.current_actor", ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.ToolEditor.CURRENT_ACTOR))) {
            if (actor == null) {
                ImGui.textDisabled(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.ToolEditor.NO_ACTOR_SELECTED));
                ImGui.textWrapped(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.ToolEditor.SELECT_ACTOR_HINT));
            } else {
                ImGui.text(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.ToolEditor.NAME_FMT, actor.getName()));
                ImGui.text(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.ToolEditor.TYPE_FMT,
                        ActorPropertyAdapterI18n.actorTypeLabel(actor.getType())));
                ImGui.text(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.ToolEditor.RIG_FMT,
                        actor.resolveRigDefinition().map(com.director.actor.rig.skeleton.RigDefinition::displayName)
                                .orElseGet(() -> ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.ToolEditor.RIG_NONE))));
            }
        }
        Card.end();
        renderActorToolStatus(tool, actor);

        ImGui.beginDisabled(!unavailable.isEmpty());
        if (actor != null && actor.getRigProfile() != null) {
            if (ImGui.treeNode(net.minecraft.client.resource.language.I18n.translate("gui.director.actor.authoring.style"))) {
            if (RigProfileStylePropertyUI.render(actor)) {
                var model = DirectorServices.get().containerTimeline().getTimelineModel();
                if (model != null) model.markDirty();
            }
            ImGui.treePop();
            }
        }

        if (Objects.equals(tool.id(), ToolRegistry.ACTOR_POSE_TOOL_ID)) {
            // High-frequency: presets + keyframe authoring first; advanced local pose stays folded.
            poseGallery.render(DirectorServices.get().containerTimeline().getTimelineModel(), ActorSelectionHub.getSelectedActorId());
            renderAnimationAuthoring();
            if (ImGui.treeNode(net.minecraft.client.resource.language.I18n.translate("gui.director.actor.authoring.more"))) {
                renderPoseAuthoring(actor);
                renderLocalPoseAuthoring(actor);
                ImGui.treePop();
            }
        } else if (Objects.equals(tool.id(), ToolRegistry.ACTOR_PATH_TOOL_ID)) {
            renderActorPathToolProperties(actor);
        } else if (ToolRegistry.isActorTransformGizmoToolId(tool.id())) {
            renderLookAtCard(actor);
            if (actor != null) {
                liveTransform.render(actor.getActorId());
            } else {
                renderTransformHint();
            }
        }
        ImGui.endDisabled();
    }

    private String actorToolUnavailableReason(EditorTool tool, Actor actor) {
        var model = DirectorServices.get().containerTimeline().getTimelineModel();
        if (model == null) return tr("gui.director.actor.tool.no_timeline");
        if (model.isPlaying()) return tr("gui.director.actor.tool.playing");
        if (model.isScrubbing()) return tr("gui.director.actor.tool.scrubbing");
        if (actor == null) return "";
        com.director.timeline.model.TimelineTrack owner;
        try {
            owner = com.director.ui.actor.pose.ActorAnimationAssetEditing.resolveActorTrack(model, actor.getActorId());
        } catch (IllegalArgumentException unavailable) {
            return tr("gui.director.actor.tool.ambiguous_track");
        }
        if (owner.isLocked()) return tr("gui.director.actor.tool.locked");
        if (owner.isMuted()) return tr("gui.director.actor.tool.muted");
        if (ToolRegistry.ACTOR_POSE_TOOL_ID.equals(tool.id())
                && !com.director.actor.ActorCapabilities.of(actor).editableBones())
            return tr("gui.director.actor.tool.no_bones");
        if (ToolRegistry.isActorTransformGizmoToolId(tool.id())
                && com.director.actor.preview.ActorPreviewManager.getInstance()
                    .getPreview(actor.getActorId()) == null)
            return tr("gui.director.actor.tool.no_preview");
        if (ToolRegistry.ACTOR_PATH_TOOL_ID.equals(tool.id())
                && com.director.ui.actor.path.ActorPathController.getInstance().isReadOnly())
            return tr("gui.director.actor.tool.path_readonly");
        return "";
    }

    private void renderActorToolStatus(EditorTool tool, Actor actor) {
        var model = DirectorServices.get().containerTimeline().getTimelineModel();
        com.director.timeline.model.TimelineTrack track = null;
        if (model != null && actor != null) {
            try {
                track = com.director.ui.actor.pose.ActorAnimationAssetEditing.resolveActorTrack(model, actor.getActorId());
            } catch (IllegalArgumentException unavailable) {
                track = null;
            }
        }
        String detail = null;
        boolean showDetail = false;
        if (model != null && track != null && ToolRegistry.isActorTransformGizmoToolId(tool.id())) {
            String block = com.director.ui.actor.gizmo.ActorTransformEditSession.liveEditBlock(model, track);
            if (block != null) {
                detail = ActorPropertyAdapterI18n.tr(block);
                showDetail = true;
            } else {
                detail = transformSourceHint(model, track);
            }
        }
        ActorPanelChrome.status(model, track, detail, showDetail);
    }

    private static String transformSourceHint(TimelineModel model, com.director.timeline.model.TimelineTrack track) {
        var source = com.director.ui.actor.gizmo.ActorTransformEditSession.resolveSource(model, track);
        var spawn = source == null
                ? com.director.ui.actor.gizmo.ActorTransformEditSession.resolveLiveSpawn(model, track) : null;
        String hint = ActorPropertyAdapterI18n.tr(source == null && (spawn == null || spawn.getKeyframes().isEmpty())
                ? "gui.director.actor.transform_edit.initial_hint"
                : "gui.director.actor.transform_edit.animation_hint");
        if (com.director.ui.actor.pose.ActorMovementSource.routeOwnsInterval(model, track)) {
            return ActorPropertyAdapterI18n.tr("gui.director.actor.movement.route_protected") + "\n" + hint;
        }
        return hint;
    }

    private void renderLookAtCard(Actor actor) {
        String title = ActorPropertyAdapterI18n.tr("gui.director.actor.tool.look_at_card");
        String sourceName = lookAtSourceName(actor);
        if (sourceName != null) title = title + " · " + sourceName;
        if (!Card.begin("editor_tool.look_at", title)) {
            Card.end();
            return;
        }
        try {
            if (actor == null) {
                ImGui.textDisabled(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.ToolEditor.SELECT_ACTOR_FIRST));
            } else {
                renderLookAtAuthoring(actor);
            }
        } finally {
            Card.end();
        }
    }

    private static String lookAtSourceName(Actor actor) {
        if (actor == null) return null;
        var model = DirectorServices.get().containerTimeline().getTimelineModel();
        if (model == null) return null;
        try {
            var owner = com.director.ui.actor.pose.ActorAnimationAssetEditing.resolveActorTrack(model, actor.getActorId());
            var source = com.director.ui.actor.lookat.ActorLookAtEditSession.resolveSource(model, owner);
            if (source == null || source.getName() == null || source.getName().isBlank()) return null;
            return source.getName();
        } catch (IllegalArgumentException unavailable) {
            return null;
        }
    }

    private void renderLookAtAuthoring(Actor actor) {
        if(actor==null) return;
        var model=DirectorServices.get().containerTimeline().getTimelineModel();
        if(model==null) return;
        var controller=com.director.ui.actor.lookat.ActorLookAtGizmoController.getInstance();
        try {
            var owner=com.director.ui.actor.pose.ActorAnimationAssetEditing.resolveActorTrack(model,actor.getActorId());
            var source=com.director.ui.actor.lookat.ActorLookAtEditSession.resolveSource(model,owner);
            boolean readOnly=model.isPlaying() || model.isScrubbing() || owner.isLocked() || owner.isMuted()
                    || source!=null && source.isMuted();
            if(source!=null) {
                ImGui.textWrapped(net.minecraft.client.resource.language.I18n.translate("gui.director.actor.look_tool.edit",source.getName()));
                ImGui.textWrapped(net.minecraft.client.resource.language.I18n.translate("gui.director.actor.look_tool.reuse"));
            } else if(controller.isCreationPending()) {
                ImGui.textWrapped(net.minecraft.client.resource.language.I18n.translate("gui.director.actor.look_tool.pending"));
                if(ImGui.button(net.minecraft.client.resource.language.I18n.translate("gui.director.actor.look_tool.cancel"))) controller.cancelCreation();
            } else {
                ImGui.textWrapped(net.minecraft.client.resource.language.I18n.translate("gui.director.actor.look_tool.empty"));
                ImGui.beginDisabled(readOnly);
                if(ImGui.button(net.minecraft.client.resource.language.I18n.translate("gui.director.actor.look_tool.create"))) controller.prepareCreation();
                ImGui.endDisabled();
            }
            if(readOnly) ImGui.textWrapped(net.minecraft.client.resource.language.I18n.translate("gui.director.actor.detail.read_only"));
        } catch(IllegalArgumentException unavailable) {
            ImGui.textWrapped(net.minecraft.client.resource.language.I18n.translate("gui.director.actor.look_tool.select_owner"));
        }
    }

    private final com.director.ui.actor.pose.ActorPoseGallery poseGallery = new com.director.ui.actor.pose.ActorPoseGallery();

    private void renderAnimationAuthoring() {
        var draft = com.director.ui.actor.pose.ActorBoneGizmoController.getInstance();
        com.director.ui.actor.pose.ActorBoneDraftPanel.render();
        if (!Card.begin("editor_tool.keyframes", com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.pose_tool.keyframes"))) { Card.end(); return; }
        try {
            var settings = com.director.ui.actor.pose.ActorAnimationAuthoringSettings.getInstance();
            ImInt editTarget = new ImInt(settings.getEditTarget().ordinal());
            PropertyRow.field(net.minecraft.client.resource.language.I18n.translate("gui.director.actor.bone_draft.target"));
            if (ImGui.combo("##boneEditTarget", editTarget, new String[]{net.minecraft.client.resource.language.I18n.translate("gui.director.actor.bone_draft.asset"), net.minecraft.client.resource.language.I18n.translate("gui.director.actor.bone_draft.pose")})) {
                draft.cancelDraft();
                settings.setEditTarget(com.director.ui.actor.pose.ActorAnimationAuthoringSettings.EditTarget.values()[editTarget.get()]);
            }
            animationAutoKeyframe.set(settings.isAutoKeyframe());
            PropertyRow.label(com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.pose_tool.auto_apply"));
            if (ImGui.checkbox("##actorAnimationAutoKey", animationAutoKeyframe)) {
                settings.setAutoKeyframe(animationAutoKeyframe.get());
            }
            if (ImGui.isItemHovered()) ImGui.setTooltip(net.minecraft.client.resource.language.I18n.translate("gui.director.actor.bone_draft.hint"));

            animationBoneGizmoMode.set(settings.getBoneGizmoMode() == com.director.client.gizmo.GizmoMode.TRANSLATE ? 1
                    : settings.getBoneGizmoMode() == com.director.client.gizmo.GizmoMode.SCALE ? 2 : 0);
            PropertyRow.field(com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.pose_tool.gizmo"));
            if (ImGui.combo("##actorBoneGizmoMode", animationBoneGizmoMode,
                    new String[]{com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.pose_tool.rotate"), com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.pose_tool.translate"), com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.pose_tool.scale")})) {
                settings.setBoneGizmoMode(switch (animationBoneGizmoMode.get()) {
                    case 1 -> com.director.client.gizmo.GizmoMode.TRANSLATE;
                    case 2 -> com.director.client.gizmo.GizmoMode.SCALE;
                    default -> com.director.client.gizmo.GizmoMode.ROTATE;
                });
            }
            if (ImGui.isItemHovered()) ImGui.setTooltip(ActorPropertyAdapterI18n.tr("gui.director.actor.pose_tool.translate_tip"));

            if(ImGui.treeNode(ActorPropertyAdapterI18n.tr("gui.director.actor.pose_tool.new_asset") + "##actorNewAssetSettings")) {
                animationAssetId.set(settings.getAssetId());
                PropertyRow.field(ActorPropertyAdapterI18n.tr("gui.director.actor.pose_tool.asset_id"));
                if (ImGui.inputText("##actorAnimationAssetId", animationAssetId)) {
                    settings.setAssetId(animationAssetId.get());
                }
                float[] duration = { settings.getNewAssetDuration() };
                PropertyRow.field(ActorPropertyAdapterI18n.tr("gui.director.actor.pose_tool.new_duration"));
                if (ImGui.sliderFloat("##actorAnimationDuration", duration, 0.1f, 60f, "%.2fs")) {
                    settings.setNewAssetDuration(duration[0]);
                }
                ImGui.treePop();
            }
            var modes = com.director.actor.animation.asset.InterpolationMode.values();
            animationInterpolation.set(settings.getInterpolation().ordinal());
            String[] labels = java.util.Arrays.stream(modes).map(mode -> com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.keys.mode." + mode.name().toLowerCase(java.util.Locale.ROOT))).toArray(String[]::new);
            PropertyRow.field(com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.pose_tool.interpolation"));
            if (ImGui.combo("##actorAnimationInterpolation", animationInterpolation, labels)) {
                settings.setInterpolation(modes[Math.max(0, Math.min(animationInterpolation.get(), modes.length - 1))]);
            }
            ImGui.separator();
            UUID actorId = ActorSelectionHub.getSelectedActorId();
            TimelineModel model = DirectorServices.get().containerTimeline().getTimelineModel();
            // UX.4: pose tool keeps a shortcut, not a second full library. Primary library = Actors → Animation tab.
            if (ImGui.button(ActorPropertyAdapterI18n.tr("gui.director.actor.pose_tool.open_library") + "##openAnimLib")) {
                com.director.ui.panels.ActorsPanel.requestAnimationTab();
            }
            if (ImGui.isItemHovered()) {
                ImGui.setTooltip(ActorPropertyAdapterI18n.tr("gui.director.actor.pose_tool.open_library_tip"));
            }
            com.director.ui.actor.pose.ActorBonePropertiesPanel.render(model, actorId);
            com.director.ui.actor.pose.ActorAnimationDopeSheet.render(model, actorId);
        } finally {
            Card.end();
        }
    }

    private void renderLocalPoseAuthoring(Actor actor) {
        if (!Card.begin("editor_tool.local_pose_override", ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.ToolEditor.LOCAL_POSE_OVERRIDE))) { Card.end(); return; }
        try {
            if (actor == null) {
                ImGui.textDisabled(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.ToolEditor.SELECT_ACTOR_FIRST));
                return;
            }

            float[] duration = { poseDuration.get() };
            PropertyRow.field(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.DURATION));
            if (ImGui.sliderFloat("##actorLocalPoseDuration",
                    duration, 0.1f, 10.0f, "%.2fs")) {
                poseDuration.set(Math.max(0.05f, duration[0]));
            }

            PropertyRow.label(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Pose.HEAD));
            ImGui.checkbox("##actorLocalPoseHead", poseHead);
            PropertyRow.label(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Pose.BODY));
            ImGui.checkbox("##actorLocalPoseBody", poseBody);
            PropertyRow.label(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Pose.ARMS));
            ImGui.checkbox("##actorLocalPoseArms", poseArms);
            PropertyRow.label(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Pose.LEGS));
            ImGui.checkbox("##actorLocalPoseLegs", poseLegs);

            if (poseHead.get()) {
                degreeSlider(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Pose.HEAD_PITCH) + "##actorLocalHeadPitch", poseHeadPitchDeg);
                degreeSlider(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Pose.HEAD_YAW) + "##actorLocalHeadYaw", poseHeadYawDeg);
            }
            if (poseBody.get()) {
                degreeSlider(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Pose.BODY_PITCH) + "##actorLocalBodyPitch", poseBodyPitchDeg);
                degreeSlider(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Pose.BODY_YAW) + "##actorLocalBodyYaw", poseBodyYawDeg);
                degreeSlider(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Pose.BODY_ROLL) + "##actorLocalBodyRoll", poseBodyRollDeg);
            }
            if (poseArms.get()) {
                degreeSlider(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Pose.LEFT_ARM) + "##actorLocalLeftArm", poseLeftArmDeg);
                degreeSlider(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Pose.RIGHT_ARM) + "##actorLocalRightArm", poseRightArmDeg);
            }
            if (poseLegs.get()) {
                degreeSlider(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Pose.LEFT_LEG) + "##actorLocalLeftLeg", poseLeftLegDeg);
                degreeSlider(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Pose.RIGHT_LEG) + "##actorLocalRightLeg", poseRightLegDeg);
            }

            ImGui.textWrapped(ActorPropertyAdapterI18n.tr("gui.director.actor.pose.quick_keep_hint"));
            if (ImGui.button(Icons.ADD + " "
                    + ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.ToolEditor.CREATE_LOCAL_POSE_CLIP)
                    + "##createActorLocalPoseClip")) {
                createActorPoseClip(actor);
            }
            if (ImGui.isItemHovered()) {
                ImGui.setTooltip(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.ToolEditor.CREATE_LOCAL_POSE_TOOLTIP));
            }
        } finally {
            Card.end();
        }
    }

    private void degreeSlider(String label, ImFloat value) {
        float[] arr = { value.get() };
        int id = label.indexOf("##");
        PropertyRow.field(id < 0 ? label : label.substring(0, id));
        if (ImGui.sliderFloat(id < 0 ? "##" + label : label.substring(id), arr, -90.0f, 90.0f,
                "%.1f deg")) {
            value.set(arr[0]);
        }
    }

    private void renderPoseAuthoring(Actor actor) {
        if (!Card.begin("editor_tool.semantic_action", ActorPropertyAdapterI18n.tr("gui.director.actor.pose_tool.semantic_section"))) { Card.end(); return; }
        try {

            if (actor == null) {
                ImGui.textDisabled(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.ToolEditor.SELECT_ACTOR_FIRST));
                return;
            }

            ActorActionType[] actions = ActorActionType.values();
            int current = Math.max(0, Math.min(actionIndex.get(), actions.length - 1));
            ActorRigProfile rig = actor.getRigProfile();
            String currentLabel = ActorPropertyAdapterI18n.actionSemanticLabel(actions[current]);
            if (rig != null && !rig.supports(actions[current])) {
                currentLabel += ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.ToolEditor.RIG_NOT_SUPPORTED_SUFFIX);
            }

            PropertyRow.field(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.ToolEditor.ACTION_SEMANTIC));
            if (ImGui.beginCombo("##actorPoseAction", currentLabel)) {
                for (int i = 0; i < actions.length; i++) {
                    ActorActionType action = actions[i];
                    boolean supported = rig == null || rig.supports(action);
                    boolean selected = i == current;
                    if (!supported) {
                        ImGui.beginDisabled();
                    }
                    if (ImGui.selectable(ActorPropertyAdapterI18n.actionSemanticLabel(action), selected)) {
                        actionIndex.set(i);
                    }
                    if (!supported) {
                        ImGui.endDisabled();
                    }
                    if (selected) {
                        ImGui.setItemDefaultFocus();
                    }
                }
                ImGui.endCombo();
            }

            float[] intensity = { actionIntensity.get() };
            PropertyRow.field(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.INTENSITY));
            if (ImGui.sliderFloat("##actorPoseIntensity",
                    intensity, 0.0f, 1.0f, "%.2f")) {
                actionIntensity.set(intensity[0]);
            }

            float[] duration = { actionDuration.get() };
            PropertyRow.field(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.DURATION));
            if (ImGui.sliderFloat("##actorPoseDuration",
                    duration, 0.1f, 10.0f, "%.2fs")) {
                actionDuration.set(Math.max(0.1f, duration[0]));
            }

            PropertyRow.label(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.LOOP));
            if (ImGui.checkbox("##actorPoseLoop", actionLoop)) {
                // ImBoolean is updated by ImGui.
            }

            if (ImGui.button(Icons.ADD + " "
                    + com.director.i18n.ActorPropertyAdapterI18n.tr("gui.director.actor.pose_tool.create_action")
                    + "##createActorPoseClip")) {
                createActorActionClip(actor, actions[Math.max(0, Math.min(actionIndex.get(), actions.length - 1))]);
            }
            if (ImGui.isItemHovered()) {
                ImGui.setTooltip(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.ToolEditor.CREATE_POSE_TOOLTIP));
            }
            if(!actionCreationError.isEmpty()) ImGui.textWrapped(actionCreationError);
        } finally {
            Card.end();
        }
    }

    private void renderActorPathToolProperties(Actor actor) {
        ActorPathController controller = ActorPathController.getInstance();

        if (Card.begin("editor_tool.path_info", ActorPropertyAdapterI18n.tr("gui.director.actor.path.section_info"))) {
            ImGui.textWrapped(controller.editingPathDisplayName());
            ImGui.text(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.ToolEditor.ANCHOR_COUNT_FMT,
                    controller.getAnchorCount()));
            ImGui.text(ActorPropertyAdapterI18n.tr("gui.director.actor.path.length_fmt",
                    controller.getCurveLengthBlocks()));
            String targetKey = controller.isLibraryEditing() ? "gui.director.actor.path.target_library"
                    : controller.isRouteEditing() ? "gui.director.actor.path.target_route" : "gui.director.actor.path.target_draft";
            ImGui.textWrapped(ActorPropertyAdapterI18n.tr(targetKey));
            if (controller.isLibraryEditing()) {
                var model = DirectorServices.get().containerTimeline().getTimelineModel();
                UUID editingId = controller.getEditingLibraryPathId();
                if (model != null && editingId != null) {
                    int refs = com.director.actor.query.ActorPathReferences.referenceCount(model, editingId);
                    if (refs > 1) {
                        ImGui.textWrapped(ActorPropertyAdapterI18n.tr(
                                "gui.director.actor.path.shared_edit_warning", refs));
                    }
                }
            }
            if (!controller.getLastError().isEmpty()) ImGui.textWrapped(controller.getLastError());
        }
        Card.end();

        if (!Card.begin("editor_tool.path_drawing", ActorPropertyAdapterI18n.tr("gui.director.actor.path.section_draw"))) {
            Card.end();
        } else {
            try {
                ImGui.beginDisabled(controller.isReadOnly());
                PropertyRow.field(ActorPropertyAdapterI18n.tr("gui.director.actor.path.draw_mode"));
                int modeOrdinal = controller.getDrawMode().ordinal();
                ImInt drawMode = new ImInt(modeOrdinal);
                String[] drawLabels = {
                        ActorPropertyAdapterI18n.tr("gui.director.actor.path.draw_mode_anchor"),
                        ActorPropertyAdapterI18n.tr("gui.director.actor.path.draw_mode_ground")
                };
                if (ImGui.combo("##actorPathDrawMode", drawMode, drawLabels)) {
                    controller.setDrawMode(ActorPathController.DrawMode.values()[
                            Math.max(0, Math.min(drawMode.get(), drawLabels.length - 1))]);
                }
                if (controller.getDrawMode() == ActorPathController.DrawMode.GROUND_DRAW) {
                    ImGui.textWrapped(ActorPropertyAdapterI18n.tr("gui.director.actor.path.ground_draw_hint"));
                } else {
                    imgui.type.ImBoolean snap = new imgui.type.ImBoolean(controller.isSnapAnchorsToGround());
                    if (ImGui.checkbox(ActorPropertyAdapterI18n.tr("gui.director.actor.path.snap_ground")
                            + "##actorPathSnapGround", snap)) {
                        controller.setSnapAnchorsToGround(snap.get());
                    }
                    ImGui.textWrapped(ActorPropertyAdapterI18n.tr("gui.director.actor.path.anchor_draw_hint"));
                }
                ImGui.endDisabled();
            } finally {
                Card.end();
            }
        }

        if (Card.begin("editor_tool.path_shape", ActorPropertyAdapterI18n.tr("gui.director.actor.path.section_shape"))) {
            ImGui.beginDisabled(controller.isReadOnly());
            ActorRouteClip.InterpolationMode[] modes = ActorRouteClip.InterpolationMode.values();
            ImInt interpolation = new ImInt(controller.getInterpolationMode().ordinal());
            PropertyRow.field(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.ToolEditor.CURVE_TYPE));
            if (ImGui.combo("##actorPathInterpolation",
                    interpolation, ActorPropertyAdapterI18n.routeInterpolationLabels())) {
                controller.setInterpolationMode(modes[Math.max(0, Math.min(interpolation.get(), modes.length - 1))]);
            }
            ImGui.beginDisabled(!controller.canToggleClosedPath());
            imgui.type.ImBoolean closed = new imgui.type.ImBoolean(controller.isClosedPath());
            if (ImGui.checkbox(ActorPropertyAdapterI18n.tr("gui.director.actor.path.closed_loop")
                    + "##actorPathClosed", closed)) {
                controller.setClosedPath(closed.get());
            }
            if (ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) {
                ImGui.setTooltip(ActorPropertyAdapterI18n.tr("gui.director.actor.path.closed_loop_tip"));
            }
            ImGui.endDisabled();
            if (controller.isWholePathSelected()) {
                ImGui.textDisabled(ActorPropertyAdapterI18n.tr("gui.director.actor.path.whole_path_selected_hint"));
            }
            float half = Math.max(1f, (ImGui.getContentRegionAvailX() - ImGui.getStyle().getItemSpacingX()) * 0.5f);
            ImGui.beginDisabled(!controller.canInsertAnchor());
            if (ImGui.button(ActorPropertyAdapterI18n.tr("gui.director.actor.path.insert_anchor")
                    + "##actorPathInsert", half, 0)) {
                if (!controller.insertSelectedOrPreviewAnchor()) controller.armInsertAnchor();
            }
            if (ImGui.isItemHovered()) {
                ImGui.setTooltip(ActorPropertyAdapterI18n.tr("gui.director.actor.path.insert_anchor_tip"));
            }
            ImGui.endDisabled();
            ImGui.sameLine();
            ImGui.beginDisabled(!controller.canRemoveSelectedAnchor());
            if (ImGui.button(Icons.DELETE + " "
                    + ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.ToolEditor.DELETE_SELECTED_ANCHOR)
                    + "##actorPathDeleteAnchor", half, 0)) {
                controller.removeSelectedAnchor();
            }
            ImGui.endDisabled();
            ImGui.beginDisabled(!controller.isLibraryEditing() || controller.getAnchorCount() < 2);
            if (ImGui.button(ActorPropertyAdapterI18n.tr("gui.director.actor.path.project_ground")
                    + "##actorPathProjectGround", ImGui.getContentRegionAvailX(), 0)) {
                controller.projectEditingPathToGround();
            }
            if (ImGui.isItemHovered()) {
                ImGui.setTooltip(ActorPropertyAdapterI18n.tr("gui.director.actor.path.project_ground_tip"));
            }
            ImGui.endDisabled();
            ImGui.endDisabled();
        }
        Card.end();

        if (ImGui.collapsingHeader(ActorPropertyAdapterI18n.tr("gui.director.actor.path.section_advanced"))) {
            ImGui.textWrapped(ActorPropertyAdapterI18n.tr("gui.director.actor.path.advanced_hint"));
            ImGui.textDisabled(ActorPropertyAdapterI18n.tr("gui.director.actor.path.collision_hint"));
        }

        if (Card.begin("editor_tool.path_actions", ActorPropertyAdapterI18n.tr("gui.director.actor.path.section_actions"))) {
            float half = Math.max(1f, (ImGui.getContentRegionAvailX() - ImGui.getStyle().getItemSpacingX()) * 0.5f);
            ImGui.beginDisabled(controller.isReadOnly());
            if (ImGui.button(Icons.ADD + " " + ActorPropertyAdapterI18n.tr("gui.director.actor.path.new_path")
                    + "##actorPathNewTool", ImGui.getContentRegionAvailX(), 0)) {
                controller.startNewPath();
            }
            if (ImGui.isItemHovered()) {
                ImGui.setTooltip(ActorPropertyAdapterI18n.tr("gui.director.actor.path.new_path_tip"));
            }
            ImGui.endDisabled();
            if (ImGui.button(ActorPropertyAdapterI18n.tr("gui.director.actor.path.cancel_edit")
                    + "##actorPathCancel", half, 0)) {
                controller.cancelPathEdit();
            }
            ImGui.sameLine();
            ImGui.beginDisabled(controller.isReadOnly() || controller.getAnchorCount() < 2);
            if (ImGui.button(Icons.SAVE + " " + ActorPropertyAdapterI18n.tr("gui.director.actor.path.complete")
                    + "##actorPathSave", half, 0)) {
                controller.finalizePath();
            }
            ImGui.endDisabled();
            ImGui.separator();
            var timelineActors = collectTimelineActors();
            UUID hubActorId = ActorSelectionHub.getSelectedActorId();
            if (!Objects.equals(hubActorId, lastObservedHubActorId)) {
                lastObservedHubActorId = hubActorId;
                if (hubActorId != null) {
                    pathTargetActorId = hubActorId;
                }
            }
            Actor targetActor = resolveActorById(pathTargetActorId, timelineActors);
            if (targetActor == null && !timelineActors.isEmpty()) {
                targetActor = timelineActors.get(0);
                pathTargetActorId = targetActor.getActorId();
            } else if (targetActor == null && actor != null) {
                targetActor = actor;
                pathTargetActorId = actor.getActorId();
            }

            String targetLabel = targetActor != null
                    ? targetActor.getName()
                    : ActorPropertyAdapterI18n.tr("gui.director.actor.path.no_actor_option");
            ImGui.setNextItemWidth(ImGui.getContentRegionAvailX());
            if (ImGui.beginCombo("##actorPathTargetActor",
                    ActorPropertyAdapterI18n.tr("gui.director.actor.path.target_actor") + ": " + targetLabel)) {
                try {
                    if (timelineActors.isEmpty()) {
                        ImGui.textDisabled(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.ToolEditor.SELECT_ACTOR_FIRST));
                    } else {
                        for (Actor candidate : timelineActors) {
                            boolean selected = targetActor != null
                                    && candidate.getActorId().equals(targetActor.getActorId());
                            if (ImGui.selectable(candidate.getName() + "##pathTarget_" + candidate.getActorId(), selected)) {
                                pathTargetActorId = candidate.getActorId();
                                targetActor = candidate;
                                ActorSelectionHub.selectActor(candidate.getActorId());
                                lastObservedHubActorId = candidate.getActorId();
                            }
                        }
                    }
                } finally {
                    ImGui.endCombo();
                }
            }

            boolean canApplyToActor = !controller.isReadOnly() && controller.getAnchorCount() >= 2 && targetActor != null;
            String applyLabel = targetActor != null
                    ? ActorPropertyAdapterI18n.tr("gui.director.actor.path.apply_to_named_actor", targetActor.getName())
                    : ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.ToolEditor.APPLY_TO_ACTOR);
            ImGui.beginDisabled(!canApplyToActor);
            if (ImGui.button(Icons.ADD + " " + applyLabel + "##actorPathApplyActor", ImGui.getContentRegionAvailX(), 0)) {
                controller.applyPathToActor(targetActor.getActorId());
            }
            if (ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) {
                ImGui.setTooltip(targetActor == null
                        ? ActorPropertyAdapterI18n.tr("gui.director.actor.path.need_actor")
                        : ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.ToolEditor.APPLY_PATH_TOOLTIP));
            }
            ImGui.endDisabled();
            if (targetActor == null) {
                ImGui.textDisabled(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.ToolEditor.SELECT_ACTOR_FIRST));
            }
        }
        Card.end();
    }

    private void renderTransformHint() {
        if (Card.begin("editor_tool.transform_and_look_at", ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.ToolEditor.TRANSFORM_AND_LOOK_AT))) {
            ImGui.textWrapped(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.ToolEditor.TRANSFORM_HINT_1));
            ImGui.textWrapped(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.ToolEditor.TRANSFORM_HINT_2));
            ImGui.textWrapped(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.ToolEditor.TRANSFORM_HINT_3));
            ImGui.textDisabled(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.ToolEditor.TRANSFORM_HINT_4));
        }
        Card.end();
    }

    private Actor resolveSelectedActor() {
        UUID actorId = ActorSelectionHub.getSelectedActorId();
        if (actorId == null) {
            return null;
        }
        return ActorRegistryManager.getInstance().getActor(actorId).orElse(null);
    }

    private java.util.List<Actor> collectTimelineActors() {
        var result = new java.util.ArrayList<Actor>();
        var seen = new java.util.HashSet<UUID>();
        TimelineModel model = DirectorServices.isInitialized()
                ? DirectorServices.get().containerTimeline().getTimelineModel() : null;
        if (model != null) {
            for (var track : model.getAllTracks()) {
                if (track.getType() != com.director.timeline.model.TrackType.ACTOR) continue;
                var payload = track.getActorTrackPayload();
                if (payload == null || payload.getActorRef() == null) continue;
                UUID id = payload.getActorRef().getActorId();
                if (id == null || !seen.add(id)) continue;
                ActorRegistryManager.getInstance().getActor(id).ifPresent(result::add);
            }
        }
        return result;
    }

    private static Actor resolveActorById(UUID actorId, java.util.List<Actor> candidates) {
        if (actorId == null) return null;
        for (Actor candidate : candidates) {
            if (actorId.equals(candidate.getActorId())) return candidate;
        }
        return null;
    }

    private void createActorPoseClip(Actor actor) {
        if(actor==null) return;
        var model=DirectorServices.get().containerTimeline().getTimelineModel();
        try {
            var owner=com.director.ui.actor.pose.ActorAnimationAssetEditing.resolveActorTrack(model,actor.getActorId());
            var created=com.director.ui.actor.track.ActorTrackClipAuthoringService.getInstance().createPose(model,owner,poseDuration.get(),clip->{
                clip.setOverrideBody(poseBody.get());clip.setOverrideHead(poseHead.get());clip.setOverrideArms(poseArms.get());clip.setOverrideLegs(poseLegs.get());
                clip.setHeadPitch((float)Math.toRadians(poseHeadPitchDeg.get()));clip.setHeadYaw((float)Math.toRadians(poseHeadYawDeg.get()));
                clip.setBodyPitch((float)Math.toRadians(poseBodyPitchDeg.get()));clip.setBodyYaw((float)Math.toRadians(poseBodyYawDeg.get()));clip.setBodyRoll((float)Math.toRadians(poseBodyRollDeg.get()));
                clip.setLeftArmPitch((float)Math.toRadians(poseLeftArmDeg.get()));clip.setRightArmPitch((float)Math.toRadians(poseRightArmDeg.get()));
                clip.setLeftLegPitch((float)Math.toRadians(poseLeftLegDeg.get()));clip.setRightLegPitch((float)Math.toRadians(poseRightLegDeg.get()));
            });
            var authoring = com.director.ui.actor.track.ActorTrackClipAuthoringService.getInstance();
            actionCreationError=created==null?refusal(authoring.lastRefusal()):"";
            if (created != null) authoring.focusCreatedInterval(model, created);
        } catch(RuntimeException failure){actionCreationError=failure.getMessage();}
    }

    private String actionCreationError="";
    private void createActorActionClip(Actor actor,ActorActionType action) {
        if(actor==null) return;
        var model=DirectorServices.get().containerTimeline().getTimelineModel();
        try {
            var owner=com.director.ui.actor.pose.ActorAnimationAssetEditing.resolveActorTrack(model,actor.getActorId());
            var authoring=com.director.ui.actor.track.ActorTrackClipAuthoringService.getInstance();
            var created=authoring.createAction(model,owner,action,actionDuration.get(),actionIntensity.get(),actionLoop.get());
            actionCreationError=created==null?refusal(authoring.lastRefusal()):"";
            if (created != null) authoring.focusCreatedInterval(model, created);
        } catch(RuntimeException failure) {actionCreationError=failure.getMessage();}
    }

    private static String refusal(String key) {
        if (key == null || key.isBlank()) return tr("gui.director.actor.track.create_rejected");
        String text = tr(key);
        return text == null || text.isBlank() || text.equals(key)
                ? tr("gui.director.actor.track.create_rejected") : text;
    }

    private static String tr(String key) {
        return DirectorI18n.translate(key);
    }

    private static String tr(String key, Object... args) {
        return DirectorI18n.translate(key, args);
    }
}
