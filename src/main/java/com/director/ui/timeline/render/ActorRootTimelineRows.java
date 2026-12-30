package com.director.ui.timeline.render;

import com.director.timeline.model.*;
import com.director.timeline.model.entity.*;
import com.director.core.DirectorServices;
import com.director.ui.actor.selection.ActorSelectionHub;
import imgui.*;
import imgui.flag.ImGuiMouseButton;
import java.util.*;

/** Root TRS rows are a view of one shared key, not three independent keys. */
final class ActorRootTimelineRows {
    private com.director.ui.actor.pose.ActorRootKeyframeTimeSession drag;
    private boolean menuRequested;
    private long menuRevision;
    private String rejection;
    private static final String POPUP = "ActorRootKeyActions";
    private float dragMouseX, previewTime;
    private TimelineTrack channelOwner;
    private int channelRow = -1;
    private float dragPixelsPerSecond;
    boolean isDragging() { return drag != null || marquee != null; }
    void cancel() { if (drag != null) drag.cancel(); drag = null; marquee = null; menuRequested = false; }
    boolean updateDrag(TimelineModel model) {
        if (drag == null) return false;
        if (drag.model() != model || !drag.isCurrent() || ImGui.isKeyPressed(imgui.flag.ImGuiKey.Escape)
                || com.director.ui.actor.gizmo.ActorGizmoController.getInstance().isDragging()
                || com.director.ui.actor.pose.ActorBoneGizmoController.getInstance().isDragging()) { cancel(); return true; }
        float delta = (ImGui.getMousePosX() - dragMouseX) / Math.max(1, dragPixelsPerSecond);
        float target = drag.originalTime() + delta;
        if (model.isSnapToGridEnabled() && !ImGui.getIO().getKeyAlt()) target = model.snapToGrid(target);
        previewTime = Math.max(drag.start(), Math.min(drag.end(), target));
        ImGui.setTooltip(net.minecraft.client.resource.language.I18n.translate("gui.director.actor.root_rows.drag", previewTime));
        if (ImGui.isMouseReleased(ImGuiMouseButton.Left)) {
            var session = drag; drag = null;
            if (Math.abs(ImGui.getMousePosX() - dragMouseX) >= 3
                    && ImGui.isWindowHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenBlockedByActiveItem)) {
                if (session.commit(previewTime)) {
                    var moved=selected.stream().map(session::movedKey).toList();
                    selected.clear();selected.addAll(moved);focusKey=session.movedKey(session.key());
                    model.setCurrentTime(previewTime);
                }
            } else session.cancel();
        } else if (!ImGui.isMouseDown(ImGuiMouseButton.Left)) cancel();
        return true;
    }
    private record Marquee(TimelineModel model, TimelineTrack owner, EntityClip clip, long revision,
            float x, float y, float left, float right, float top, float bottom, float rowsTop,
            boolean additive, List<Float> viewport, Map<EntityClipKeyframe, Float> times) {}
    private Marquee marquee;
    private static List<Float> viewport(float left, float right, float top, float height, float scroll, TimelineRenderMath math) {
        return List.of(left, right, top, height, scroll, math.getPixelsPerSecond(), math.timeToX(0), math.getRowLayout().totalHeight());
    }
    static Set<EntityClipKeyframe> rectangle(Map<EntityClipKeyframe, Float> times, float x1, float y1, float x2, float y2,
                                             float rowsTop, TimelineRenderMath math) {
        Set<EntityClipKeyframe> result = new LinkedHashSet<>();
        for (var entry : times.entrySet()) for (int row = 0; row < COUNT; row++) {
            float x = math.timeToX(entry.getValue()), y = rowsTop + (row + .5f) * ActorBoneTimelineRows.CHILD_HEIGHT;
            if (entry.getKey().hasChannel(1 << row) && x >= Math.min(x1, x2) && x <= Math.max(x1, x2) && y >= Math.min(y1, y2) && y <= Math.max(y1, y2)) result.add(entry.getKey());
        }
        return result;
    }
    void beginMarquee(TimelineModel model, TimelineTrack track, float mx, float my, float left, float right,
                      float top, float height, float scroll, float rowsTop, TimelineRenderMath math, boolean additive) {
        if (!(model.getSelectedClip() instanceof EntityTimelineClip wrapper) || wrapper.getParentTrack() != track
                || !clips(track).contains(wrapper.getEntityClip())) { ImGui.setTooltip(tr("marquee_hint")); return; }
        var clip = wrapper.getEntityClip();
        if (model.isPlaying() || model.isScrubbing()) return;
        var times = new LinkedHashMap<EntityClipKeyframe, Float>();
        clip.getKeyframes().forEach(k ->  { if (inRange(clip, k)) times.put(k, k.getTime()); });
        boolean keep = additive && focusModel == model && focusClip == clip;
        inspectorOwner=this;focusModel = model; focusOwner = track; focusClip = clip;
        marquee = new Marquee(model, track, clip, model.getActorEditContextRevision(), mx, my, left, right,
                Math.max(top, rowsTop), Math.min(top + height, rowsTop + COUNT * ActorBoneTimelineRows.CHILD_HEIGHT), rowsTop,
                keep, viewport(left, right, top, height, scroll, math), Collections.unmodifiableMap(times));
    }
    boolean updateMarquee(TimelineModel model, float left, float right, float top, float height, float scroll, TimelineRenderMath math) {
        if (marquee == null) return false;
        var box = marquee;
        var times = new LinkedHashMap<EntityClipKeyframe, Float>(); box.clip().getKeyframes().forEach(k -> { if (inRange(box.clip(), k)) times.put(k, k.getTime()); });
        if (box.model() != model || box.revision() != model.getActorEditContextRevision()
                || model.getSelectedClip() != box.clip().getTimelineClip() || !model.getAllTracks().contains(box.owner())
                || !clips(box.owner()).contains(box.clip()) || !times.equals(box.times())
                || !box.viewport().equals(viewport(left, right, top, height, scroll, math))
                || model.isPlaying() || model.isScrubbing()
                || com.director.ui.actor.gizmo.ActorGizmoController.getInstance().isDragging()
                || com.director.ui.actor.pose.ActorBoneGizmoController.getInstance().isDragging()
                || ImGui.isKeyPressed(imgui.flag.ImGuiKey.Escape)
                || !ImGui.isWindowHovered(imgui.flag.ImGuiHoveredFlags.AllowWhenBlockedByActiveItem)) { marquee = null; return true; }
        float mx = Math.clamp(ImGui.getMousePosX(), box.left(), box.right());
        float my = Math.clamp(ImGui.getMousePosY(), box.top(), box.bottom());
        boolean active = Math.hypot(mx - box.x(), my - box.y()) >= 4;
        var inside = active ? rectangle(times, box.x(), box.y(), mx, my, box.rowsTop(), math) : Set.<EntityClipKeyframe>of();
        if (active) {
            var draw = ImGui.getWindowDrawList(); draw.pushClipRect(box.left(), box.top(), box.right(), box.bottom(), true);
            try {
                draw.addRectFilled(Math.min(mx, box.x()), Math.min(my, box.y()), Math.max(mx, box.x()), Math.max(my, box.y()), TimelineColors.rgba(80,160,230,40));
                draw.addRect(Math.min(mx, box.x()), Math.min(my, box.y()), Math.max(mx, box.x()), Math.max(my, box.y()), TimelineColors.rgba(100,190,255,220));
            } finally { draw.popClipRect(); }
        }
        ImGui.setTooltip(tr("marquee_hint"));
        if (ImGui.isMouseReleased(ImGuiMouseButton.Left)) {
            marquee = null;
            if (!box.additive()) selected.clear();
            selected.addAll(inside); focusKey = selected.isEmpty() ? null : selected.iterator().next();
        } else if (!ImGui.isMouseDown(ImGuiMouseButton.Left)) marquee = null;
        return true;
    }
    private final com.director.ui.actor.pose.ActorRootKeyframeClipboard clipboard = new com.director.ui.actor.pose.ActorRootKeyframeClipboard();
    private static ActorRootTimelineRows inspectorOwner;
    private TimelineModel focusModel;
    private TimelineTrack focusOwner;
    private EntityClip focusClip;
    private EntityClipKeyframe focusKey;
    private final Set<EntityClipKeyframe> selected = new LinkedHashSet<>();
    void clearFocus() { selected.clear(); focusModel = null; focusOwner = null; focusClip = null; focusKey = null; }
    void focus(TimelineModel model, TimelineTrack owner, EntityClip clip, EntityClipKeyframe key) {
        clearFocus(); select(model, owner, clip, key, false);
    }
    void select(TimelineModel model, TimelineTrack owner, EntityClip clip, EntityClipKeyframe key, boolean additive) {
        if ((!additive && !selected.contains(key)) || focusModel != model || focusOwner != owner || focusClip != clip) selected.clear();
        inspectorOwner=this;focusModel = model; focusOwner = owner; focusClip = clip; focusKey = key;
        if (additive && selected.contains(key)) selected.remove(key); else selected.add(key);
    }
    static ActorRootKeyPropertyUI.Selection inspection(TimelineModel model) {
        var rows=inspectorOwner;
        if(rows==null || rows.focusModel!=model || rows.focusClip==null || model.getSelectedClip()!=rows.focusClip.getTimelineClip()
                || !model.getAllTracks().contains(rows.focusOwner) || rows.focusOwner.getActorTrackPayload()==null
                || !rows.focusOwner.getActorTrackPayload().getClips().contains(rows.focusClip) || rows.selected.isEmpty()) return null;
        var keys=rows.selected.stream().filter(rows.focusClip.getKeyframes()::contains).toList();
        if(keys.isEmpty()) return null;
        return new ActorRootKeyPropertyUI.Selection(rows.focusOwner,rows.focusClip,keys,rows.channelRow>=0?1<<rows.channelRow:7);
    }
    static void leaveInspection() {if(inspectorOwner!=null) inspectorOwner.clearFocus();inspectorOwner=null;}
    boolean handleKeyCommand(TimelineModel model, String action) {
        if (focusModel != model || focusClip == null || model.getSelectedClip() != focusClip.getTimelineClip()
                || !model.getAllTracks().contains(focusOwner)) { clearFocus(); return false; }
        // Key focus must never fall through to operations on the actor reference.
        if (isDragging()) return true;
        execute(model, action);
        return true;
    }
    boolean execute(TimelineModel model, String action) {
        rejection = null;
        if (focusModel != model || focusClip == null || model.getSelectedClip() != focusClip.getTimelineClip()
                || !model.getAllTracks().contains(focusOwner) || isDragging()) { rejection = "unavailable"; return false; }
        boolean live = !selected.isEmpty() && focusClip.getKeyframes().containsAll(selected);
        if (!action.equals("paste") && !live) { rejection = "no_selection"; return false; }
        if (action.equals("copy")) return clipboard.copyChannels(focusClip, selected, channelRow>=0 ? 1<<channelRow : 7);
        if (!com.director.ui.actor.pose.ActorRootKeyframeEditing.editable(model, focusOwner, focusClip)) {
            rejection = "readonly"; return false;
        }
        if (action.equals("delete") || action.equals("cut")) {
            if (action.equals("cut") && !clipboard.copyChannels(focusClip, selected, channelRow>=0 ? 1<<channelRow : 7)) return false;
            return com.director.ui.actor.pose.ActorRootKeyframeEditing.deleteChannels(model, focusOwner, focusClip, selected, channelRow >= 0 ? 1 << channelRow : 7);
        }
        if (action.equals("paste")) {
            var pasted = clipboard.pasteAll(model, focusOwner, focusClip);
            if (!pasted.isEmpty()) { selected.clear(); selected.addAll(pasted); focusKey = pasted.getFirst(); return true; }
            rejection = "paste_rejected";
        }
        return false;
    }
    String rejection() { return rejection; }
    boolean renderMenu(TimelineModel model) {
        if (!menuRequested) {
            if (ImGui.beginPopup(POPUP)) {
                try { ImGui.closeCurrentPopup(); } finally { ImGui.endPopup(); }
                return true;
            }
            return false;
        }
        if (ImGui.beginPopup(POPUP)) {
            try {
                if (model != focusModel || menuRevision != model.getActorEditContextRevision()
                        || model.getSelectedClip() != focusClip.getTimelineClip() || !model.getAllTracks().contains(focusOwner)
                        || ImGui.isKeyPressed(imgui.flag.ImGuiKey.Escape)) {
                    menuRequested = false; ImGui.closeCurrentPopup(); return true;
                }
                ImGui.text(tr("menu_title"));
                var live = selected.stream().filter(focusClip.getKeyframes()::contains).toList();
                ImGui.text(net.minecraft.client.resource.language.I18n.translate("gui.director.actor.root_rows.selected_count", live.size()));
                if (!live.isEmpty()) {
                    float first = live.stream().map(EntityClipKeyframe::getTime).min(Float::compare).orElse(0f);
                    float last = live.stream().map(EntityClipKeyframe::getTime).max(Float::compare).orElse(0f);
                    ImGui.text(net.minecraft.client.resource.language.I18n.translate("gui.director.actor.root_rows.time_range", first, last));
                }
                ImGui.separator();
                for (String action : List.of("copy", "cut", "delete", "paste")) {
                    if (ImGui.button(tr(action))) {
                        if (execute(model, action)) { menuRequested = false; ImGui.closeCurrentPopup(); }
                    }
                }
                if (rejection != null) ImGui.textWrapped(tr(rejection));
                ImGui.textWrapped(tr("whole_key_hint"));
            } finally { ImGui.endPopup(); }
            return true;
        }
        if (!ImGui.isPopupOpen(POPUP)) menuRequested = false;
        return false;
    }
    static final int COUNT = 3;
    record Hit(EntityClip clip, EntityClipKeyframe key, float x) {}
    static List<EntityClip> clips(TimelineTrack track) {
        var payload = track.getActorTrackPayload();
        return payload == null ? List.of() : payload.getClips().stream()
                .filter(c -> c instanceof EntitySpawnClip || c instanceof EntityTransformClip).toList();
    }
    static boolean selectedAt(TimelineModel model, EntityClip clip, EntityClipKeyframe key) {
        return model.getSelectedClip() == clip.getTimelineClip() && Math.abs(key.getTime() - model.getCurrentTime()) <= 1e-4f;
    }
    private static boolean inRange(EntityClip clip, EntityClipKeyframe key) {
        return key.getTime() >= clip.getStartTime() && key.getTime() <= clip.getEndTime();
    }

    private static String tr(String key) {
        return net.minecraft.client.resource.language.I18n.translate("gui.director.actor.root_rows." + key);
    }
    void render(ImDrawList draw, TimelineModel model, TimelineTrack track, float x, float left, float right,
                float top, TimelineRenderMath math) {
        float height = ActorBoneTimelineRows.CHILD_HEIGHT;
        String[] labels = {tr("position"), tr("rotation"), tr("scale")};
        int[] colors = {TimelineColors.actorChannelColor(0),TimelineColors.actorChannelColor(1),TimelineColors.actorChannelColor(2)};
        for (int row = 0; row < COUNT; row++) {
            float y = top + row * height;
            boolean selectedChannel=channelOwner == track && channelRow == row
                    && Objects.equals(ActorSelectionHub.getSelectedActorId(),track.getActorTrackPayload().getActorRef().getActorId());
            draw.addRectFilled(x, y, right, y + height, selectedChannel
                    ? TimelineColors.rgba(45,70,92,255)
                    : (row&1)==0 ? TimelineColors.COLOR_ACTOR_CHILD_BG : TimelineColors.COLOR_ACTOR_CHILD_BG_ALT);
            if(selectedChannel) draw.addRectFilled(x+4,y+3,x+7,y+height-3,colors[row]);
            if(row==0) draw.addLine(x,(float)Math.floor(y)+.5f,right,(float)Math.floor(y)+.5f,
                    TimelineColors.COLOR_ACTOR_BONE_SEPARATOR);
            draw.pushClipRect(x, y, left - 24, y + height, true);
            draw.addText(x + 16, y + 4, TimelineColors.COLOR_TEXT_LIGHT, labels[row]); draw.popClipRect();
            var target = editTarget(model, track);
            int bit = 1 << row;
            boolean has = target != null && target.getKeyframes().stream().anyMatch(k -> k.hasChannel(bit) && Math.abs(k.getTime()-model.getCurrentTime())<=1e-4f);
            float bx=left-12, by=y+height/2;
            boolean allowed=target != null && com.director.ui.actor.pose.ActorRootKeyframeEditing.editable(model,track,target)
                    && (row==2 || !com.director.ui.actor.pose.ActorMovementSource.routeOwnsInterval(model,track));
            int bc=allowed?colors[row]:TimelineColors.rgba(100,100,100,255);
            if(has) draw.addQuadFilled(bx,by-5,bx+5,by,bx,by+5,bx-5,by,bc);
            else draw.addQuad(bx,by-5,bx+5,by,bx,by+5,bx-5,by,bc);
            if(ImGui.isWindowHovered() && Math.abs(ImGui.getMousePosX()-bx)<10 && Math.abs(ImGui.getMousePosY()-by)<10)
                ImGui.setTooltip(allowed ? (has ? "更新" : "插入") + labels[row] + "关键帧" : "当前通道不可写入关键帧");
            draw.addLine(left, y, left, y + height, TimelineColors.COLOR_SEPARATOR_LINE);
            float separatorY=(float)Math.floor(y+height)-.5f;
            draw.addLine(x,separatorY,right,separatorY,TimelineColors.COLOR_ACTOR_CHILD_SEPARATOR);
            draw.pushClipRect(left, y, right, y + height, true);
            try {
                // Draw outgoing tween segment indicators on the Position sub-track (row == 0)
                if (row == 0) {
                    float ky = y + height / 2f;
                    for (var clip : clips(track)) {
                        var posKeys = new ArrayList<EntityClipKeyframe>();
                        for (var k : clip.getKeyframes()) {
                            if (k.hasChannel(EntityClipKeyframe.POSITION) && inRange(clip, k)) posKeys.add(k);
                        }
                        if (posKeys.size() < 2) continue;
                        posKeys.sort(Comparator.comparingDouble(EntityClipKeyframe::getTime));
                        boolean muted = clip.isMuted() || track.isMuted();
                        for (int i = 0; i < posKeys.size() - 1; i++) {
                            var a = posKeys.get(i);
                            var b = posKeys.get(i + 1);
                            float ta = (drag != null && (drag.channels() & 1) != 0 && drag.contains(a) && drag.clip() == clip) ? drag.previewTime(a, previewTime) : a.getTime();
                            float tb = (drag != null && (drag.channels() & 1) != 0 && drag.contains(b) && drag.clip() == clip) ? drag.previewTime(b, previewTime) : b.getTime();
                            float x1 = math.timeToX(ta);
                            float x2 = math.timeToX(tb);
                            if (x2 < left || x1 > right || x2 - x1 < 4f) continue;
                            drawPositionTweenSegment(draw, x1 + 4f, x2 - 4f, ky, y + height - 3f, a, muted);
                            if (drag == null && ImGui.isWindowHovered()) {
                                float mx = ImGui.getMousePosX(), my = ImGui.getMousePosY();
                                if (mx > x1 + 6f && mx < x2 - 6f && Math.abs(my - ky) <= 6f) {
                                    ImGui.setTooltip(describeTweenSegment(a));
                                }
                            }
                        }
                    }
                }
                for (var clip : clips(track)) for (var key : clip.getKeyframes()) {
                    if (!key.hasChannel(1 << row)) continue;
                    float kx = math.timeToX(drag != null && (drag.channels() & (1<<row))!=0 && drag.contains(key) && drag.clip() == clip ? drag.previewTime(key, previewTime) : key.getTime()), ky = y + height / 2;
                    if (kx < left - 6 || kx > right + 6) continue;
                    boolean trimmed = !inRange(clip, key);
                    int color = trimmed || clip.isMuted() || track.isMuted() ? TimelineColors.rgba(110,110,110,255)
                            : (focusModel == model && focusClip == clip && model.getSelectedClip() == clip.getTimelineClip() && selected.contains(key) || selectedAt(model,clip,key)) ? TimelineColors.rgba(255,255,255,255) : colors[row];
                    draw.addQuadFilled(kx,ky-5,kx+5,ky,kx,ky+5,kx-5,ky,color);
                    if (drag == null && ImGui.isWindowHovered() && Math.abs(ImGui.getMousePosX() - kx) <= 7
                            && Math.abs(ImGui.getMousePosY() - ky) <= 7) ImGui.setTooltip(trimmed ? tr("trimmed_key") : tr("selection_hint"));
                }
            } finally { draw.popClipRect(); }
        }
    }

    private static void drawPositionTweenSegment(ImDrawList draw, float x1, float x2, float ky, float bottomY,
                                                 EntityClipKeyframe fromKey, boolean muted) {
        if (x2 <= x1) return;
        if (fromKey.getInterpolation() == TimelineInterpolation.STEP) {
            int col = muted ? TimelineColors.rgba(95, 95, 95, 160) : TimelineColors.rgba(210, 180, 105, 190);
            draw.addLine(x1, ky + 3f, x2, ky + 3f, col, 1.5f);
            draw.addLine(x2, ky + 3f, x2, ky - 3f, col, 1.5f);
            return;
        }
        var mode = fromKey.getSegmentMotionMode();
        if (mode == EntityClipKeyframe.SegmentMotionMode.GROUND_FOLLOW) {
            int col = muted ? TimelineColors.rgba(95, 95, 95, 160) : TimelineColors.rgba(96, 204, 120, 210);
            int fill = muted ? TimelineColors.rgba(95, 95, 95, 45) : TimelineColors.rgba(96, 204, 120, 55);
            draw.addRectFilled(x1, ky - 2f, x2, bottomY, fill);
            draw.addLine(x1, bottomY, x2, bottomY, col, 2.0f);
            return;
        }
        if (mode == EntityClipKeyframe.SegmentMotionMode.NAVIGATE) {
            boolean climb = fromKey.isNavigatedHasClimb();
            boolean baked = fromKey.getNavigatedWaypoints().size() >= 2;
            int col = muted ? TimelineColors.rgba(95, 95, 95, 160)
                    : !baked ? TimelineColors.rgba(160, 160, 160, 170)
                    : climb ? TimelineColors.rgba(244, 168, 56, 230)
                    : TimelineColors.rgba(64, 204, 232, 220);
            int fill = muted ? TimelineColors.rgba(95, 95, 95, 40)
                    : climb ? TimelineColors.rgba(244, 168, 56, 55)
                    : TimelineColors.rgba(64, 204, 232, 48);
            draw.addRectFilled(x1, ky - 3f, x2, ky + 3f, fill);
            draw.addLine(x1, ky, x2, ky, col, 1.6f);
            float step = climb ? 10f : 12f;
            for (float px = x1 + 6f; px < x2 - 4f; px += step) {
                if (climb) {
                    draw.addLine(px - 2.5f, ky + 2.5f, px + 2.5f, ky - 2.5f, col, 1.5f);
                } else {
                    draw.addCircleFilled(px, ky, 1.8f, col);
                }
            }
            return;
        }
        // FREE interpolation: crisp straight line for LINEAR, subtle S-curve for SMOOTH
        int col = muted ? TimelineColors.rgba(95, 95, 95, 150) : TimelineColors.rgba(116, 198, 255, 165);
        if (fromKey.getInterpolation() == TimelineInterpolation.SMOOTH) {
            float mid = (x1 + x2) * 0.5f;
            draw.addBezierCubic(x1, ky + 2.5f, mid, ky + 2.5f, mid, ky - 2.5f, x2, ky - 2.5f, col, 1.5f, 12);
        } else {
            draw.addLine(x1, ky, x2, ky, col, 1.5f);
        }
    }

    private static String describeTweenSegment(EntityClipKeyframe fromKey) {
        if (fromKey.getInterpolation() == TimelineInterpolation.STEP) {
            return "补间模式：阶梯跳变 (STEP)";
        }
        return switch (fromKey.getSegmentMotionMode()) {
            case GROUND_FOLLOW -> "补间模式：贴地行走（强制贴合实体地面）";
            case NAVIGATE -> fromKey.getNavigatedWaypoints().size() >= 2
                    ? (fromKey.isNavigatedHasClimb()
                    ? "补间模式：智能寻路（已烘焙 " + fromKey.getNavigatedWaypoints().size() + " 航点 · 含爬墙翻越）"
                    : "补间模式：智能寻路（已烘焙 " + fromKey.getNavigatedWaypoints().size() + " 航点 · 地面绕障）")
                    : "补间模式：智能寻路（未烘焙，回退直线）";
            case FREE -> fromKey.getInterpolation() == TimelineInterpolation.SMOOTH
                    ? "补间模式：自由平滑插值 (SMOOTH)"
                    : "补间模式：自由直线插值 (LINEAR)";
        };
    }
    private static EntityClip editTarget(TimelineModel model, TimelineTrack track) {
        if (model.getSelectedClip() instanceof EntityTimelineClip wrapper && wrapper.getParentTrack()==track && clips(track).contains(wrapper.getEntityClip())) return wrapper.getEntityClip();
        return com.director.ui.actor.gizmo.ActorTransformEditSession.resolveLiveSpawn(model, track);
    }
    boolean click(TimelineModel model, TimelineTrack track, float mouseX, float left, int row, TimelineRenderMath math) {
        if (row < 0 || row >= COUNT) return false;
        boolean rightClick = ImGui.isMouseClicked(ImGuiMouseButton.Right);
        if (!ImGui.isMouseClicked(ImGuiMouseButton.Left) && !rightClick) return true;
        var preferred = model.getSelectedClip();
        List<Hit> hits = new ArrayList<>();
        if (mouseX >= left) for (var clip : clips(track)) for (var key : clip.getKeyframes()) {
                    if (!key.hasChannel(1 << row) || !inRange(clip, key)) continue;
            float x = math.timeToX(key.getTime());
            if (Math.abs(x - mouseX) <= 7) hits.add(new Hit(clip,key,x));
        }
        var preferredHits = hits.stream().filter(h -> h.clip().getTimelineClip() == preferred).toList();
        if (!preferredHits.isEmpty()) hits = new ArrayList<>(preferredHits);
        if (hits.size() > 1) { ImGui.setTooltip(tr("ambiguous")); return true; }
        com.director.ui.actor.pose.ActorBoneSelectionController.getInstance().deactivate();
        ActorSelectionHub.selectActor(track.getActorTrackPayload().getActorRef().getActorId());
        var tools=com.director.ui.tools.ToolRegistry.get(); tools.initializeIfNeeded();
        tools.activate(com.director.ui.tools.ToolRegistry.ACTOR_SELECT_TOOL_ID);
        var gizmo=com.director.ui.actor.gizmo.ActorGizmoController.getInstance();
        gizmo.setPreferredMode(new com.director.client.gizmo.GizmoMode[]{com.director.client.gizmo.GizmoMode.TRANSLATE,
                com.director.client.gizmo.GizmoMode.ROTATE,com.director.client.gizmo.GizmoMode.SCALE}[row]);
        gizmo.setTargetActor(track.getActorTrackPayload().getActorRef().getActorId());
        channelOwner=track; channelRow=row;
        if (!rightClick && mouseX>=left-24 && mouseX<left) {
            var target=editTarget(model,track);
            if(target!=null) {
                var payload=new ActorTrack(); payload.addClip(target);
                var sample=new com.director.timeline.playback.entity.EntityClipSampler(payload).sampleSnapshot(model.getCurrentTime());
                var key=com.director.ui.actor.pose.ActorRootKeyframeEditing.writeChannel(model,track,target,1<<row,
                        row==0?sample.position:row==1?sample.rotation:sample.scale);
                if(key!=null) { model.setSelectedClip(target.getTimelineClip()); focus(model,track,target,key); }
            }
            return true;
        }
        if (hits.isEmpty() && mouseX < left) clearFocus();
        if (hits.size() == 1) {
            var hit = hits.getFirst();
            model.setSelectedClip(hit.clip().getTimelineClip()); model.setCurrentTime(hit.key().getTime());
            DirectorServices.get().uiSelection().setCurrentSelection(hit.clip().getTimelineClip());
            select(model, track, hit.clip(), hit.key(), !rightClick && ImGui.getIO().getKeyCtrl());
            if (!rightClick && !ImGui.getIO().getKeyCtrl()
                    && com.director.ui.actor.pose.ActorRootKeyframeEditing.editable(model, track, hit.clip())) {
                try {
                    drag = new com.director.ui.actor.pose.ActorRootKeyframeTimeSession(model, track, hit.clip(), hit.key(), selected, 1 << row);
                    dragMouseX = mouseX; dragPixelsPerSecond = math.getPixelsPerSecond(); previewTime = hit.key().getTime();
                } catch (IllegalArgumentException unavailable) { cancel(); }
            }
        }
        if (rightClick && model.getSelectedClip() instanceof EntityTimelineClip wrapper
                && wrapper.getParentTrack() == track && clips(track).contains(wrapper.getEntityClip())) {
            if (focusModel != model || focusClip != wrapper.getEntityClip()) clearFocus();
            focusModel = model; focusOwner = track; focusClip = wrapper.getEntityClip();
            cancel(); rejection = null; menuRevision = model.getActorEditContextRevision();
            menuRequested = true; ImGui.openPopup(POPUP);
        }
        return true;
    }
}
