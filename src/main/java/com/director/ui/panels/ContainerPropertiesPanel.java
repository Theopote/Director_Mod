package com.director.ui.panels;

import com.director.ui.theme.UITheme;
import com.director.core.container.*;
import com.director.ui.properties.Card;
import com.director.i18n.DirectorI18n;
import com.director.i18n.DirectorLang;
import com.director.ui.container.ContainerColorPicker;
import com.director.ui.container.ContainerPanelController;
import com.director.ui.util.UIUtils;
import imgui.ImGui;
import imgui.flag.ImGuiCol;
import imgui.flag.ImGuiCond;
import imgui.flag.ImGuiInputTextFlags;
import imgui.type.ImInt;
import imgui.type.ImString;

import java.util.UUID;

/**
 * 【重构版】
 * 容器属性面板 —— 仅负责编辑容器自身属性。
 * （不再操作时间线，不再持有命令历史）
 * <p>
 * 本面板是「纯 UI」、无业务逻辑，所有修改都通过 Controller 执行命令。
 */
public class ContainerPropertiesPanel {

    private final ImString nameBuffer = UIUtils.createInputBuffer(UIUtils.DEFAULT_NAME_MAX_CHARACTERS);
    private final ImString descBuffer = UIUtils.createInputBuffer(UIUtils.DEFAULT_DESCRIPTION_MAX_CHARACTERS);
    private final ImInt typeIndex = new ImInt(0);
    private final ImInt animModeIndex = new ImInt(0);
    private final float[] tagColorBuffer = new float[4];
    private final ImString easingBuffer = new ImString(64);

    private static final ContainerType[] AVAILABLE_TYPES;

    static {
        ContainerType[] allTypes = ContainerType.values();
        java.util.List<ContainerType> available = new java.util.ArrayList<>();
        for (ContainerType type : allTypes) {
            if (type != ContainerType.GROUP) {
                available.add(type);
            }
        }
        AVAILABLE_TYPES = available.toArray(new ContainerType[0]);
    }

    private UUID currentEditingContainerId = null;
    private String lastSyncedName = null;
    private String lastSyncedDesc = null;
    private Integer lastSyncedTagColor = null;
    private String lastSyncedEasing = null;
    private boolean durationDragging = false;
    private float durationEditValue = 0f;
    private boolean delayDragging = false;
    private float delayEditValue = 0f;

    private final ContainerPanelController controller;

    public ContainerPropertiesPanel(ContainerPanelController controller) {
        this.controller = controller;
    }

    private static String tr(String key) {
        return DirectorI18n.translate(key);
    }

    private static String tr(String key, Object... args) {
        return DirectorI18n.translate(key, args);
    }

    private static String[] buildTypeNames() {
        String[] names = new String[AVAILABLE_TYPES.length];
        for (int i = 0; i < AVAILABLE_TYPES.length; i++) {
            names[i] = AVAILABLE_TYPES[i].getDisplayName();
        }
        return names;
    }

    private static String[] buildAnimationModeNames(AnimationMode[] modes) {
        String[] names = new String[modes.length];
        for (int i = 0; i < modes.length; i++) {
            names[i] = modes[i].getDisplayName();
        }
        return names;
    }

    public void render(Container container) {
        if (container == null) {
            renderEmptyState();
            return;
        }

        syncBuffersIfNeeded(container);

        try {
            if (ImGui.beginChild("ContainerProperties", 0, 0, false)) {
                renderContainerInfo(container);

                renderBasicProperties(container);
                ImGui.spacing();

                renderAnimationPreset(container);
                ImGui.spacing();

                renderVisualProperties(container);
                ImGui.spacing();

                renderReadonlyInfo(container);
            }
        } finally {
            ImGui.endChild();
        }
    }

    private void syncBuffersIfNeeded(Container container) {
        boolean switched = currentEditingContainerId == null || !currentEditingContainerId.equals(container.getId());
        currentEditingContainerId = container.getId();

        if (switched) {
            durationDragging = false;
            delayDragging = false;
        }

        // 即使未切换容器，外部修改（左侧内联重命名 / Ctrl+Z 撤销）也同步刷新未在编辑的缓冲区
        String modelName = container.getName() != null ? container.getName() : "";
        if (switched || !modelName.equals(lastSyncedName)) {
            nameBuffer.set(modelName);
            lastSyncedName = modelName;
        }

        Object descObj = container.getMetadata("description", "");
        String modelDesc = descObj != null ? descObj.toString() : "";
        if (switched || !modelDesc.equals(lastSyncedDesc)) {
            descBuffer.set(modelDesc);
            lastSyncedDesc = modelDesc;
        }

        ContainerType currentType = container.getType();
        int currentTypeIndex = 0;
        for (int i = 0; i < AVAILABLE_TYPES.length; i++) {
            if (AVAILABLE_TYPES[i] == currentType) {
                currentTypeIndex = i;
                break;
            }
        }
        typeIndex.set(currentTypeIndex);

        Integer tagColor = (Integer) container.getMetadata("tagColor", null);
        if (switched || !java.util.Objects.equals(tagColor, lastSyncedTagColor)) {
            int defaultColor = tagColor != null ? tagColor : 0xFFFFFFFF;
            float[] colorArray = ContainerColorPicker.colorIntToFloat(defaultColor);
            System.arraycopy(colorArray, 0, tagColorBuffer, 0, 4);
            lastSyncedTagColor = tagColor;
        }

        ContainerAnimationPreset syncPreset = container.getDefaultAnimationPreset();
        animModeIndex.set(syncPreset.getMode().ordinal());
        String modelEasing = syncPreset.getEasing() != null ? syncPreset.getEasing() : "";
        if (switched || !modelEasing.equals(lastSyncedEasing)) {
            easingBuffer.set(modelEasing);
            lastSyncedEasing = modelEasing;
        }
    }

    private void renderEmptyState() {
        ImGui.textDisabled(tr(DirectorLang.Properties.EmbeddedContainer.EMPTY_NO_SELECTION));
        ImGui.spacing();
        ImGui.textWrapped(tr(DirectorLang.Properties.EmbeddedContainer.EMPTY_HINT));
    }

    private void renderContainerInfo(Container container) {
        UITheme.colored(UITheme.Semantic.SUCCESS,
                container.getType().getIcon() + " " + container.getName());
        ImGui.sameLine();
        ImGui.textDisabled("(ID: " + container.getId().toString().substring(0, 8) + ")");
        ImGui.spacing();
    }

    private void renderBasicProperties(Container container) {
        // 默认展开基础属性卡片，打开右侧属性区即可直接改名/改类型
        ImGui.setNextItemOpen(true, ImGuiCond.Once);
        if (!Card.begin("embeddedContainer1", tr(DirectorLang.Properties.EmbeddedContainer.BASIC_PROPERTIES), true)) { Card.end(); return; }
        try {

            boolean nameEnterPressed = ImGui.inputText(tr(DirectorLang.Properties.EmbeddedContainer.NAME), nameBuffer,
                    ImGuiInputTextFlags.AutoSelectAll | ImGuiInputTextFlags.EnterReturnsTrue);
            if (nameEnterPressed || ImGui.isItemDeactivatedAfterEdit()) {
                String newName = UIUtils.cleanString(nameBuffer.get());
                if (!newName.isEmpty() && !newName.equals(container.getName())) {
                    controller.renameContainer(container.getId(), newName);
                    lastSyncedName = newName;
                }
            }

            int currentTypeIndex = 0;
            ContainerType currentType = container.getType();
            for (int i = 0; i < AVAILABLE_TYPES.length; i++) {
                if (AVAILABLE_TYPES[i] == currentType) {
                    currentTypeIndex = i;
                    break;
                }
            }
            typeIndex.set(currentTypeIndex);

            if (ImGui.combo(tr(DirectorLang.Properties.EmbeddedContainer.TYPE), typeIndex, buildTypeNames())) {
                ContainerType newType = AVAILABLE_TYPES[typeIndex.get()];
                if (newType != currentType) {
                    controller.setContainerType(container.getId(), newType);
                }
            }
            if (ImGui.isItemHovered()) {
                ImGui.setTooltip(tr(DirectorLang.Properties.EmbeddedContainer.TYPE_TOOLTIP));
            }

            ImGui.inputTextMultiline(tr(DirectorLang.Properties.EmbeddedContainer.DESCRIPTION), descBuffer, 0, UITheme.scaled(55f));
            if (ImGui.isItemDeactivatedAfterEdit()) {
                String cleaned = UIUtils.cleanString(descBuffer.get());
                if (!cleaned.equals(lastSyncedDesc)) {
                    controller.setMetadata(container.getId(), "description", cleaned);
                    lastSyncedDesc = cleaned;
                }
            }
        } finally {
            Card.end();
        }
    }

    private void renderAnimationPreset(Container container) {
        ImGui.setNextItemOpen(false, ImGuiCond.Once);
        if (!Card.begin("embeddedContainer2", tr(DirectorLang.Properties.EmbeddedContainer.ANIMATION_PRESET), false)) { Card.end(); return; }
        try {

            ContainerAnimationPreset preset = container.getDefaultAnimationPreset();
            var variant = container.getType() == ContainerType.DEMOLITION
                    ? com.director.ui.properties.adapters.TimelineClipUiVariant.DEMOLITION
                    : com.director.ui.properties.adapters.TimelineClipUiVariant.CONTAINER;
            AnimationMode[] modes = com.director.ui.properties.adapters.TimelineClipAnimationPolicy.forVariant(variant).availableModes();

            boolean valid = java.util.Arrays.asList(modes).contains(preset.getMode());
            if (ImGui.beginCombo(tr(DirectorLang.Properties.EmbeddedContainer.APPEAR_MODE), preset.getMode().getDisplayName())) {
                try {
                    for (AnimationMode mode : modes) {
                        if (ImGui.selectable(mode.getDisplayName(), mode == preset.getMode()))
                            controller.setPresetMode(container.getId(), mode);
                    }
                } finally { ImGui.endCombo(); }
            }
            if (!valid) ImGui.textWrapped(tr("gui.director.container.preset_mode_invalid"));

            ImGui.pushStyleColor(ImGuiCol.Text, 0.6f, 0.6f, 0.6f, 1.0f);
            ImGui.textWrapped(preset.getMode().getDescription());
            ImGui.popStyleColor();

            ImGui.spacing();

            float dur = durationDragging ? durationEditValue : preset.getSuggestedDuration();
            float[] durBuf = { dur };
            if (ImGui.sliderFloat(tr(DirectorLang.Properties.EmbeddedContainer.SUGGESTED_DURATION), durBuf,
                    ContainerAnimationPreset.MIN_SUGGESTED_DURATION,
                    ContainerAnimationPreset.MAX_SUGGESTED_DURATION, "%.2fs")) {
                durationDragging = true;
                durationEditValue = durBuf[0];
            }
            if (ImGui.isItemDeactivatedAfterEdit() && durationDragging) {
                durationDragging = false;
                if (Float.compare(durationEditValue, preset.getSuggestedDuration()) != 0) {
                    controller.setPresetDuration(container.getId(), durationEditValue);
                }
            }
            if (ImGui.isItemHovered()) {
                ImGui.setTooltip(tr(DirectorLang.Properties.EmbeddedContainer.SUGGESTED_DURATION_TOOLTIP));
            }

            float delay = delayDragging ? delayEditValue : preset.getDelay();
            float[] delayBuf = { delay };
            if (ImGui.sliderFloat(tr(DirectorLang.Properties.EmbeddedContainer.DEFAULT_DELAY), delayBuf, 0f, 10f, "%.1fs")) {
                delayDragging = true;
                delayEditValue = delayBuf[0];
            }
            if (ImGui.isItemDeactivatedAfterEdit() && delayDragging) {
                delayDragging = false;
                if (Float.compare(delayEditValue, preset.getDelay()) != 0) {
                    controller.setPresetDelay(container.getId(), delayEditValue);
                }
            }

            if (ImGui.beginCombo(tr(DirectorLang.Properties.EmbeddedContainer.EASING_CURVE), com.director.core.animation.easing.EasingFunction.fromString(easingBuffer.get()).getDisplayName())) {
                try {
                    for (var easing : com.director.core.animation.easing.EasingFunction.values()) {
                        if (ImGui.selectable(easing.getDisplayName(), easing.name().equals(easingBuffer.get()))) {
                            controller.setPresetEasing(container.getId(), easing.name());
                            easingBuffer.set(easing.name());
                        }
                    }
                } finally { ImGui.endCombo(); }
            }

            ImGui.spacing();
            ImGui.textDisabled(tr(DirectorLang.Properties.EmbeddedContainer.PRESET_HINT));
        } finally {
            Card.end();
        }
    }

    private void renderVisualProperties(Container container) {
        ImGui.setNextItemOpen(false, ImGuiCond.Once);
        if (!Card.begin("embeddedContainer3", tr(DirectorLang.Properties.EmbeddedContainer.CONTAINER_PROPERTIES), false)) { Card.end(); return; }
        try {

            ImGui.text(tr(DirectorLang.Properties.EmbeddedContainer.UI_TAG_COLOR));
            if (ImGui.isItemHovered()) {
                ImGui.setTooltip(tr(DirectorLang.Properties.EmbeddedContainer.UI_TAG_COLOR_TOOLTIP));
            }

            String tagColorLabel = tr(DirectorLang.Properties.EmbeddedContainer.TAG_COLOR_PICKER);
            if (ContainerColorPicker.renderColorPicker(tagColorLabel, tagColorBuffer)) {
                int newTagColor = ContainerColorPicker.colorFloatToInt(tagColorBuffer);
                controller.setMetadata(container.getId(), "tagColor", newTagColor);
            }

            ImGui.sameLine();
            if (ImGui.button(tr(DirectorLang.Properties.EmbeddedContainer.CLEAR) + "##clearTagColor")) {
                controller.setMetadata(container.getId(), "tagColor", null);
                float[] defaultColorArray = ContainerColorPicker.colorIntToFloat(0xFFFFFFFF);
                System.arraycopy(defaultColorArray, 0, tagColorBuffer, 0, 4);
                currentEditingContainerId = null;
            }
            if (ImGui.isItemHovered()) {
                ImGui.setTooltip(tr(DirectorLang.Properties.EmbeddedContainer.CLEAR_TAG_TOOLTIP));
            }

            ImGui.separator();

            boolean onTimeline = com.director.core.DirectorServices.get().containerTimeline()
                    .isContainerOnTimeline(container.getId());
            boolean inGroup = container.getParent() != null;
            boolean lockDisabled = onTimeline || inGroup;
            boolean locked = container.isLocked();
            if (lockDisabled) ImGui.beginDisabled();
            try {
                if (ImGui.checkbox(tr(DirectorLang.Properties.EmbeddedContainer.LOCKED), locked) && !lockDisabled) {
                    controller.setContainerLocked(container.getId(), !locked);
                }
            } finally {
                if (lockDisabled) ImGui.endDisabled();
            }
            if (ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) {
                if (onTimeline) {
                    ImGui.setTooltip(tr(DirectorLang.ContainerPanel.Tree.LOCK_TIMELINE_TOOLTIP));
                } else if (inGroup) {
                    ImGui.setTooltip("组内容器的锁定状态由所属组统一控制");
                } else {
                    ImGui.setTooltip(tr(DirectorLang.Properties.EmbeddedContainer.LOCKED_TOOLTIP));
                }
            }

            ImGui.sameLine();

            boolean visibilityDisabled = onTimeline || locked;
            ContainerState currentState = container.getState();
            boolean isVisible = currentState == ContainerState.VISIBLE;
            if (visibilityDisabled) ImGui.beginDisabled();
            try {
                if (ImGui.checkbox(tr(DirectorLang.Properties.EmbeddedContainer.VISIBLE), isVisible) && !visibilityDisabled) {
                    controller.toggleContainerState(container.getId());
                }
            } finally {
                if (visibilityDisabled) ImGui.endDisabled();
            }
            if (ImGui.isItemHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenDisabled)) {
                if (onTimeline) {
                    ImGui.setTooltip(tr(DirectorLang.ContainerPanel.Tree.VISIBILITY_TIMELINE_TOOLTIP));
                } else if (locked) {
                    ImGui.setTooltip(tr(DirectorLang.ContainerPanel.Tree.VISIBILITY_LOCKED_TOOLTIP));
                } else {
                    ImGui.setTooltip(isVisible
                        ? tr(DirectorLang.Properties.EmbeddedContainer.HIDE_TOOLTIP)
                        : tr(DirectorLang.Properties.EmbeddedContainer.SHOW_TOOLTIP));
                }
            }
        } finally {
            Card.end();
        }
    }

    private void renderReadonlyInfo(Container container) {
        ImGui.setNextItemOpen(false, ImGuiCond.Once);
        if (!Card.begin("embeddedContainer4", tr(DirectorLang.Properties.EmbeddedContainer.STATS), false)) { Card.end(); return; }
        try {

            ImGui.text(tr(DirectorLang.Properties.EmbeddedContainer.BLOCK_COUNT, container.getBlockCount()));
            ImGui.text(tr(DirectorLang.Properties.EmbeddedContainer.CHILD_COUNT, container.getChildren().size()));
            ImGui.text(tr(DirectorLang.Properties.EmbeddedContainer.TOTAL_BLOCKS, container.getTotalBlockCount()));

            Container.BoundingBox bbox = container.getBoundingBox();
            ImGui.text(tr(DirectorLang.Properties.EmbeddedContainer.SIZE_VOLUME,
                    bbox.getWidth(), bbox.getHeight(), bbox.getDepth(), bbox.getVolume()));

            if (container.getCenter() != null) {
                ImGui.text(tr(DirectorLang.Properties.EmbeddedContainer.CENTER, container.getCenter()));
            }

            ImGui.textDisabled(tr(DirectorLang.Properties.EmbeddedContainer.CREATED_AT,
                    new java.util.Date(container.getCreatedTime())));
            ImGui.textDisabled(tr(DirectorLang.Properties.EmbeddedContainer.MODIFIED_AT,
                    new java.util.Date(container.getModifiedTime())));
        } finally {
            Card.end();
        }
    }
}
