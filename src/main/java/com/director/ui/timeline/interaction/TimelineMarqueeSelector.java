package com.director.ui.timeline.interaction;

import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineSelectable;
import com.director.timeline.model.TimelineTrack;
import com.director.ui.timeline.render.TimelineColors;
import com.director.ui.timeline.render.TimelineRenderer;
import imgui.ImDrawList;
import imgui.ImGui;
import imgui.ImGuiIO;
import imgui.flag.ImGuiMouseButton;

import java.util.ArrayList;
import java.util.List;

/**
 * 时间轴框选（Marquee Select）逻辑。
 */
public final class TimelineMarqueeSelector {

    private static final float ACTIVATION_THRESHOLD_PX = 4.0f;

    public interface SelectionSync {
        void onSelectionCleared();

        void onMarqueeSelectionApplied(List<Object> selected, Object lastSelected);
    }

    private final TimelineModel model;
    private final TimelineRenderer renderer;
    private final TimelineInteractionManager interactionManager;
    private final SelectionSync selectionSync;

    private boolean candidate;
    private boolean active;
    private float startX;
    private float startY;
    private float curX;
    private float curY;

    public TimelineMarqueeSelector(
            TimelineModel model,
            TimelineRenderer renderer,
            TimelineInteractionManager interactionManager,
            SelectionSync selectionSync) {
        this.model = model;
        this.renderer = renderer;
        this.interactionManager = interactionManager;
        this.selectionSync = selectionSync;
    }

    public void startCandidate(float mouseX, float mouseY) {
        if (interactionManager.isInteracting()) {
            return;
        }
        candidate = true;
        active = false;
        startX = mouseX;
        startY = mouseY;
        curX = mouseX;
        curY = mouseY;
    }

    public void update(float contentX, float trackAreaTop, float scrollY) {
        if (!candidate) {
            return;
        }

        if (ImGui.isMouseDown(ImGuiMouseButton.Left)) {
            curX = ImGui.getMousePosX();
            curY = ImGui.getMousePosY();

            if (!active) {
                float dx = curX - startX;
                float dy = curY - startY;
                if ((dx * dx + dy * dy) >= (ACTIVATION_THRESHOLD_PX * ACTIVATION_THRESHOLD_PX)) {
                    active = true;
                }
            }
            return;
        }

        if (!active) {
            model.clearSelection();
            selectionSync.onSelectionCleared();
        } else {
            applySelection(contentX, trackAreaTop, scrollY);
        }

        candidate = false;
        active = false;
    }

    public void renderOverlay(ImDrawList drawList) {
        if (!active) {
            return;
        }

        float x1 = Math.min(startX, curX);
        float y1 = Math.min(startY, curY);
        float x2 = Math.max(startX, curX);
        float y2 = Math.max(startY, curY);
        boolean crossing = isCrossingMode(startX, curX);

        // Left -> Right: blue (Window / Contained); Right -> Left: green (Crossing / Touch)
        int fill = crossing ? TimelineColors.rgba(70, 210, 130, 38) : TimelineColors.rgba(80, 160, 255, 38);
        int border = crossing ? TimelineColors.rgba(70, 210, 130, 210) : TimelineColors.rgba(80, 160, 255, 200);
        drawList.addRectFilled(x1, y1, x2, y2, fill, 2.0f);
        drawList.addRect(x1, y1, x2, y2, border, 2.0f, 0, 1.5f);
    }

    /** Right-to-left drag enters crossing (touch) mode; left-to-right enters window (contained) mode. */
    public static boolean isCrossingMode(float startX, float curX) {
        return curX < startX;
    }

    /** Pure hit test for a clip rectangle against marquee box {@code [x1,x2] x [y1,y2]}. */
    public static boolean matchesClip(
            boolean crossing,
            float clipLeft, float clipRight, float clipTop, float clipBottom,
            float x1, float x2, float y1, float y2) {
        if (crossing) {
            return clipRight >= x1 && clipLeft <= x2 && clipBottom >= y1 && clipTop <= y2;
        }
        return clipLeft >= x1 && clipRight <= x2 && clipTop >= y1 && clipBottom <= y2;
    }

    /** Pure hit test for a keyframe center {@code (kx, ky)} against marquee box {@code [x1,x2] x [y1,y2]}. */
    public static boolean matchesKeyframe(
            boolean crossing,
            float kx, float ky, float radius,
            float x1, float x2, float y1, float y2) {
        float pad = crossing ? radius : 0f;
        return kx >= (x1 - pad) && kx <= (x2 + pad) && ky >= (y1 - pad) && ky <= (y2 + pad);
    }

    private void applySelection(float contentX, float trackAreaTop, float scrollY) {
        float x1 = Math.min(startX, curX);
        float y1 = Math.min(startY, curY);
        float x2 = Math.max(startX, curX);
        float y2 = Math.max(startY, curY);
        boolean crossing = isCrossingMode(startX, curX);

        ImGuiIO io = ImGui.getIO();
        boolean additive = io.getKeyCtrl();

        float pps = model.getPixelsPerSecond();
        float scrollX = model.getScrollX();
        float r = TimelineRenderer.getKeyframeHitRadius();

        var layout = renderer.getMath().getRowLayout();
        int startIdx = layout == null ? renderer.yToTrackIndex(y1 - trackAreaTop, scrollY)
                : layout.ownerAt(Math.max(0, y1 - trackAreaTop + scrollY));
        int endIdx = layout == null ? renderer.yToTrackIndex(y2 - trackAreaTop, scrollY)
                : layout.ownerAt(Math.min(Math.nextDown(layout.totalHeight()), y2 - trackAreaTop + scrollY));
        if (startIdx < 0) {
            startIdx = 0;
        }
        if (endIdx < 0) {
            endIdx = 0;
        }
        int maxIdx = model.getTrackCount() - 1;
        if (maxIdx < 0) {
            return;
        }
        startIdx = Math.max(0, Math.min(maxIdx, startIdx));
        endIdx = Math.max(0, Math.min(maxIdx, endIdx));
        if (endIdx < startIdx) {
            int tmp = startIdx;
            startIdx = endIdx;
            endIdx = tmp;
        }

        List<Object> selected = new ArrayList<>();

        for (int idx = startIdx; idx <= endIdx; idx++) {
            TimelineTrack track = model.getTrackAt(idx);
            if (track == null || !track.isVisible()) {
                continue;
            }
            if (renderer.getActorGroupFolders().isTrackHidden(track)) {
                continue;
            }

            float trackTop = trackAreaTop + renderer.getMath().trackContentY(idx) - scrollY;
            float headerHeight = renderer.trackHeight(idx);
            float bandHeight = TimelineRenderer.clipBandHeight(headerHeight);
            float centerY = trackTop + bandHeight / 2f;

            List<TimelineClip> clips = track.getClips();
            if (clips != null) {
                for (TimelineClip clip : clips) {
                    if (clip == null) {
                        continue;
                    }
                    float bandOffset = TimelineRenderer.clipBandOffset(clip, headerHeight);
                    float clipTop = trackTop + bandOffset + 2f;
                    float clipBottom = trackTop + bandOffset + bandHeight - 2f;
                    float clipLeft = contentX + (clip.getStartTime() * pps) - scrollX;
                    float clipRight = contentX + (clip.getEndTime() * pps) - scrollX;

                    if (matchesClip(crossing, clipLeft, clipRight, clipTop, clipBottom, x1, x2, y1, y2)) {
                        selected.add(clip);
                    }

                    float clipCenter = centerY + bandOffset;
                    List<com.director.timeline.model.clip.ClipKeyframe> kfs = clip.getClipKeyframes();
                    if (kfs != null && !kfs.isEmpty()) {
                        for (com.director.timeline.model.clip.ClipKeyframe kf : kfs) {
                            if (kf == null) {
                                continue;
                            }
                            float kx = contentX + (kf.getTime() * pps) - scrollX;
                            if (matchesKeyframe(crossing, kx, clipCenter, r, x1, x2, y1, y2)) {
                                selected.add(kf);
                            }
                        }
                    }
                }
            }

            if (track.getType() == com.director.timeline.model.TrackType.CAMERA && track.hasCameraPathClips()) {
                float pathTop = trackTop + 4f;
                float pathBottom = trackTop + headerHeight - 4f;
                for (com.director.timeline.model.camera.path.CameraPathClip pathClip : track.getCameraPathClips()) {
                    if (pathClip == null || !pathClip.isEnabled()) {
                        continue;
                    }
                    float clipLeft = contentX + (pathClip.getStartTime() * pps) - scrollX;
                    float clipRight = contentX + (pathClip.getEndTime() * pps) - scrollX;
                    if (matchesClip(crossing, clipLeft, clipRight, pathTop, pathBottom, x1, x2, y1, y2)) {
                        selected.add(pathClip);
                    } else if (pathClip instanceof com.director.timeline.model.camera.path.CustomPathClip custom
                            && custom.hasKeyframes()) {
                        float pathCenterY = (pathTop + pathBottom) * 0.5f;
                        for (com.director.timeline.model.camera.CameraKeyframe kf : custom.getKeyframes()) {
                            if (kf == null) continue;
                            float kx = contentX + (kf.getTime() * pps) - scrollX;
                            if (matchesKeyframe(crossing, kx, pathCenterY, r, x1, x2, y1, y2)) {
                                selected.add(kf);
                            }
                        }
                    }
                }
            }

            if (track.hasAutomationKeyframes()) {
                for (TimelineSelectable kf : track.getAutomationKeyframes()) {
                    if (kf == null) {
                        continue;
                    }
                    float kx = contentX + (kf.getStartTime() * pps) - scrollX;
                    if (matchesKeyframe(crossing, kx, centerY, r, x1, x2, y1, y2)) {
                        selected.add(kf);
                    }
                }
            }
        }

        model.addItemsToSelection(selected, !additive);
        if (!selected.isEmpty()) {
            selectionSync.onMarqueeSelectionApplied(selected, selected.getLast());
        } else if (!additive) {
            selectionSync.onSelectionCleared();
        }
    }
}
