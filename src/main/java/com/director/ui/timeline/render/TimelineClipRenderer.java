package com.director.ui.timeline.render;

import com.director.actor.action.ActorActionType;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineInterpolation;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.entity.ActorActionClip;
import com.director.timeline.model.entity.EntityTimelineClip;
import com.director.timeline.model.entity.TimelineClipVisualType;
import imgui.ImDrawList;
import imgui.ImGui;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.List;

/**
 * 时间线 Clip 渲染器（v9.0）
 * 
 * <p>职责：
 * <ul>
 *   <li>渲染 Clip 矩形（带高光效果）</li>
 *   <li>渲染关键帧（垂直指示线 + 关键帧点）</li>
 *   <li>渲染 Clip 文本标签</li>
 *   <li>渲染调整手柄（左右两侧）</li>
 * </ul>
 * 
 * @author Director Team
 * @version 9.0
 */
public final class TimelineClipRenderer {

    final FlowKeyInteraction flowKeys=new FlowKeyInteraction();
    private static final Logger logger = LoggerFactory.getLogger(TimelineClipRenderer.class);

    // ========== 布局常量 ==========
    
    /**
     * 片段高度（像素）
     * 
     * <p>片段在轨道上的实际显示高度。
     * 轨道高度为 22px，片段上下各留 1px 内边距，实际渲染高度约 18px。
     */
    public static final float CLIP_HEIGHT = 20.0f;
    
    /**
     * 片段垂直内边距（像素）
     * 
     * <p>片段上下两侧的内边距。
     * 轨道高度 22px 时，与 clipTop/clipBottom 公式中的 ±1 配合，使片段视觉高度约 18px。
     */
    static final float CLIP_VERT_PADDING = 1.0f;
    
    /**
     * 片段文本 X 偏移（像素）
     * 
     * <p>片段标签文本距离片段左边缘的偏移量。
     */
    private static final float CLIP_TEXT_OFFSET_X = 6.0f;
    
    /**
     * 调整手柄宽度（像素）
     * 
     * <p>片段左右两侧用于调整宽度的拖拽手柄宽度。
     * 注意：虽然不再渲染视觉手柄，但此常量仍用于命中检测逻辑。
     */
    private static final float RESIZE_HANDLE_WIDTH = 6.0f;
    
    // ========== 关键帧常量 ==========
    
    /**
     * 关键帧半径（像素）
     * 
     * <p>关键帧点的显示半径。
     */
    public static final float KEYFRAME_RADIUS = 4.0f;
    
    /**
     * 关键帧命中检测半径（像素）
     * 
     * <p>关键帧的鼠标命中检测半径，略大于显示半径以便于选中。
     */
    public static final float KEYFRAME_HIT_RADIUS = 6.0f;

    /** Legacy light clip bright yellow (rgba 240,220,100) remapped at render time to avoid yellow selection highlight conflict. */
    static final int LEGACY_LIGHT_YELLOW_ABGR = TimelineColors.rgba(240, 220, 100, 255);

    /** Distinct sky-cyan color for ACTOR_ROUTE clips, echoing the ACTOR_ROUTE sub-row accent dot. */
    public static final int ACTOR_ROUTE_CLIP_COLOR_ABGR = TimelineColors.rgba(52, 158, 212, 255);

    /** Resolves effective clip render color without mutating persisted clip color fields. */
    public static int resolveClipColor(TimelineClip clip) {
        if (clip == null) return 0;
        int col = clip.getColor();
        if (clip instanceof com.director.lighting.LightTimelineClip && col == LEGACY_LIGHT_YELLOW_ABGR) {
            return com.director.timeline.model.TrackType.LIGHT.getClipColor();
        }
        if (clip instanceof EntityTimelineClip entityTimelineClip) {
            var entityClip = entityTimelineClip.getEntityClip();
            if (entityClip instanceof com.director.timeline.model.entity.ActorRouteClip) {
                return ACTOR_ROUTE_CLIP_COLOR_ABGR;
            }
            if (col == 0xFF66CCFF) {
                return com.director.timeline.model.entity.ActorTrack.DEFAULT_CLIP_COLOR_ABGR;
            }
        }
        return col;
    }

    private final TimelineModel model;
    private final TimelineRenderMath math;
    
    // ★ 性能优化：缓存鼠标位置，避免每关键帧调用 ImGui.getMousePosX/Y()
    private float cachedMouseX = -1f;
    private float cachedMouseY = -1f;
    
    // ⭐ 拖动状态查询器（用于实时显示拖动中的关键帧位置）
    private com.director.ui.timeline.render.TimelineRenderer.DragStateQuery dragStateQuery = null;

    public TimelineClipRenderer(TimelineModel model, TimelineRenderMath math) {
        this.model = model;
        this.math = math;
    }
    
    /**
     * 设置拖动状态查询器（用于实时显示拖动中的关键帧位置）
     * 
     * @param dragStateQuery 拖动状态查询器，可以为 null
     */
    public void setDragStateQuery(com.director.ui.timeline.render.TimelineRenderer.DragStateQuery dragStateQuery) {
        this.dragStateQuery = dragStateQuery;
    }
    
    /**
     * 更新鼠标位置缓存（应在 renderClip 前调用）
     */
    public void updateMousePosition() {
        cachedMouseX = imgui.ImGui.getMousePosX();
        cachedMouseY = imgui.ImGui.getMousePosY();
        // Logger 保留用于将来的调试和错误记录
        if (logger.isTraceEnabled()) {
            logger.trace("Mouse position updated: ({}, {})", cachedMouseX, cachedMouseY);
        }
    }

    /**
     * 渲染单个 Clip（v2.0：支持视觉类型分支）
     */
    public void renderClip(ImDrawList drawList, TimelineClip clip, TimelineTrack track, int trackIndex,
                           float contentX, float y, float trackH, float contentW) {
        // ★ 优化：添加 null 检查
        if (clip == null) {
            if (logger.isWarnEnabled()) {
                logger.warn("Attempted to render null clip, trackIndex={}", trackIndex);
            }
            return;
        }
        
        // ========== 视觉类型分支（v2.0 新增）==========
        TimelineClipVisualType visualType = TimelineClipVisualType.CURVE; // 默认
        if (clip instanceof EntityTimelineClip entityTimelineClip) {
            visualType = entityTimelineClip.getVisualType();
        }

        // 根据视觉类型分支绘制
        switch (visualType) {
            case BLOCK -> renderBlockClip(drawList, clip, track, trackIndex, contentX, y, trackH, contentW);
            case EVENT -> renderEventClip(drawList, clip, track, trackIndex, contentX, y, trackH, contentW);
            case CURVE -> renderCurveClip(drawList, clip, track, trackIndex, contentX, y, trackH, contentW);
        }
        renderActorBlendEnvelope(drawList,clip,track,contentX,y,trackH,contentW);
        if (clip instanceof com.director.core.voxel.VoxelClip voxel && voxel.effects().flow()!=null && !voxel.effects().flow().muted()) {
            float bottom=y+trackH-CLIP_VERT_PADDING-1;
            var keys=voxel.effects().flow().keys();
            for (int index=0;index<keys.size();index++) {
                var key=keys.get(index);
                float time=(float)(clip.getStartTime()+key.time());
                if (time>=clip.getEndTime()) break;
                float x=math.timeToX(time);
                if (x<contentX || x>contentX+contentW) continue;
                flowKeys.add(voxel,index,x,bottom);
                int color=key.rate()==0 ? TimelineColors.rgba(255,192,72,255)
                        : TimelineColors.rgba(78,235,239,255);
                if (track!=null && track.isLocked()) color=TimelineColors.grayscale(color);
                drawList.addRectFilled(Math.max(contentX,x-2),bottom-(key.restart()?7:4),
                        Math.min(contentX+contentW,x+2),bottom,color);
            }
        }
    }

    private void renderActorBlendEnvelope(ImDrawList draw,TimelineClip clip,TimelineTrack track,
                                         float contentX,float y,float trackH,float contentW) {
        var manual=ActorBlendEnvelope.settings(clip);
        var preset=ActorBlendEnvelope.presetSettings(clip);
        renderActorEnvelope(draw,clip,track,contentX,y,trackH,contentW,manual,false,0);
        renderActorEnvelope(draw,clip,track,contentX,y,trackH,contentW,preset,true,manual==null?0:5);
    }
    private void renderActorEnvelope(ImDrawList draw,TimelineClip clip,TimelineTrack track,
            float contentX,float y,float trackH,float contentW,
            com.director.actor.rig.skeleton.PoseBlendSettings settings,boolean preset,float offset) {
        if(settings==null) return;
        float start=math.timeToX(clip.getStartTime()),end=math.timeToX(clip.getEndTime());
        var points=ActorBlendEnvelope.points(settings,start,end,contentX,contentX+contentW,clip.getLength());
        if(points.size()<2 || trackH<18 || Math.min(end-1,contentX+contentW)<=Math.max(start+1,contentX)) return;
        float bottom=y+trackH-CLIP_VERT_PADDING-2-offset,top=bottom-3;
        boolean muted=track!=null && track.isMuted()
                || clip instanceof EntityTimelineClip wrapper && wrapper.getEntityClip().isMuted();
        int color=muted || track!=null && track.isLocked()?TimelineColors.rgba(180,180,180,220):(preset?TimelineColors.rgba(255,190,80,255):TimelineColors.rgba(90,235,235,255));
        draw.pushClipRect(Math.max(start+1,contentX),top,Math.min(end-1,contentX+contentW),bottom+1,true);
        try {
            draw.addRectFilled(points.getFirst().x(),top,points.getLast().x(),bottom+1,TimelineColors.rgba(0,0,0,150));
            for(var point:points) if(point.transition())
                draw.addLine(point.x(),top,point.x(),bottom,TimelineColors.rgba(255,255,255,140),1);
            for(int i=1;i<points.size();i++) {
                var a=points.get(i-1);var b=points.get(i);
                draw.addLine(a.x(),bottom-3*a.weight(),b.x(),bottom-3*b.weight(),color,1);
            }
        } finally { draw.popClipRect(); }
        if(cachedMouseX>=Math.max(start,contentX) && cachedMouseX<=Math.min(end,contentX+contentW)
                && cachedMouseY>=top && cachedMouseY<=bottom+1 && ImGui.isWindowHovered()) {
            ImGui.beginTooltip();
            ImGui.text(preset?"预设层配置权重（橙色曲线）":"手工骨骼动作配置权重（青色曲线）");
            ImGui.text(String.format(java.util.Locale.ROOT,"设置 %.0f%% · 淡入 %.3fs · 淡出 %.3fs",settings.weight()*100,settings.fadeIn(),settings.fadeOut()));
            float local=math.xToTime(cachedMouseX)-clip.getStartTime();
            ImGui.text(String.format(java.util.Locale.ROOT,"此处配置权重：%.1f%%",100*ActorBlendEnvelope.configuredWeight(settings,local,clip.getLength())));
            if(muted) ImGui.text("片段或轨道已静音，不参与播放。");
            ImGui.text(preset?"只读配置曲线；在“演员动作预设”中调整，实际影响取决于通道和上层手工关键帧。":"曲线为只读提示；在片段属性的“骨骼动作混合”中调整。");
            ImGui.endTooltip();
        }
    }

    /**
     * 渲染曲线类型 Clip（TransformClip 等）
     * <p>显示关键帧和插值曲线
     */
    private void renderCurveClip(ImDrawList drawList, TimelineClip clip, TimelineTrack track, int trackIndex,
                                  float contentX, float y, float trackH, float contentW) {
        float x1 = math.timeToX(clip.getStartTime());
        float x2 = math.timeToX(clip.getEndTime());
        float maxX = contentX + contentW;

        if (x2 < contentX || x1 > maxX) return;
        
        float clampedX1 = Math.max(contentX, x1);
        float clampedX2 = Math.min(maxX, x2);

        // ★ 轨道锁定功能：如果轨道锁定，将片段颜色变灰；并统一映射旧版黄色灯光片段与演员路径片段色
        int col = resolveClipColor(clip);
        boolean isTrackLocked = track != null && track.isLocked();
        if (isTrackLocked) {
            col = TimelineColors.grayscale(col);
        }

        // ✅ 扁平化样式：与摄像机路径片段保持一致，无渐变效果
        float clipTop = y + CLIP_VERT_PADDING + 1.0f;
        float clipBottom = y + trackH - CLIP_VERT_PADDING - 1.0f;
        
        // 检查是否被选中（用于边框颜色）
        boolean isSelected = clip == model.getSelectedClip() || model.isSelected(clip);
        int borderColor = isSelected 
            ? TimelineColors.COLOR_KEYFRAME_SELECTED 
            : TimelineColors.rgba(0, 0, 0, 200);
        
        // 绘制片段块（扁平化风格，无圆角，无渐变）
        drawList.addRectFilled(
            clampedX1, clipTop, 
            clampedX2, clipBottom,
            col, 0.0f, 0  // 无圆角
        );
        
        // 边框（选中时高亮，扁平化）
        float borderWidth = isSelected ? 2.0f : 1.0f;
        drawList.addRect(
            clampedX1, clipTop,
            clampedX2, clipBottom,
            borderColor, 0.0f, 0, borderWidth  // 无圆角
        );

        if (clip instanceof com.director.core.voxel.VoxelClip voxel
                && voxel.effects().flow()!=null && !voxel.effects().flow().muted()
                && com.director.core.voxel.VoxelFlow.available(voxel.graphic())) {
            FlowRateChart.draw(drawList,voxel.effects().flow(),(double)clip.getEndTime()-clip.getStartTime(),
                    x1,x2,Math.max(clipTop+2,clipBottom-9),clipBottom-2,
                    clampedX1+borderWidth,clampedX2-borderWidth,isTrackLocked,false);
        }

        // ✅ 文字渲染：默认白色，选中时黑色，垂直居中对齐
        float textWidth = ImGui.calcTextSize(clip.getLabel()).x;
        float clipWidth = clampedX2 - clampedX1;
        if (clipWidth > textWidth + 12.0f) { // 只有足够宽时才显示文本
            float textX = clampedX1 + Math.max(CLIP_TEXT_OFFSET_X, (clipWidth - textWidth) * 0.5f);
            if (textX + textWidth <= maxX && textX >= contentX) {
                // 文本颜色：默认白色，选中时黑色（与摄像机路径片段一致）
                int textColor = isSelected 
                    ? TimelineColors.COLOR_TEXT_DARK 
                    : TimelineColors.COLOR_TEXT_LIGHT;
                
                // 精确垂直居中对齐
                float textH = ImGui.calcTextSize(clip.getLabel()).y;
                float textY = clipTop + Math.max(0f, (clipBottom - clipTop - textH) * 0.5f)
                        - (ActorBlendEnvelope.settings(clip) != null ? 1.0f : 0f);
                
                drawList.addText(textX, textY, textColor, clip.getLabel());
            }
        }

        // ✅ 移除调整手柄：调整功能通过边缘检测实现（8像素范围），不需要视觉手柄
        // 扁平化设计下，这些手柄显得多余且不美观

        // ========= 关键帧渲染（曲线类型显示关键帧）=========
        float centerY = y + trackH / 2.0f;
        
        float[] visibleTimeRange = math.getVisibleTimeRange();
        float visibleStart = visibleTimeRange[0];
        float visibleEnd = visibleTimeRange[1];
        
        List<com.director.timeline.model.clip.ClipKeyframe> clipKeyframes = clip instanceof com.director.timeline.model.entity.EntityTimelineClip ? java.util.List.of() : clip.getClipKeyframes();
        if (clipKeyframes != null && !clipKeyframes.isEmpty()) {
            for (com.director.timeline.model.clip.ClipKeyframe keyframe : clipKeyframes) {
                if (keyframe == null) {
                    continue;
                }

                float keyTime = keyframe.getTime();
                if (dragStateQuery != null) {
                    float draggedTime = dragStateQuery.getDraggedClipKeyframeTime(clip, keyTime);
                    if (draggedTime >= 0) {
                        keyTime = draggedTime;
                    }
                }

                if (keyTime < visibleStart || keyTime > visibleEnd) {
                    continue;
                }

                float kx = math.timeToX(keyTime);
                if (kx < contentX || kx > contentX + contentW) continue;
                float kxAligned = (float) Math.floor(kx) + 0.5f;

                boolean hovering = isMouseHoveringCircle(kxAligned, centerY);
                boolean selectedKey = model.isSelected(keyframe);
                boolean trackLocked = track != null && track.isLocked();
                int kfCol = selectedKey ? TimelineColors.COLOR_KEYFRAME_SELECTED
                        : hovering ? TimelineColors.COLOR_KEYFRAME_HOVER
                        : TimelineColors.COLOR_KEYFRAME;
                if (trackLocked) {
                    kfCol = TimelineColors.grayscale(kfCol);
                }

                // ✅ 同上：用矩形绘制竖线，保证与关键帧图形严格同心
                float lineTop = y + 4;
                float lineBottom = y + trackH - 4;
                drawList.addRectFilled(kxAligned - 1.5f, lineTop, kxAligned + 1.5f, lineBottom, TimelineColors.rgba(0, 0, 0, 80));
                drawList.addRectFilled(kxAligned - 0.5f, lineTop, kxAligned + 0.5f, lineBottom, kfCol);
                float size = selectedKey ? KEYFRAME_RADIUS * 1.25f
                        : hovering ? KEYFRAME_RADIUS * 1.12f
                        : KEYFRAME_RADIUS;
                if (selectedKey) {
                    // 选中外圈（带深色衬边，确保在浅黄/亮色灯光片段上同样清晰可见）
                    int ringCol = trackLocked ? TimelineColors.grayscale(TimelineColors.COLOR_KEYFRAME_SELECTED_RING)
                            : TimelineColors.COLOR_KEYFRAME_SELECTED_RING;
                    drawList.addCircle(kxAligned, centerY, size + 3.0f, TimelineColors.rgba(0, 0, 0, 180), 0, 3.2f);
                    drawList.addCircle(kxAligned, centerY, size + 3.0f, ringCol, 0, 1.8f);
                }
                drawClipKeyframeShape(drawList, kxAligned, centerY, size, kfCol, keyframe.getInterpolation(), selectedKey);
            }
        }
    }

    /**
     * 统一片段内关键帧形状（与摄像机关键帧视觉语言对齐）：
     * LINEAR=菱形 ◆、SMOOTH=圆形 ●、STEP=方形 ■；选中态使用深底空心高亮轮廓 + 外圈。
     */
    private static void drawClipKeyframeShape(
            ImDrawList drawList, float x, float y, float size, int color,
            TimelineInterpolation interpolation, boolean selected) {
        int outline = TimelineColors.rgba(0, 0, 0, 200);
        int selectedCore = TimelineColors.rgba(20, 20, 24, 210);
        TimelineInterpolation mode = interpolation != null ? interpolation : TimelineInterpolation.LINEAR;
        switch (mode) {
            case SMOOTH -> {
                if (selected) {
                    drawList.addCircleFilled(x, y, size + 1.0f, outline);
                    drawList.addCircleFilled(x, y, Math.max(1.0f, size - 1.5f), selectedCore);
                    drawList.addCircle(x, y, size, color, 0, 2.0f);
                } else {
                    drawList.addCircleFilled(x, y, size + 1.0f, outline);
                    drawList.addCircleFilled(x, y, size, color);
                }
            }
            case STEP -> {
                float half = size * 0.85f;
                if (selected) {
                    drawList.addRectFilled(x - half - 1.0f, y - half - 1.0f, x + half + 1.0f, y + half + 1.0f, outline);
                    drawList.addRectFilled(x - half + 1.0f, y - half + 1.0f, x + half - 1.0f, y + half - 1.0f, selectedCore);
                    drawList.addRect(x - half, y - half, x + half, y + half, color, 0.0f, 0, 2.0f);
                } else {
                    drawList.addRectFilled(x - half - 1.0f, y - half - 1.0f, x + half + 1.0f, y + half + 1.0f, outline);
                    drawList.addRectFilled(x - half, y - half, x + half, y + half, color);
                }
            }
            case LINEAR -> {
                float rOut = size + 1.2f;
                drawList.addTriangleFilled(x, y - rOut, x + rOut, y, x, y + rOut, outline);
                drawList.addTriangleFilled(x, y - rOut, x - rOut, y, x, y + rOut, outline);
                if (selected) {
                    float rIn = Math.max(1.0f, size - 1.4f);
                    drawList.addTriangleFilled(x, y - rIn, x + rIn, y, x, y + rIn, selectedCore);
                    drawList.addTriangleFilled(x, y - rIn, x - rIn, y, x, y + rIn, selectedCore);
                    drawList.addLine(x, y - size, x + size, y, color, 2.0f);
                    drawList.addLine(x + size, y, x, y + size, color, 2.0f);
                    drawList.addLine(x, y + size, x - size, y, color, 2.0f);
                    drawList.addLine(x - size, y, x, y - size, color, 2.0f);
                } else {
                    drawList.addTriangleFilled(x, y - size, x + size, y, x, y + size, color);
                    drawList.addTriangleFilled(x, y - size, x - size, y, x, y + size, color);
                }
            }
        }
    }

    /**
     * 渲染区块类型 Clip（ActorActionClip 等）
     * <p>实心区块，不显示关键帧，使用 ActionType 颜色
     */
    private void renderBlockClip(ImDrawList drawList, TimelineClip clip, TimelineTrack track, int trackIndex,
                                 float contentX, float y, float trackH, float contentW) {
        float x1 = math.timeToX(clip.getStartTime());
        float x2 = math.timeToX(clip.getEndTime());
        float maxX = contentX + contentW;

        if (x2 < contentX || x1 > maxX) return;
        
        float clampedX1 = Math.max(contentX, x1);
        float clampedX2 = Math.min(maxX, x2);

        // 获取 ActionType 颜色（如果是 ActorActionClip），否则走统一颜色解析
        int col = resolveClipColor(clip);
        String actionLabel = clip.getLabel();
        
        if (clip instanceof EntityTimelineClip entityTimelineClip) {
            var entityClip = entityTimelineClip.getEntityClip();
            if (entityClip instanceof ActorActionClip actionClip) {
                ActorActionType actionType = actionClip.getActionType();
                col = ActionTypeColors.getColorForActionType(actionType);
                actionLabel = actionType.name(); // 使用 ActionType 名称作为标签
            }
        }

        boolean isTrackLocked = track != null && track.isLocked();
        if (isTrackLocked) {
            col = TimelineColors.grayscale(col);
        }

        // ✅ 扁平化样式：与摄像机路径片段保持一致，无渐变效果
        float clipTop = y + CLIP_VERT_PADDING + 1.0f;
        float clipBottom = y + trackH - CLIP_VERT_PADDING - 1.0f;
        
        // 检查是否被选中（用于边框颜色）
        boolean isSelected = clip == model.getSelectedClip() || model.isSelected(clip);
        int borderColor = isSelected 
            ? TimelineColors.COLOR_KEYFRAME_SELECTED 
            : TimelineColors.rgba(0, 0, 0, 200);
        
        // 绘制片段块（扁平化风格，无圆角，无渐变）
        drawList.addRectFilled(
            clampedX1, clipTop, 
            clampedX2, clipBottom,
            col, 0.0f, 0  // 无圆角
        );
        
        // 边框（选中时高亮，扁平化）
        float borderWidth = isSelected ? 2.0f : 1.0f;
        drawList.addRect(
            clampedX1, clipTop,
            clampedX2, clipBottom,
            borderColor, 0.0f, 0, borderWidth  // 无圆角
        );

        // ✅ 文字渲染：默认白色，选中时黑色，垂直居中对齐
        float textWidth = ImGui.calcTextSize(actionLabel).x;
        float clipWidth = clampedX2 - clampedX1;
        if (clipWidth > textWidth + 12.0f) { // 只有足够宽时才显示文本
            float textX = clampedX1 + (clipWidth - textWidth) * 0.5f;
            if (textX + textWidth <= maxX && textX >= contentX) {
                // 文本颜色：默认白色，选中时黑色（与摄像机路径片段一致）
                int textColor = isSelected 
                    ? TimelineColors.COLOR_TEXT_DARK 
                    : TimelineColors.COLOR_TEXT_LIGHT;
                
                // 精确垂直居中对齐
                float textH = ImGui.calcTextSize(actionLabel).y;
                float textY = clipTop + Math.max(0f, (clipBottom - clipTop - textH) * 0.5f)
                        - (ActorBlendEnvelope.settings(clip) != null ? 1.0f : 0f);
                
                drawList.addText(textX, textY, textColor, actionLabel);
            }
        }

        // Block Clip 不显示调整手柄（状态区间，通常不需要频繁调整）
        // 如果需要，可以保留，但建议禁用

        // ⚠️ Block Clip 不显示关键帧（这是底线）
        // 不渲染任何关键帧点或线条
    }

    /**
     * 渲染事件类型 Clip（ActionEvent / AnimationEvent 等）
     * <p>点 / 标记形态
     */
    private void renderEventClip(ImDrawList drawList, TimelineClip clip, TimelineTrack track, int trackIndex,
                                 float contentX, float y, float trackH, float contentW) {
        float x1 = math.timeToX(clip.getStartTime());
        // 事件在开始时间位置
        float maxX = contentX + contentW;

        if (x1 < contentX || x1 > maxX) return;

        int col = clip.getColor();
        boolean isTrackLocked = track != null && track.isLocked();
        if (isTrackLocked) {
            col = TimelineColors.grayscale(col);
        }

        float centerY = y + trackH / 2.0f;
        float eventRadius = 4.0f; // 事件点半径

        // 绘制事件点（菱形 ◆）
        // 使用两个三角形绘制菱形
        drawList.addTriangleFilled(
                x1, centerY - eventRadius,
            x1 + eventRadius, centerY,
                x1, centerY + eventRadius,
            col
        );
        drawList.addTriangleFilled(
                x1, centerY - eventRadius,
            x1 - eventRadius, centerY,
                x1, centerY + eventRadius,
            col
        );

        // 边框
        drawList.addLine(x1, centerY - eventRadius, x1 + eventRadius, centerY, TimelineColors.rgba(0, 0, 0, 200), 1.0f);
        drawList.addLine(x1 + eventRadius, centerY, x1, centerY + eventRadius, TimelineColors.rgba(0, 0, 0, 200), 1.0f);
        drawList.addLine(x1, centerY + eventRadius, x1 - eventRadius, centerY, TimelineColors.rgba(0, 0, 0, 200), 1.0f);
        drawList.addLine(x1 - eventRadius, centerY, x1, centerY - eventRadius, TimelineColors.rgba(0, 0, 0, 200), 1.0f);

        // 选中时显示外圈
        if ((clip == model.getSelectedClip() || model.isSelected(clip)) && !isTrackLocked) {
            drawList.addCircle(x1, centerY, eventRadius + 2.0f, TimelineColors.COLOR_SELECTED_BORDER, 0, 2.0f);
        }

        // 事件不显示调整手柄和关键帧
    }

    /**
     * 检查鼠标是否悬停在圆形区域内（用于关键帧 hover 检测）
     * 
     * <p>★ 性能优化：使用缓存的鼠标位置，避免每关键帧调用 ImGui.getMousePosX/Y()
     * 
     * @param cx 圆心 X
     * @param cy 圆心 Y
     * @return 是否悬停
     */
    private boolean isMouseHoveringCircle(float cx, float cy) {
        // 使用缓存的鼠标位置（在 renderClip 前通过 updateMousePosition 更新）
        if (cachedMouseX < 0 || cachedMouseY < 0) {
            // 如果缓存未初始化，回退到直接获取（向后兼容）
            cachedMouseX = ImGui.getMousePosX();
            cachedMouseY = ImGui.getMousePosY();
        }
        float dx = cachedMouseX - cx;
        float dy = cachedMouseY - cy;
        return dx * dx + dy * dy <= KEYFRAME_HIT_RADIUS * KEYFRAME_HIT_RADIUS;
    }

    /**
     * 获取调整手柄宽度
     * 
     * @return 手柄宽度（像素）
     */
    public static float getResizeHandleWidth() {
        return RESIZE_HANDLE_WIDTH;
    }
}

