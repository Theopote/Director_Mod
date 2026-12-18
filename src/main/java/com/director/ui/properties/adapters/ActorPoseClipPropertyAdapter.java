package com.director.ui.properties.adapters;

import com.director.i18n.ActorPropertyAdapterI18n;
import com.director.i18n.DirectorLang;
import com.director.ui.properties.IPropertyAdapter;
import com.director.ui.properties.PropertyRow;
import com.director.ui.properties.Card;

import com.director.ui.theme.Icons;
import com.director.ui.theme.UITheme;
import com.director.timeline.model.entity.ActorPoseClip;
import imgui.ImGui;

public final class ActorPoseClipPropertyAdapter implements IPropertyAdapter<ActorPoseClip> {
    private final com.director.ui.properties.actor.ActorClipInspectorGesture gesture = new com.director.ui.properties.actor.ActorClipInspectorGesture();
    @Override
    public Class<ActorPoseClip> getTargetType() {
        return ActorPoseClip.class;
    }

    @Override
    public String getAdapterName() {
        return Icons.ANIMATION + " " + ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Pose.ADAPTER_NAME);
    }

    @Override
    public boolean renderProperties(ActorPoseClip source) {
        return renderInterval(source, null);
    }

    public boolean renderInterval(ActorPoseClip source, com.director.timeline.model.entity.EntitySpawnClip spawn) {
        var draft = gesture.begin(source, spawn);
        if (!(draft instanceof ActorPoseClip clip)) { gesture.end(); return false; }
        var wrapper = spawn == null ? source.getTimelineClip() : spawn.getTimelineClip();
        var track = wrapper == null ? null : wrapper.getParentTrack();
        var owner = track == null ? null : track.getActorTrackPayload();
        var actor = owner == null || owner.getActorRef() == null ? null
                : com.director.actor.ActorRegistryManager.getInstance().getActor(owner.getActorRef().getActorId()).orElse(null);
        boolean supported = com.director.actor.ActorBehaviorCapabilities.supportsLegacyPose(actor);
        ImGui.textWrapped(ActorPropertyAdapterI18n.tr("gui.director.actor.pose_edit.sampling_hint"));
        if (!supported) com.director.ui.feedback.InlineNotice.draw(com.director.ui.feedback.InlineNotice.Level.WARNING, ActorPropertyAdapterI18n.tr("gui.director.actor.pose_edit.unsupported"));
        if (!source.getKeyframes().isEmpty()) ImGui.textWrapped(ActorPropertyAdapterI18n.tr("gui.director.actor.pose_edit.keys_hint"));
        ImGui.beginDisabled(!supported);
        UITheme.title(getAdapterName());

        if (Card.begin("actor_pose_clip.section_basic", ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Common.SECTION_BASIC))) {
            PropertyRow.value("时间范围", String.format(java.util.Locale.ROOT, "%.2fs → %.2fs", clip.getStartTime(), clip.getEndTime()));
            PropertyRow.value("持续时长", String.format(java.util.Locale.ROOT, "%.2fs", clip.getLength()));
        }
        Card.end();

        if (Card.begin("actor_pose_clip.section_override", ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Pose.SECTION_OVERRIDE))) {
            if (ImGui.beginTable("##poseOverrideGrid", 2, imgui.flag.ImGuiTableFlags.SizingStretchSame)) {
                ImGui.tableNextRow();
                ImGui.tableNextColumn();
                boolean toggleBody = ImGui.checkbox(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Pose.BODY) + "##poseBodyEnabled", clip.isOverrideBody());
                if (toggleBody) clip.setOverrideBody(!clip.isOverrideBody());
                gesture.observe("overrideBody", toggleBody);

                ImGui.tableNextColumn();
                boolean toggleHead = ImGui.checkbox(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Pose.HEAD) + "##poseHeadEnabled", clip.isOverrideHead());
                if (toggleHead) clip.setOverrideHead(!clip.isOverrideHead());
                gesture.observe("overrideHead", toggleHead);

                ImGui.tableNextRow();
                ImGui.tableNextColumn();
                boolean toggleArms = ImGui.checkbox(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Pose.ARMS) + "##poseArmsEnabled", clip.isOverrideArms());
                if (toggleArms) clip.setOverrideArms(!clip.isOverrideArms());
                gesture.observe("overrideArms", toggleArms);

                ImGui.tableNextColumn();
                boolean toggleLegs = ImGui.checkbox(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Pose.LEGS) + "##poseLegsEnabled", clip.isOverrideLegs());
                if (toggleLegs) clip.setOverrideLegs(!clip.isOverrideLegs());
                gesture.observe("overrideLegs", toggleLegs);
                ImGui.endTable();
            }
        }
        Card.end();

        if (Card.beginIf(clip.isOverrideHead(), "actor_pose_clip.section_head", ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Pose.SECTION_HEAD))) {
            radSlider(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Pose.HEAD_PITCH) + "##poseHeadPitch",
                    clip.getHeadPitch(), clip::setHeadPitch);
            radSlider(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Pose.HEAD_YAW) + "##poseHeadYaw",
                    clip.getHeadYaw(), clip::setHeadYaw);
            if (ImGui.smallButton(Icons.REFRESH + " 归零##resetPoseHead")) {
                clip.setHeadPitch(0f);
                clip.setHeadYaw(0f);
                gesture.requestCommit();
            }
        }
        Card.end();

        if (Card.beginIf(clip.isOverrideBody(), "actor_pose_clip.section_body", ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Pose.SECTION_BODY))) {
            radSlider(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Pose.BODY_PITCH) + "##poseBodyPitch",
                    clip.getBodyPitch(), clip::setBodyPitch);
            radSlider(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Pose.BODY_YAW) + "##poseBodyYaw",
                    clip.getBodyYaw(), clip::setBodyYaw);
            radSlider(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Pose.BODY_ROLL) + "##poseBodyRoll",
                    clip.getBodyRoll(), clip::setBodyRoll);
            if (ImGui.smallButton(Icons.REFRESH + " 归零##resetPoseBody")) {
                clip.setBodyPitch(0f);
                clip.setBodyYaw(0f);
                clip.setBodyRoll(0f);
                gesture.requestCommit();
            }
        }
        Card.end();

        if (Card.beginIf(clip.isOverrideArms(), "actor_pose_clip.section_arms", ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Pose.SECTION_ARMS))) {
            ImGui.textWrapped(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Pose.ARM_RANGE_HINT));
            String leftArm = ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Pose.LEFT_ARM);
            String rightArm = ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Pose.RIGHT_ARM);
            radSlider(leftArm + " 俯仰##poseLeftArmPitch",
                    clip.getLeftArmPitch(), clip::setLeftArmPitch);
            radSlider(leftArm + " 偏航##poseLeftArmYaw",
                    clip.getLeftArmYaw(), clip::setLeftArmYaw);
            radSlider(leftArm + " 翻滚##poseLeftArmRoll",
                    clip.getLeftArmRoll(), clip::setLeftArmRoll);
            radSlider(rightArm + " 俯仰##poseRightArmPitch",
                    clip.getRightArmPitch(), clip::setRightArmPitch);
            radSlider(rightArm + " 偏航##poseRightArmYaw",
                    clip.getRightArmYaw(), clip::setRightArmYaw);
            radSlider(rightArm + " 翻滚##poseRightArmRoll",
                    clip.getRightArmRoll(), clip::setRightArmRoll);
            if (ImGui.smallButton(Icons.REFRESH + " 归零##resetPoseArms")) {
                clip.setLeftArmPitch(0f);
                clip.setLeftArmYaw(0f);
                clip.setLeftArmRoll(0f);
                clip.setRightArmPitch(0f);
                clip.setRightArmYaw(0f);
                clip.setRightArmRoll(0f);
                gesture.requestCommit();
            }
        }
        Card.end();

        if (Card.beginIf(clip.isOverrideLegs(), "actor_pose_clip.section_legs", ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Pose.SECTION_LEGS))) {
            radSlider(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Pose.LEFT_LEG) + "##poseLeftLeg",
                    clip.getLeftLegPitch(), clip::setLeftLegPitch);
            radSlider(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Pose.RIGHT_LEG) + "##poseRightLeg",
                    clip.getRightLegPitch(), clip::setRightLegPitch);
            if (ImGui.smallButton(Icons.REFRESH + " 归零##resetPoseLegs")) {
                clip.setLeftLegPitch(0f);
                clip.setRightLegPitch(0f);
                gesture.requestCommit();
            }
        }
        Card.end();

        ImGui.endDisabled();
        gesture.end();
        return false;
    }

    private boolean radSlider(String label, float radians, FloatSetter setter) {
        float[] degrees = {(float) Math.toDegrees(radians)};
        int id = label.indexOf("##");
        // If no "##" separator is present, treat the whole label as the display name and
        // use an empty ImGui id suffix — prevents StringIndexOutOfBoundsException.
        String displayLabel = id >= 0 ? label.substring(0, id) : label;
        String imguiId      = id >= 0 ? label.substring(id)    : "##";
        PropertyRow.field(displayLabel);
        boolean changed = ImGui.sliderFloat(imguiId, degrees, -90.0f, 90.0f,
                "%.1f");
        if (changed) setter.set((float) Math.toRadians(degrees[0]));
        gesture.observe(label,changed);
        return changed;
    }

    @FunctionalInterface
    private interface FloatSetter {
        void set(float value);
    }
}
