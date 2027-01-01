package com.director.ui.timeline.menu;

import com.director.client.camera.PlayerCameraRecorder;
import com.director.core.voxel.VoxelClip;
import com.director.core.voxel.VoxelGeometry;
import com.director.core.voxel.VoxelAsset;
import com.director.core.DirectorServices;
import com.director.i18n.DirectorI18n;
import com.director.i18n.DirectorLang;
import com.director.i18n.TrackI18n;
import com.director.ui.panels.TimelinePanel;
import com.director.ui.timeline.commands.AddEntityClipCommand;
import com.director.ui.timeline.commands.AddAutomationKeyframeCommand;
import com.director.ui.timeline.commands.BindClipToContainerCommand;
import com.director.ui.timeline.commands.DeleteClipCommand;
import com.director.ui.timeline.commands.DeleteTrackCommand;
import com.director.ui.timeline.commands.DuplicateClipCommand;
import com.director.ui.timeline.commands.MoveTrackCommand;
import com.director.ui.timeline.commands.SetClipLengthCommand;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import com.director.ui.timeline.commands.ToggleTrackLockCommand;
// ⚠️ 独奏和静音选项已删除，导入已注释
// import com.director.ui.timeline.commands.ToggleTrackMuteCommand;
// import com.director.ui.timeline.commands.ToggleTrackSoloCommand;
import com.director.ui.timeline.dialog.TrackRenameDialog;
import com.director.ui.timeline.interaction.TimelineHitResult;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineInterpolation;
import com.director.timeline.model.TimelineMarker;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.audio.AudioEvent;
import com.director.timeline.model.camera.path.CranePathClip;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.model.camera.path.DollyPathClip;
import com.director.timeline.model.camera.path.OrbitPathClip;
import com.director.actor.ActorCapabilities;
import com.director.actor.ActorRegistryManager;
import com.director.actor.action.ActorActionType;
import com.director.i18n.ActorPropertyAdapterI18n;
import com.director.timeline.model.entity.EntityActionClip;
import com.director.timeline.model.entity.ActorRelationClip;
import com.director.timeline.model.entity.EntityAnimationClip;
import com.director.timeline.model.entity.EntityClip;
import com.director.timeline.model.entity.EntityDespawnClip;
import com.director.ui.actor.track.ActorTrackClipAuthoringService;
import com.director.ui.actor.track.ActorTrackClipKind;
import com.director.ui.timeline.interaction.ActionBrushState;
import com.director.timeline.model.entity.EntitySpawnClip;
import com.director.timeline.model.weather.WeatherKeyframe;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Timeline 右键菜单工厂。
 */
public class TimelineContextMenuFactory {

    private static final Logger LOGGER = LoggerFactory.getLogger(TimelineContextMenuFactory.class);

    private final TimelineCommandHistory commandHistory;
    private final TimelineModel model;
    private final TimelinePanel panel;  // 可选引用，用于调用面板方法

    private TimelineContextMenuFactory(
            TimelineCommandHistory commandHistory,
            TimelineModel model,
            TimelinePanel panel) {
        this.commandHistory = Objects.requireNonNull(commandHistory, "commandHistory");
        this.model = Objects.requireNonNull(model, "model");
        this.panel = panel;
    }

    public static TimelineContextMenuFactory forPanel(
            TimelinePanel panel,
            TimelineModel model,
            TimelineCommandHistory commandHistory) {
        return new TimelineContextMenuFactory(commandHistory, model, panel);
    }

    private static String tr(String key) {
        return DirectorI18n.translate(key);
    }

    private static String tr(String key, Object... args) {
        return DirectorI18n.translate(key, args);
    }

    private static String checkedLabel(boolean selected, String key) {
        return (selected ? "✓ " : "") + tr(key);
    }

    /**
     * 根据命中结果构建上下文菜单。
     */
    public TimelineContextMenu buildContextMenu(TimelineHitResult hit) {
        if (hit == null) {
            LOGGER.warn("[Timeline] buildContextMenu: hit 为空");
            return null;
        }

        return switch (hit.type()) {
            case TRACK_HEADER -> createTrackHeaderMenu(hit.track(), hit.trackIndex());
            case CLIP -> createClipMenu(hit.clip(), hit.track() != null ? hit.track() : model.findTrackForClip(hit.clip()));
            // ⭐⭐ 修复 B、D：优先处理 KEYFRAME，使用 ClipKeyframe 对象
            case KEYFRAME -> {
                com.director.timeline.model.clip.ClipKeyframe clipKeyframe = hit.clipKeyframe();
                if (clipKeyframe != null) {
                    yield createClipKeyframeMenu(clipKeyframe, hit.clip(), hit.track());
                }
                // 回退：如果没有 ClipKeyframe 对象，尝试通过时间查找
                TimelineClip clip = hit.clip();
                TimelineTrack track = hit.track() != null ? hit.track() : model.findTrackForClip(clip);
                if (clip != null) {
                    final float EPS = 0.001f;
                    com.director.timeline.model.clip.ClipKeyframe kf = clip.findKeyframeAt(hit.time(), EPS);
                    if (kf != null) {
                        yield createClipKeyframeMenu(kf, clip, track);
                    }
                    // 如果仍然找不到，返回错误菜单
                    yield TimelineContextMenuBuilder
                            .forKeyframe(commandHistory)
                            .disabledItem(tr(DirectorLang.Timeline.ContextMenu.KEYFRAME_AT_NOT_FOUND, hit.time()))
                            .build();
                }
                yield TimelineContextMenuBuilder
                        .forKeyframe(commandHistory)
                        .disabledItem(tr(DirectorLang.Timeline.ContextMenu.NO_KEYFRAME))
                        .build();
            }
            case AUTOMATION_KEYFRAME -> createAutomationKeyframeMenu(hit.automationKeyframe(), hit.track());
            case PATH_CLIP -> createPathClipMenu(hit.pathClipHit()); // ⭐ Path Clip 菜单
            case EMPTY -> createEmptyAreaMenu(hit.track(), hit.time());
            default -> null;
        };
    }

    // =========================================================
    // Clip 菜单
    // =========================================================
    public TimelineContextMenu createClipMenu(TimelineClip clip, TimelineTrack track) {
        if (clip == null || track == null) {
            return TimelineContextMenuBuilder
                    .forClip(commandHistory)
                    .disabledItem(tr(DirectorLang.Timeline.ContextMenu.NO_CLIP))
                    .build();
        }

        String clipName = clip.getLabel();
        UUID containerId = clip.getBoundContainerId();
        DeleteClipCommand deleteCmd = new DeleteClipCommand(model, clip, track.getClips());

        TimelineContextMenuBuilder builder = TimelineContextMenuBuilder
                .forClip(commandHistory)
                .disabledItem(tr(DirectorLang.Timeline.ContextMenu.CLIP_LABEL, clipName))
                .disabledItem(tr(DirectorLang.Timeline.ContextMenu.TIME_RANGE, clip.getStartTime(), clip.getEndTime()))
                .separator();

        // Phase UX.1: 统一的世界对象快速定位入口（容器、演员、体素、灯光）
        if (com.director.client.focus.WorldFocusTargetResolver.supportsClip(clip, track)) {
            var focusService = com.director.client.focus.WorldFocusService.getInstance();
            boolean focusEnabled = focusService.canShowEnabledInMenu(model, clip, track);
            builder.item(tr("gui.director.timeline.context.focus_in_world"),
                    () -> focusService.focusClip(model, clip, track),
                    null,
                    focusEnabled)
                   .separator();
        }

        boolean trackLocked = track.isLocked();
        if(clip instanceof com.director.lighting.LightTimelineClip lightClip) {
            builder.command(tr(DirectorLang.Timeline.ContextMenu.DUPLICATE_CLIP),new DuplicateClipCommand(model,track,clip),null, !trackLocked)
                .item(tr(DirectorLang.Timeline.ContextMenu.DELETE_CLIP), () -> deleteClipAndClearSelection(deleteCmd, clip), "Del", !trackLocked);
            appendSplit(builder, clip);
            builder.item(com.director.ui.panels.LightsPanel.tr("add_key"),() -> {
                float time=model.getCurrentTime();var base=model.getPointLight(lightClip.lightId());
                if(track.isLocked() || base==null || time<clip.getStartTime() || time>clip.getEndTime()) return;
                com.director.ui.lighting.PointLightParameterEditing.finish();
                var key=clip.findKeyframeAt(time,1e-4f);
                if(key==null) {
                    key=new com.director.lighting.LightKeyframe(time,lightClip.sample(base,time));
                    commandHistory.executeCommand(new com.director.ui.timeline.commands.AddClipKeyframeCommand(model,track,clip,key));
                }
                model.setPlaying(false);model.selectItem(key,false);
                com.director.core.DirectorServices.get().uiSelection().setSelection(com.director.ui.selection.SelectionType.KEYFRAME,key);
            }, null, !trackLocked);
            if(panel!=null) builder.item(tr(DirectorLang.Timeline.ContextMenu.RENAME_CLIP),() -> panel.requestClipRename(clip), null, !trackLocked);
            return builder.build();
        }

        // 体素片段可直接进入管理面板或保存素材。
        if (track.getType() == TrackType.AUDIO || clip instanceof VoxelClip) {
            if (clip instanceof VoxelClip voxel) {
                builder.item(tr("gui.director.panel.voxelGraphics"),
                        () -> com.director.ui.panels.VoxelGraphicsPanel.open(model,voxel,null));
                var save=builder.submenu(tr("gui.director.graphics.assets"));
                for (var kind:VoxelAsset.Kind.values()) {
                    if (kind==VoxelAsset.Kind.STYLE && (voxel.graphic().structure()!=null || voxel.graphic().image()!=null)) continue;
                    save.item(tr("gui.director.graphics.save"+kind),
                            () -> com.director.ui.panels.VoxelGraphicsPanel.open(model,voxel,kind));
                }
                save.end();
                builder.separator();
            }
            builder.command(tr(DirectorLang.Timeline.ContextMenu.DUPLICATE_CLIP), new DuplicateClipCommand(model, track, clip), null, !trackLocked)
                   .item(tr(DirectorLang.Timeline.ContextMenu.DELETE_CLIP), () -> deleteClipAndClearSelection(deleteCmd, clip), "Del", !trackLocked);
            appendSplit(builder, clip);
            builder.separator();

            if (panel != null) {
                builder.item(tr(DirectorLang.Timeline.ContextMenu.RENAME_CLIP), () -> panel.requestClipRename(clip), null, !trackLocked);
            }

            return builder.build();
        }

        // ⭐ 容器片段（DIR-053-02）：移除无效的"复制片段"，改为"复制片段属性 / 粘贴片段属性"
        boolean isContainerTrack = track.getType() == TrackType.CONTAINER || containerId != null;
        boolean locked = track.isLocked();
        if (isContainerTrack) {
            var clipboard = com.director.ui.timeline.state.ClipboardManager.getInstance();
            builder.item(tr("gui.director.timeline.context.copy_clip_properties"),
                    () -> clipboard.copyContainerClipProperties(clip),
                    "Ctrl+C")
                   .command(tr("gui.director.timeline.context.paste_clip_properties"),
                    new com.director.ui.timeline.commands.PasteClipPropertiesCommand(
                            model, track, clip, clipboard.getContainerClipProperties()),
                    "Ctrl+V",
                    !locked && clipboard.hasContainerClipProperties())
                   .separator()
                   .item(tr(DirectorLang.Timeline.ContextMenu.DELETE_CLIP),
                    () -> deleteClipAndClearSelection(deleteCmd, clip),
                    "Del",
                    !locked);
        } else {
            builder.command(tr(DirectorLang.Timeline.ContextMenu.DUPLICATE_CLIP), new DuplicateClipCommand(model, track, clip), null, !locked)
                   .item(tr(DirectorLang.Timeline.ContextMenu.DELETE_CLIP), () -> deleteClipAndClearSelection(deleteCmd, clip), "Del", !locked);
            appendSplit(builder, clip);
        }
        builder.separator()
               .command(tr(DirectorLang.Timeline.ContextMenu.SET_DURATION_1S), new SetClipLengthCommand(model, clip, 1.0f), null, !locked)
               .command(tr(DirectorLang.Timeline.ContextMenu.SET_DURATION_2S), new SetClipLengthCommand(model, clip, 2.0f), null, !locked)
               .command(tr(DirectorLang.Timeline.ContextMenu.SET_DURATION_5S), new SetClipLengthCommand(model, clip, 5.0f), null, !locked)
               .separator();

        // ⭐ 新增：容器片段的"生成音频"菜单项
        if (track.getType() == TrackType.CONTAINER) {
            builder.item("生成音频", () -> {
                com.director.ui.timeline.audio.TimelineAudioService audioService =
                    com.director.ui.timeline.audio.TimelineAudioService.getInstance();
                boolean success = audioService.generateAudioForClip(clip);
                if (success && panel != null) {
                    // 刷新面板显示
                    panel.onDataChanged();
                }
            }, null, !locked);
            builder.separator();
        }

        if (panel != null) {
            builder.item(tr(DirectorLang.Timeline.ContextMenu.RENAME_CLIP), () -> panel.requestClipRename(clip), null, !locked);
            builder.item(tr(DirectorLang.Timeline.ContextMenu.BIND_CONTAINER), () -> panel.requestClipContainerBinding(clip), null, !locked);
        }

        builder.command(tr(DirectorLang.Timeline.ContextMenu.UNBIND_CONTAINER),
                new BindClipToContainerCommand(model, clip, null, null),
                null,
                !locked && containerId != null);

        return builder.build();  // ⭐⭐ 修复：使用 build() 而不是 open()，由 openContextMenuForHit 统一打开
    }

    private void deleteClipAndClearSelection(DeleteClipCommand command, TimelineClip clip) {
        if (commandHistory == null
                || commandHistory.executeCommand(command) != com.director.ui.timeline.commands.TimelineCommand.Result.APPLIED) {
            return;
        }
        if (model.getSelectedItems().contains(clip)) {
            model.pruneDetachedSelection();
        }
        if (panel != null) {
            panel.onDataChanged();
        }
    }

    // =========================================================
    // Keyframe 菜单
    // =========================================================
    
    /**
     * ⭐⭐ 修复 D：创建 ClipKeyframe 菜单（使用对象而不是时间）
     * 
     * @param clipKeyframe ClipKeyframe 对象（不能为 null）
     * @param clip 片段
     * @param track 轨道
     * @return 上下文菜单
     */
    public TimelineContextMenu createClipKeyframeMenu(
            com.director.timeline.model.clip.ClipKeyframe clipKeyframe,
            TimelineClip clip,
            TimelineTrack track) {
        if (clipKeyframe == null || clip == null) {
            LOGGER.warn("[Timeline] 创建 ClipKeyframe 菜单失败：clipKeyframe 或 clip 为 null");
            return TimelineContextMenuBuilder
                    .forKeyframe(commandHistory)
                    .disabledItem(tr(DirectorLang.Timeline.ContextMenu.NO_KEYFRAME))
                    .build();
        }
        
        if (track == null) {
            track = model.findTrackForClip(clip);
        }
        
        if (track == null) {
            LOGGER.warn("[Timeline] 创建 ClipKeyframe 菜单失败：track 为 null");
            return TimelineContextMenuBuilder
                    .forKeyframe(commandHistory)
                    .disabledItem(tr(DirectorLang.Timeline.ContextMenu.NO_TRACK))
                    .build();
        }

        TimelineInterpolation interp = clipKeyframe.getInterpolation();

        // 多选：收集当前选中的 ClipKeyframe（用于批量操作）
        java.util.List<com.director.timeline.model.clip.ClipKeyframe> selectedClipKeyframes =
                model.getSelectedItems().stream()
                        .filter(com.director.timeline.model.clip.ClipKeyframe.class::isInstance)
                        .map(com.director.timeline.model.clip.ClipKeyframe.class::cast)
                        .toList();

        boolean hasMultiClipKeyframes = selectedClipKeyframes.size() > 1;

        TimelineContextMenuBuilder builder = TimelineContextMenuBuilder
                .forKeyframe(commandHistory)
                .disabledItem(tr(DirectorLang.Timeline.ContextMenu.KEYFRAME_AT, clipKeyframe.getTime()))
                .separator()
                .item(tr(DirectorLang.Timeline.ContextMenu.DELETE_SELECTED),
                        () -> {
                            if (panel != null) {
                                panel.onDeleteSelectedClicked();
                            }
                        },
                        "Del",
                        panel != null && model.getSelectedCount() > 1)
                .command(tr(DirectorLang.Timeline.ContextMenu.DELETE_KEYFRAME),
                        new com.director.ui.timeline.commands.RemoveClipKeyframeCommand(model, track, clip, clipKeyframe),
                        "Del")
                .separator()
                .item(tr(DirectorLang.Timeline.ContextMenu.JUMP_TO_TIME), () -> {
                    model.setCurrentTime(clipKeyframe.getTime());
                    com.director.timeline.playback.block.TimelineClipBlockController
                            .getInstance()
                            .update();
                })
                .separator()
                .submenu(tr(DirectorLang.Timeline.ContextMenu.INTERPOLATION_SUBMENU))
                    .command(
                        checkedLabel(interp == TimelineInterpolation.LINEAR, DirectorLang.Timeline.ContextMenu.INTERP_LINEAR),
                        new com.director.ui.timeline.commands.ChangeClipKeyframeInterpolationCommand(
                            model, track, clip, clipKeyframe, TimelineInterpolation.LINEAR
                        ))
                    .command(
                        checkedLabel(interp == TimelineInterpolation.SMOOTH, DirectorLang.Timeline.ContextMenu.INTERP_SMOOTH),
                        new com.director.ui.timeline.commands.ChangeClipKeyframeInterpolationCommand(
                            model, track, clip, clipKeyframe, TimelineInterpolation.SMOOTH
                        ))
                    .command(
                        checkedLabel(interp == TimelineInterpolation.STEP, DirectorLang.Timeline.ContextMenu.INTERP_STEP),
                        new com.director.ui.timeline.commands.ChangeClipKeyframeInterpolationCommand(
                            model, track, clip, clipKeyframe, TimelineInterpolation.STEP
                        ))
                .end()
                .separator()
                .command(tr(DirectorLang.Timeline.ContextMenu.RESET_INTERP_LINEAR),
                        new com.director.ui.timeline.commands.ChangeClipKeyframeInterpolationCommand(
                            model, track, clip, clipKeyframe, TimelineInterpolation.LINEAR
                        ))
                ;

        TimelineContextMenuBuilder.SubMenuBuilder sub = builder.submenu(tr(DirectorLang.Timeline.ContextMenu.BATCH_INTERP_SUBMENU));
        if (hasMultiClipKeyframes) {
            sub.command(tr(DirectorLang.Timeline.ContextMenu.BATCH_INTERP_LINEAR),
                    new com.director.ui.timeline.commands.BatchChangeClipKeyframeInterpolationCommand(
                            model, selectedClipKeyframes, TimelineInterpolation.LINEAR));
            sub.command(tr(DirectorLang.Timeline.ContextMenu.BATCH_INTERP_SMOOTH),
                    new com.director.ui.timeline.commands.BatchChangeClipKeyframeInterpolationCommand(
                            model, selectedClipKeyframes, TimelineInterpolation.SMOOTH));
            sub.command(tr(DirectorLang.Timeline.ContextMenu.BATCH_INTERP_STEP),
                    new com.director.ui.timeline.commands.BatchChangeClipKeyframeInterpolationCommand(
                            model, selectedClipKeyframes, TimelineInterpolation.STEP));
        } else {
            sub.disabledItem(tr(DirectorLang.Timeline.ContextMenu.BATCH_INTERP_HINT));
        }
        sub.end();

        return builder.build();  // ⭐⭐ 修复：使用 build() 而不是 open()，由 openContextMenuForHit 统一打开
    }

    /**
     * 创建自动化关键帧的右键菜单（摄像机关键帧、天气关键帧等）
     */
    public TimelineContextMenu createAutomationKeyframeMenu(
            com.director.timeline.model.TimelineSelectable keyframe,
            com.director.timeline.model.TimelineTrack track) {
        if (keyframe == null || track == null) {
            LOGGER.warn("[Timeline] 创建自动化关键帧菜单失败：keyframe 或 track 为 null");
            return TimelineContextMenuBuilder
                    .custom(commandHistory, "AutomationKeyframeMenu")
                    .disabledItem(tr(DirectorLang.Timeline.ContextMenu.NO_KEYFRAME))
                    .build();
        }

        if (keyframe instanceof AudioEvent audioEvent) {
            var audioService = com.director.ui.timeline.audio.TimelineAudioService.getInstance();
            boolean linked = audioService.isEventLinked(audioEvent);
            String linkedInfo = linked
                    ? audioService.getLinkedClip(audioEvent)
                        .map(c -> tr(DirectorLang.Timeline.ContextMenu.LINKED_TO_CLIP,
                                c.getLabel() != null ? c.getLabel() : tr(DirectorLang.Timeline.ContextMenu.UNNAMED)))
                        .orElse(tr(DirectorLang.Timeline.ContextMenu.LINKED_TO_CLIP_GENERIC))
                    : tr(DirectorLang.Timeline.ContextMenu.UNLINKED_EVENT);

            TimelineContextMenuBuilder builder = TimelineContextMenuBuilder
                    .custom(commandHistory, "AudioEventMenu")
                    .disabledItem(tr(DirectorLang.Timeline.ContextMenu.AUDIO_EVENT_AT, audioEvent.getStartTime()))
                    .disabledItem(linkedInfo)
                    .separator();

            if (linked) {
                builder.item(tr(DirectorLang.Timeline.ContextMenu.UNLINK_FROM_CLIP), () -> audioService.unlinkEvent(audioEvent));
            } else {
                builder.disabledItem(tr(DirectorLang.Timeline.ContextMenu.UNLINK_ALREADY_INDEPENDENT));
            }

            builder.separator()
                    .item(tr(DirectorLang.Timeline.ContextMenu.DELETE_SELECTED),
                            () -> {
                                if (panel != null) {
                                    panel.onDeleteSelectedClicked();
                                }
                            },
                            "Del",
                            panel != null && model.getSelectedCount() > 1)
                    .command(tr(DirectorLang.Timeline.ContextMenu.DELETE_AUDIO_EVENT),
                            new com.director.ui.timeline.commands.RemoveAutomationKeyframeCommand(model, track, audioEvent),
                            "Del");

            return builder.build();
        }

        // ⭐ 正交相机关键帧菜单
        if (keyframe instanceof com.director.timeline.model.camera.path.OrthoPathClip.OrthoKeyframe orthoKf) {
            var orthoClip = track.findOrthoPathClipForKeyframe(orthoKf);
            if (track.isLocked() || orthoClip == null) {
                return TimelineContextMenuBuilder
                        .custom(commandHistory, "OrthoKeyframeMenu")
                        .disabledItem(tr(DirectorLang.Timeline.ContextMenu.CAMERA_KEYFRAME_AT, orthoKf.getTime()))
                        .disabledItem(tr(DirectorLang.Timeline.ContextMenu.TRACK_LOCKED))
                        .build();
            }
            TimelineContextMenuBuilder builder = TimelineContextMenuBuilder
                    .custom(commandHistory, "OrthoKeyframeMenu")
                    .disabledItem(tr(DirectorLang.Timeline.ContextMenu.CAMERA_KEYFRAME_AT, orthoKf.getTime()))
                    .separator();
            for (var interp : new com.director.timeline.model.TimelineInterpolation[] {
                    com.director.timeline.model.TimelineInterpolation.SMOOTH,
                    com.director.timeline.model.TimelineInterpolation.LINEAR,
                    com.director.timeline.model.TimelineInterpolation.STEP }) {
                String labelKey = switch (interp) {
                    case LINEAR -> "gui.director.camera.ortho.kf.interp.linear";
                    case STEP -> "gui.director.camera.ortho.kf.interp.step";
                    default -> "gui.director.camera.ortho.kf.interp.smooth";
                };
                String prefix = orthoKf.getInterpolation() == interp ? "✓ " : "   ";
                builder.item(prefix + tr(labelKey), () -> {
                    var prev = orthoKf.getInterpolation();
                    commandHistory.executeCommand(new com.director.ui.timeline.commands.StateChangeCommand(
                            model, "Change Ortho Keyframe Interpolation",
                            () -> { orthoKf.setInterpolation(prev); com.director.timeline.playback.camera.TimelineCameraController.getInstance().previewAt(model.getCurrentTime()); },
                            () -> { orthoKf.setInterpolation(interp); com.director.timeline.playback.camera.TimelineCameraController.getInstance().previewAt(model.getCurrentTime()); }
                    ));
                });
            }
            builder.separator();
            builder.item(tr(DirectorLang.Timeline.ContextMenu.DELETE_KEYFRAME), () -> {
                var before = orthoClip.copy();
                if (orthoClip.removeKeyframe(orthoKf.getId())) {
                    var after = orthoClip.copy();
                    model.clearSelection();
                    commandHistory.executeCommand(new com.director.ui.timeline.commands.StateChangeCommand(
                            model, "Remove Ortho Keyframe",
                            () -> { orthoClip.setKeyframes(before.getKeyframes()); com.director.timeline.playback.camera.TimelineCameraController.getInstance().previewAt(model.getCurrentTime()); },
                            () -> { orthoClip.setKeyframes(after.getKeyframes()); com.director.timeline.playback.camera.TimelineCameraController.getInstance().previewAt(model.getCurrentTime()); }
                    ));
                }
            }, "Del");
            return builder.build();
        }

        // ⭐ 摄像机关键帧：使用专门的 Mine-imator / Blender 风格菜单
        if (keyframe instanceof com.director.timeline.model.camera.CameraKeyframe cameraKeyframe) {
            // ⭐ v5.0：检查轨道是否锁定或未激活
            if (track.isLocked()) {
                // 锁定的轨道：显示禁用菜单
                return TimelineContextMenuBuilder
                        .custom(commandHistory, "CameraKeyframeMenu")
                        .disabledItem(tr(DirectorLang.Timeline.ContextMenu.CAMERA_KEYFRAME_AT, cameraKeyframe.getTime()))
                        .disabledItem(tr(DirectorLang.Timeline.ContextMenu.TRACK_LOCKED))
                        .build();
            }
            
            com.director.timeline.playback.camera.TimelineCameraController controller =
                    com.director.timeline.playback.camera.TimelineCameraController.getInstance();
            com.director.timeline.model.TimelineTrack activeTrack = controller.getActiveCameraTrack();
            
            if (activeTrack != track) {
                return TimelineContextMenuBuilder
                        .custom(commandHistory, "CameraKeyframeMenu")
                        .disabledItem(tr(DirectorLang.Timeline.ContextMenu.CAMERA_KEYFRAME_AT, cameraKeyframe.getTime()))
                        .disabledItem(tr(DirectorLang.Timeline.ContextMenu.TRACK_INACTIVE))
                        .build();
            }
            
            return new CameraKeyframeContextMenu(commandHistory, cameraKeyframe, track, model);
        }

        String menuLabel = keyframe.getName();
        switch (keyframe) {
            case WeatherKeyframe ignored -> menuLabel = tr(DirectorLang.Timeline.ContextMenu.WEATHER_KEYFRAME);
            case TimelineMarker ignored -> menuLabel = tr(DirectorLang.Timeline.ContextMenu.MARKER);
            default -> {
            }
        }

        return TimelineContextMenuBuilder
                .custom(commandHistory, "AutomationKeyframeMenu")
                .disabledItem(String.format("%s @ %.3fs", menuLabel, keyframe.getStartTime()))
                .separator()
                .command(tr(DirectorLang.Timeline.ContextMenu.DELETE_KEYFRAME),
                        new com.director.ui.timeline.commands.RemoveAutomationKeyframeCommand(model, track, keyframe),
                        "Del")
                .build();  // ⭐⭐ 修复：使用 build() 而不是 open()，由 openContextMenuForHit 统一打开
    }

    private void appendSplit(TimelineContextMenuBuilder builder, TimelineClip clip) {
        if (!com.director.ui.timeline.commands.SplitClipCommand.canSplit(clip, model.getCurrentTime())) return;
        builder.command(tr(DirectorLang.Timeline.ContextMenu.SPLIT_AT_PLAYHEAD),
                new com.director.ui.timeline.commands.SplitClipCommand(model, clip.getParentTrack(), clip, model.getCurrentTime()),
                "Ctrl+K");
    }

    private TimelineContextMenu createTrackHeaderMenu(TimelineTrack track, int trackIndex) {
        if (track == null) {
            return TimelineContextMenuBuilder
                    .forTrack(commandHistory)
                    .disabledItem(tr(DirectorLang.Timeline.ContextMenu.NO_TRACK))
                    .build();
        }

        List<TimelineTrack> tracks = model.getTracks();
        boolean locked = track.isLocked();
        boolean canMoveUp = !locked && trackIndex > 0;
        boolean canMoveDown = !locked && trackIndex >= 0 && trackIndex < tracks.size() - 1;

        String trackName = track.getName();
        DeleteTrackCommand deleteTrackCmd = new DeleteTrackCommand(model, track, tracks);

        TimelineContextMenuBuilder builder = TimelineContextMenuBuilder
                .forTrack(commandHistory)
                .disabledItem(tr(DirectorLang.Timeline.ContextMenu.TRACK_LABEL, trackName))
                .disabledItem(tr(DirectorLang.Timeline.ContextMenu.TRACK_TYPE, track.getType().getDisplayName()))
                .separator()
                .command(locked
                        ? tr(DirectorLang.Timeline.ContextMenu.UNLOCK_TRACK)
                        : tr(DirectorLang.Timeline.ContextMenu.LOCK_TRACK),
                    new ToggleTrackLockCommand(model, track))
                .separator()
                .item(tr(DirectorLang.Timeline.ContextMenu.RENAME_TRACK), () -> TrackRenameDialog.open(track), null, !locked)
                .separator()
                .command(tr(DirectorLang.Timeline.ContextMenu.MOVE_TRACK_UP),
                    new MoveTrackCommand(model, trackIndex, trackIndex - 1),
                    "Alt+Up",
                    canMoveUp)
                .command(tr(DirectorLang.Timeline.ContextMenu.MOVE_TRACK_DOWN),
                    new MoveTrackCommand(model, trackIndex, trackIndex + 1),
                    "Alt+Down",
                    canMoveDown)
                .separator()
                .command(tr(DirectorLang.Timeline.ContextMenu.DELETE_TRACK), deleteTrackCmd, "Del", !locked)
                .separator();

        addTrackTypeSpecificMenu(builder, track);
        return builder.build();  // ⭐⭐ 修复：使用 build() 而不是 open()，由 openContextMenuForHit 统一打开
    }

    // =========================================================
    // 空白区域菜单
    // =========================================================
    public TimelineContextMenu createEmptyAreaMenu(float time) {
        return createEmptyAreaMenu(null, time);
    }

    public TimelineContextMenu createEmptyAreaMenu(TimelineTrack track, float time) {
        float safeTime = Float.isFinite(time) ? Math.max(0f, time) : Math.max(0f, model.getCurrentTime());
        TimelineContextMenuBuilder builder = TimelineContextMenuBuilder
                .custom(commandHistory, "TimelineEmptyAreaMenu")
                .disabledItem(tr(DirectorLang.Timeline.ContextMenu.TIME_AT, safeTime))
                .separator();

        if (track != null && track.getType() == TrackType.CAMERA) {
            addCameraPathSubmenu(builder, track, safeTime);
            var clipboard = com.director.ui.timeline.state.ClipboardManager.getInstance();
            if (clipboard.hasPathClips() && !track.isLocked()) {
                builder.item(tr("gui.director.camera.paste_path_clip"), () -> {
                    var pasted = clipboard.pastePathClipsToTrack(track, model, commandHistory, safeTime);
                    if (!pasted.isEmpty()) {
                        DirectorServices.get().uiSelection().setCurrentSelection(pasted.getFirst());
                    }
                }, "Ctrl+V");
            }
            builder
                    .item(tr("gui.director.camera.cut_at_playhead"), () ->
                            com.director.ui.properties.adapters.CameraTrackPropertyAdapter.addCut(
                                    model, track, safeTime))
                    .item(tr(DirectorLang.Timeline.ContextMenu.CAMERA_PROPERTIES), () ->
                            DirectorServices.get().uiSelection().selectTrack(track))
                    .separator();
        } else if (track != null && track.getType() == TrackType.LIGHT) {
            addLightClipSubmenu(builder, track, safeTime);
            builder.separator();
        } else if (track != null && track.getType() == TrackType.VOXEL) {
            addVoxelCreationMenu(builder, track, safeTime);
            builder.separator();
        } else if (track != null && track.getType() == TrackType.PARTICLE) {
            addParticleEmitterSubmenu(builder, track, safeTime);
            builder.separator();
        } else if (track != null && track.getType() == TrackType.DIALOGUE) {
            addDialogueBubbleSubmenu(builder, track, safeTime);
            builder.separator();
        }

        TimelineContextMenuBuilder.SubMenuBuilder addTrackSubmenu = builder.submenu(tr(DirectorLang.Timeline.ContextMenu.NEW_TRACK_SUBMENU));
        for (com.director.timeline.model.TrackType type : com.director.timeline.model.TrackType.values()) {
            addTrackSubmenu.item(TrackI18n.iconAndName(type), () -> createNewTrack(type));
        }
        addTrackSubmenu.end();
        
        builder.separator();
        
        builder.command(tr(DirectorLang.Timeline.ContextMenu.ADD_MARKER_AT_PLAYHEAD),
                new com.director.ui.timeline.commands.AddMarkerCommand(
                        model,
                        new TimelineMarker(tr(DirectorLang.Timeline.DefaultNames.MARKER_AT, formatTime(safeTime)), safeTime)));

        return builder.build();  // ⭐⭐ 修复：使用 build() 而不是 open()，由 openContextMenuForHit 统一打开
    }

    private void addDialogueBubbleSubmenu(TimelineContextMenuBuilder builder, TimelineTrack track, float startTime) {
        String menuTitle = "添加对话气泡";
        if (track.isLocked()) {
            builder.submenu(menuTitle)
                    .disabledItem(tr(DirectorLang.Timeline.ContextMenu.TRACK_LOCKED))
                    .end();
            return;
        }
        float safeStart = Float.isFinite(startTime) ? Math.max(0f, startTime) : Math.max(0f, model.getCurrentTime());
        var sub = builder.submenu(menuTitle);
        boolean hasActors = false;
        java.util.Set<java.util.UUID> seen = new java.util.HashSet<>();
        for (TimelineTrack t : model.getTracks()) {
            var actor = t != null ? t.getActorTrackPayload() : null;
            if (actor == null || actor.getActorRef() == null) continue;
            java.util.UUID actorId = actor.getActorRef().getActorId();
            if (!seen.add(actorId)) continue;
            hasActors = true;
            String actorName = actor.getDisplayName();
            sub.item(actorName + " 说话", () -> insertNewDialogueClip(track, safeStart, actorId, actorName + "：你好！"));
        }
        if (hasActors) {
            sub.separator();
        }
        sub.item("固定坐标气泡（旁白/说明牌）", () -> insertNewDialogueClip(track, safeStart, null, "场景说明文字"));
        sub.end();
    }

    private void insertNewDialogueClip(
            TimelineTrack track,
            float startTime,
            java.util.UUID actorId,
            String defaultText) {
        if (track == null || track.isLocked() || model == null || model.isPlaying()) return;
        net.minecraft.util.math.Vec3d pos = com.director.ui.properties.adapters.ParticleEmitterClipPropertyAdapter.resolveCrosshairOrFrontPos();
        var cfg = com.director.dialogue.DialogueConfig.defaults(
                actorId, defaultText, com.director.dialogue.SpeechBubbleStyle.SPEECH, pos.x, pos.y, pos.z);
        float endTime = startTime + 3.0f;
        var clip = new com.director.dialogue.DialogueClip(
                com.director.dialogue.DialogueClip.summarizeText(defaultText, cfg.style()),
                startTime, endTime, cfg);
        var cmd = new com.director.ui.timeline.commands.InsertClipCommand(model, track, clip, ignored -> {}, null);
        var res = commandHistory != null
                ? commandHistory.executeCommand(cmd)
                : (track.addClip(clip)
                        ? com.director.ui.timeline.commands.TimelineCommand.Result.APPLIED
                        : com.director.ui.timeline.commands.TimelineCommand.Result.REJECTED);
        if (res == com.director.ui.timeline.commands.TimelineCommand.Result.APPLIED) {
            if (model.getDuration() < endTime) {
                model.setDuration(endTime);
            }
            model.selectItem(clip, false);
            DirectorServices.get().uiSelection().setSelection(com.director.ui.selection.SelectionType.CLIP, clip);
        }
    }

    private void addParticleEmitterSubmenu(TimelineContextMenuBuilder builder, TimelineTrack track, float startTime) {
        String menuTitle = "添加粒子发生器";
        if (track.isLocked()) {
            builder.submenu(menuTitle)
                    .disabledItem(tr(DirectorLang.Timeline.ContextMenu.TRACK_LOCKED))
                    .end();
            return;
        }
        float safeStart = Float.isFinite(startTime) ? Math.max(0f, startTime) : Math.max(0f, model.getCurrentTime());
        var sub = builder.submenu(menuTitle);
        for (com.director.atmosphere.ParticleEmitterPreset preset : com.director.atmosphere.ParticleEmitterPreset.values()) {
            sub.item(preset.displayName(), () -> insertNewParticleEmitterClip(track, safeStart, preset));
        }
        sub.end();
    }

    private void insertNewParticleEmitterClip(
            TimelineTrack track,
            float startTime,
            com.director.atmosphere.ParticleEmitterPreset preset) {
        if (track == null || track.isLocked() || model == null || model.isPlaying()) return;
        net.minecraft.util.math.Vec3d pos = com.director.ui.properties.adapters.ParticleEmitterClipPropertyAdapter.resolveCrosshairOrFrontPos();
        int seed = java.util.concurrent.ThreadLocalRandom.current().nextInt(1, 999_999);
        var cfg = com.director.atmosphere.ParticleEmitterConfig.defaults(preset, pos.x, pos.y, pos.z, seed);
        float endTime = startTime + preset.defaultDuration();
        var clip = new com.director.atmosphere.ParticleEmitterClip(preset.displayName(), startTime, endTime, cfg);
        var cmd = new com.director.ui.timeline.commands.InsertClipCommand(model, track, clip, ignored -> {}, null);
        var res = commandHistory != null
                ? commandHistory.executeCommand(cmd)
                : (track.addClip(clip)
                        ? com.director.ui.timeline.commands.TimelineCommand.Result.APPLIED
                        : com.director.ui.timeline.commands.TimelineCommand.Result.REJECTED);
        if (res == com.director.ui.timeline.commands.TimelineCommand.Result.APPLIED) {
            if (model.getDuration() < endTime) {
                model.setDuration(endTime);
            }
            model.selectItem(clip, false);
            DirectorServices.get().uiSelection().setSelection(com.director.ui.selection.SelectionType.CLIP, clip);
        }
    }

    private void addLightClipSubmenu(TimelineContextMenuBuilder builder, TimelineTrack track, float startTime) {
        String menuTitle = com.director.ui.panels.LightsPanel.tr("add_light_clip_menu");
        if (track.isLocked()) {
            builder.submenu(menuTitle)
                    .disabledItem(tr(DirectorLang.Timeline.ContextMenu.TRACK_LOCKED))
                    .end();
            return;
        }
        float safeStart = Float.isFinite(startTime) ? Math.max(0f, startTime) : Math.max(0f, model.getCurrentTime());
        float maxEnd = safeStart + 5.0f;
        for (TimelineClip existing : track.getClips()) {
            if (existing == null) continue;
            if (safeStart >= existing.getStartTime() && safeStart < existing.getEndTime()) {
                builder.submenu(menuTitle)
                        .disabledItem(com.director.ui.panels.LightsPanel.tr("light_clip_exists_here"))
                        .end();
                return;
            }
            if (existing.getStartTime() > safeStart && existing.getStartTime() < maxEnd) {
                maxEnd = existing.getStartTime();
            }
        }
        float endTime = maxEnd;
        if (endTime - safeStart < 0.05f) {
            builder.submenu(menuTitle)
                    .disabledItem(com.director.ui.panels.LightsPanel.tr("light_clip_no_space"))
                    .end();
            return;
        }

        var sub = builder.submenu(menuTitle);
        sub.item(com.director.ui.panels.LightsPanel.tr("new_point_clip"), () -> insertNewLightClip(track, safeStart, endTime, com.director.lighting.LightType.POINT, false));
        sub.item(com.director.ui.panels.LightsPanel.tr("new_spotlight_clip"), () -> insertNewLightClip(track, safeStart, endTime, com.director.lighting.LightType.POINT, true));
        sub.item(com.director.ui.panels.LightsPanel.tr("new_area_clip"), () -> insertNewLightClip(track, safeStart, endTime, com.director.lighting.LightType.AREA, false));

        var allLights = model.getPointLights();
        if (!allLights.isEmpty()) {
            sub.separator();
            // Prioritize the light already used on this track if any
            java.util.UUID trackLightId = null;
            for (TimelineClip c : track.getClips()) {
                if (c instanceof com.director.lighting.LightTimelineClip lc) {
                    trackLightId = lc.lightId();
                    break;
                }
            }
            java.util.List<com.director.lighting.PointLight> ordered = new java.util.ArrayList<>(allLights);
            if (trackLightId != null) {
                java.util.UUID preferredId = trackLightId;
                ordered.sort((a, b) -> Boolean.compare(b.id().equals(preferredId), a.id().equals(preferredId)));
            }
            for (var light : ordered) {
                boolean groupLocked = com.director.lighting.LightEditContext.isLightGroupLocked(model, light);
                String baseLabel = light.id().equals(trackLightId)
                        ? com.director.ui.panels.LightsPanel.tr("track_existing_light_prefix", light.name())
                        : com.director.ui.panels.LightsPanel.tr("existing_light_prefix", light.name());
                String label = groupLocked
                        ? (baseLabel + " " + com.director.ui.panels.LightsPanel.tr("group_locked_tag"))
                        : baseLabel;
                if (groupLocked) {
                    sub.disabledItem(label);
                } else {
                    sub.item(label, () -> insertExistingLightClip(track, light, safeStart, endTime));
                }
            }
        }
        sub.end();
    }

    private void insertExistingLightClip(TimelineTrack track, com.director.lighting.PointLight light, float startTime, float endTime) {
        if (track.isLocked() || com.director.lighting.LightEditContext.isLightGroupLocked(model, light)) return;
        com.director.ui.lighting.PointLightParameterEditing.finish();
        var clip = new com.director.lighting.LightTimelineClip(light.name(), startTime, endTime, light.id());
        var res = commandHistory.executeCommand(
                new com.director.ui.timeline.commands.InsertClipCommand(model, track, clip, null, null));
        if (res == com.director.ui.timeline.commands.TimelineCommand.Result.APPLIED) {
            model.selectItem(clip, false);
            DirectorServices.get().uiSelection().setSelection(com.director.ui.selection.SelectionType.CLIP, clip);
            com.director.lighting.PointLightRuntime.invalidateLogicCache();
            com.director.lighting.PointLightRuntime.update(model);
        }
    }

    private void insertNewLightClip(TimelineTrack track, float startTime, float endTime,
                                    com.director.lighting.LightType type, boolean spotlight) {
        if (track.isLocked()) return;
        com.director.ui.lighting.PointLightParameterEditing.finish();
        double x = 0, y = 66, z = 0;
        float yaw = 0f, pitch = 0f;
        var client = net.minecraft.client.MinecraftClient.getInstance();
        if (client != null && client.gameRenderer != null && client.gameRenderer.getCamera() != null) {
            var cam = client.gameRenderer.getCamera();
            var pos = cam.getPos();
            yaw = (-cam.getYaw()) % 360f;
            if (yaw >= 180f) yaw -= 360f;
            if (yaw < -180f) yaw += 360f;
            pitch = Math.max(-90f, Math.min(90f, cam.getPitch()));
            var fwd = com.director.lighting.PointLightMarkerRenderer.computeSpotlightDirection(yaw, pitch);
            var target = pos.add(fwd.multiply(3.0));
            x = target.x; y = target.y; z = target.z;
        }
        com.director.lighting.PointLight created = type == com.director.lighting.LightType.AREA
                ? com.director.lighting.PointLight.createArea(x, y, z, yaw, pitch)
                : spotlight
                ? com.director.lighting.PointLight.createSpotlight(x, y, z, yaw, pitch)
                : com.director.lighting.PointLight.create(x, y, z);
        var clip = new com.director.lighting.LightTimelineClip(created.name(), startTime, endTime, created.id());
        var res = commandHistory.executeCommand(
                new com.director.ui.timeline.commands.InsertClipCommand(model, track, clip, null, created));
        if (res == com.director.ui.timeline.commands.TimelineCommand.Result.APPLIED) {
            model.selectItem(clip, false);
            DirectorServices.get().uiSelection().setSelection(com.director.ui.selection.SelectionType.CLIP, clip);
            com.director.lighting.PointLightRuntime.invalidateLogicCache();
            com.director.lighting.PointLightRuntime.update(model);
        }
    }

    private void addCameraPathSubmenu(TimelineContextMenuBuilder builder, TimelineTrack track, float startTime) {
        if (track.isLocked()) {
            builder.submenu(tr(DirectorLang.Timeline.ContextMenu.CAMERA_PATH_SUBMENU))
                    .disabledItem(tr(DirectorLang.Timeline.ContextMenu.TRACK_LOCKED))
                    .end();
            return;
        }
        builder
                .submenu(tr(DirectorLang.Timeline.ContextMenu.CAMERA_PATH_SUBMENU))
                .item(tr(DirectorLang.Timeline.ContextMenu.CREATE_CUSTOM_PATH), () -> {
                    CustomPathClip customClip = getCustomPathClip(startTime);
                    commandHistory.executeCommand(
                            new com.director.ui.timeline.commands.AddPathClipCommand(model, track, customClip)
                    );
                    model.selectItem(customClip, false);
                    DirectorServices.get().uiSelection().setCurrentSelection(customClip);
                    LOGGER.info("[TimelineContextMenuFactory] 创建自定义路径: {} @ {}s",
                            customClip.getName(), startTime);
                })
                .item(tr(DirectorLang.Timeline.ContextMenu.CREATE_ORBIT_PATH), () -> {
                    float duration = 5.0f;
                    OrbitPathClip orbitClip = getOrbitPathClip(startTime, duration);
                    commandHistory.executeCommand(
                            new com.director.ui.timeline.commands.AddPathClipCommand(model, track, orbitClip));
                    model.selectItem(orbitClip, false);
                    DirectorServices.get().uiSelection().setCurrentSelection(orbitClip);
                    LOGGER.info("[TimelineContextMenuFactory] 创建围绕路径: {} @ {}s",
                            orbitClip.getName(), startTime);
                })
                .item(tr("gui.director.camera.follow.create"), () -> {
                    var follow = new com.director.timeline.model.camera.path.FollowPathClip(
                            tr("gui.director.camera.follow.name") + " " + formatTime(startTime), startTime, startTime + 5);
                    var camera = com.director.timeline.playback.camera.CameraRuntime.getInstance().getCurrentSample();
                    if (camera != null) follow.fallback = camera.position();
                    commandHistory.executeCommand(new com.director.ui.timeline.commands.AddPathClipCommand(model, track, follow));
                    model.selectItem(follow, false);
                    DirectorServices.get().uiSelection().setCurrentSelection(follow);
                })
                .item(tr(DirectorLang.Timeline.ContextMenu.CREATE_DOLLY_PATH), () -> {
                    DollyPathClip dollyClip = getDollyPathClip(startTime);
                    commandHistory.executeCommand(
                            new com.director.ui.timeline.commands.AddPathClipCommand(model, track, dollyClip));
                    model.selectItem(dollyClip, false);
                    DirectorServices.get().uiSelection().setCurrentSelection(dollyClip);
                    LOGGER.info("[TimelineContextMenuFactory] 创建推拉路径: {} @ {}s",
                            dollyClip.getName(), startTime);
                })
                .item(tr(DirectorLang.Timeline.ContextMenu.CREATE_CRANE_PATH), () -> {
                    CranePathClip craneClip = getCranePathClip(startTime);
                    commandHistory.executeCommand(
                            new com.director.ui.timeline.commands.AddPathClipCommand(model, track, craneClip));
                    model.selectItem(craneClip, false);
                    DirectorServices.get().uiSelection().setCurrentSelection(craneClip);
                    LOGGER.info("[TimelineContextMenuFactory] 创建升降路径: {} @ {}s",
                            craneClip.getName(), startTime);
                })
                .item(tr("gui.director.camera.ortho.create"), () -> {
                    var orthoClip = new com.director.timeline.model.camera.path.OrthoPathClip(
                            tr("gui.director.camera.ortho.default_name") + " " + formatTime(startTime),
                            startTime, startTime + 5.0f);
                    var camera = com.director.timeline.playback.camera.CameraRuntime.getInstance().getCurrentSample();
                    if (camera != null && camera.position() != null) {
                        float camYaw = Float.isFinite(camera.yaw()) ? camera.yaw() : 0f;
                        float camPitch = Float.isFinite(camera.pitch()) ? Math.clamp(camera.pitch(), -89.9f, 89.9f) : 0f;
                        orthoClip.setYaw(camYaw);
                        orthoClip.setPitch(camPitch);
                        net.minecraft.util.math.Vec3d targetPos = null;
                        var mc = net.minecraft.client.MinecraftClient.getInstance();
                        if (mc != null && mc.crosshairTarget instanceof net.minecraft.util.hit.BlockHitResult bhr
                                && bhr.getType() == net.minecraft.util.hit.HitResult.Type.BLOCK) {
                            targetPos = bhr.getPos();
                        }
                        if (targetPos == null) {
                            net.minecraft.util.math.Vec3d forward = com.director.timeline.model.camera.path.OrthoViewPreset
                                    .forwardFromYawPitch(camYaw, camPitch);
                            targetPos = camera.position().add(forward.multiply(16.0));
                        }
                        orthoClip.setTargetCenter(targetPos);
                    }
                    commandHistory.executeCommand(
                            new com.director.ui.timeline.commands.AddPathClipCommand(model, track, orthoClip));
                    model.selectItem(orthoClip, false);
                    DirectorServices.get().uiSelection().setCurrentSelection(orthoClip);
                    LOGGER.info("[TimelineContextMenuFactory] 创建正交视图: {} @ {}s",
                            orthoClip.getName(), startTime);
                })
                .separator()
                .submenu(tr("gui.director.take.menu"), sub -> {
                    var mc = net.minecraft.client.MinecraftClient.getInstance();
                    String blocked = mc.getServer() == null || mc.player == null || !mc.player.isAlive()
                            || mc.getCameraEntity() != mc.player ? tr("gui.director.take.unavailable") : null;
                    String sync = blocked != null || PlayerCameraRecorder.canSync(model, startTime)
                            ? blocked : tr("gui.director.take.range");
                    String key = com.director.client.DirectorClient.recordingKeyLabel();
                    String hint = key.isEmpty() ? "" : tr("gui.director.take.pauseHint") + " " + key;
                    sub.recordingIndicator()
                            .item(tr("gui.director.take.start"), () -> {
                                PlayerCameraRecorder.request(model, track, commandHistory, false);
                            }, hint, blocked)
                            .item(tr("gui.director.take.sync"), () -> {
                                PlayerCameraRecorder.request(model, track, commandHistory, true);
                            }, hint, sync)
                            .separator();
                    for (boolean recovery : new boolean[]{false, true}) {
                        String missing = tr(recovery ? "gui.director.take.noDraft" : "gui.director.take.empty");
                        sub.item(tr(recovery ? "gui.director.take.recover" : "gui.director.take.insert"), () -> {
                            String name = tr("gui.director.take.name");
                            var take = recovery ? PlayerCameraRecorder.recover(name, startTime)
                                    : PlayerCameraRecorder.load(name, startTime);
                            if (take != null) {
                                commandHistory.executeCommand(new com.director.ui.timeline.commands.AddPathClipCommand(model, track, take));
                                model.selectItem(take, false);
                                DirectorServices.get().uiSelection().setCurrentSelection(take);
                            } else if (mc.player != null) {
                                mc.player.sendMessage(net.minecraft.text.Text.literal(missing), false);
                            }
                        }, null, PlayerCameraRecorder.hasMaterial(recovery) ? null : missing);
                    }
                })
                .end();
    }
    
    /**
     * ⭐ 创建新轨道的辅助方法（支持撤销/重做）
     * 
     * <p>自动激活和撤销恢复由 AddTrackCommand 统一处理。
     */
    private void createNewTrack(com.director.timeline.model.TrackType type) {

        // 计算同类型轨道数量
        long sameTypeCount = model.getTracks().stream()
                .filter(t -> t.getType() == type)
                .count();
        
        String trackName = type.getDisplayName() + " " + (sameTypeCount + 1);
        TimelineTrack newTrack = getTimelineTrack(type, trackName);

        // 使用 AddTrackCommand 添加轨道（支持撤销/重做）
        com.director.ui.timeline.commands.AddTrackCommand cmd = 
            new com.director.ui.timeline.commands.AddTrackCommand(model, newTrack);
        commandHistory.executeCommand(cmd);
        
        // 通知面板数据变化（如果有面板引用）
        if (panel != null) {
            // 面板可能有 onDataChanged 回调
            // 这里我们依赖命令历史触发模型更新
        }
        
        LOGGER.info("[TimelineContextMenuFactory] 创建新轨道 {} (类型: {}, 同类型第 {} 个)",
                trackName, type.getDisplayName(), sameTypeCount + 1);
    }

    private static @NotNull TimelineTrack getTimelineTrack(TrackType type, String trackName) {
        TimelineTrack newTrack;

        // 如果是音频轨道，使用 AudioTrack 类
        if (type == TrackType.AUDIO) {
            newTrack = new com.director.timeline.model.audio.AudioTrack(trackName);
        } else {
            newTrack = new TimelineTrack(trackName, type);
            if (type == TrackType.ACTOR) {
                newTrack.setActorTrackPayload(new com.director.timeline.model.entity.ActorTrack(trackName));
            }
        }
        return newTrack;
    }

    // =========================================================
    // Track Type Specific
    // =========================================================
    private void addVoxelCreationMenu(TimelineContextMenuBuilder builder, TimelineTrack track, float time) {
        if (track.isLocked() || !Float.isFinite(com.director.ui.voxel.VoxelCreation.endAt(track,time))) {
            builder.disabledItem(tr(track.isLocked() ? DirectorLang.Timeline.ContextMenu.TRACK_LOCKED
                    : "gui.director.graphics.noSpace"));
            return;
        }
        builder.item(tr("gui.director.voxel.create"),
                        () -> com.director.ui.voxel.VoxelCreation.create(model,track,time,false,null))
                .item(tr("gui.director.voxel.import"),
                        () -> com.director.ui.voxel.VoxelCreation.create(model,track,time,true,null));
        var geometry = builder.submenu(tr("gui.director.voxel.geometry"));
        var names = tr("gui.director.voxel.geometryKinds").split(",");
        for (var kind : VoxelGeometry.Kind.values())
            geometry.item(names[kind.ordinal()],() -> com.director.ui.voxel.VoxelCreation.create(model,track,time,true,kind));
        geometry.end();
        var submenu = builder.submenu(tr("gui.director.voxel.fromContainer"));
        var sources = DirectorServices.get().containers().getAllContainers().stream()
                .filter(c -> c.getType()!=com.director.core.container.ContainerType.DEMOLITION)
                .sorted(java.util.Comparator.comparing(com.director.core.container.Container::getName)).toList();
        if (sources.isEmpty()) submenu.disabledItem(tr("gui.director.voxel.emptyShape"));
        for (var source:sources) {
            submenu.item(source.getName()+"##"+source.getId(),
                    () -> com.director.ui.container.VoxelImport.copy(source,track,time));
        }
        submenu.end();
    }

    private void addTrackTypeSpecificMenu(TimelineContextMenuBuilder builder, TimelineTrack track) {
        TrackType type = track.getType();
        if (type == null) {
            return;
        }

        float time = model.getCurrentTime();
        switch (type) {
            case VOXEL -> addVoxelCreationMenu(builder,track,time);
            case CONTAINER -> {
                // ⚠️ 标记已移至时间标尺右键菜单，不再在轨道右键菜单中显示
                // if (type.supportsMarkers()) {
                //     builder.submenu("标记")
                //         .command("在当前位置添加标记",
                //             new AddAutomationKeyframeCommand(
                //                 model,
                //                 track,
                //                 new TimelineMarker("Marker @" + formatTime(time), time)))
                //     .end();
                // }
            }
            case CAMERA -> {
                builder
                    .item(tr(DirectorLang.Timeline.ContextMenu.CAMERA_PROPERTIES), () -> {
                        DirectorServices.get().uiSelection().selectTrack(track);
                        LOGGER.info("[TimelineContextMenuFactory] 打开摄像机属性: {}", track.getName());
                    })
                    .item(tr("gui.director.camera.cut_at_playhead"), () -> {
                        com.director.ui.properties.adapters.CameraTrackPropertyAdapter.addCut(
                                model, track, model.getCurrentTime());
                    })
                    .separator();
                addCameraPathSubmenu(builder, track, model.getCurrentTime());
            }
            case WEATHER -> builder
                .submenu(tr(DirectorLang.Timeline.ContextMenu.WEATHER_KEYFRAME_SUBMENU))
                    .command(tr(DirectorLang.Timeline.ContextMenu.ADD_WEATHER_KEYFRAME),
                        new AddAutomationKeyframeCommand(
                            model,
                            track,
                            new WeatherKeyframe(tr(DirectorLang.Timeline.DefaultNames.WEATHER_AT, formatTime(time)), time)))
                .end();
            case LIGHT -> addLightClipSubmenu(builder, track, model.getCurrentTime());
            case ACTOR -> {
                var authoring = ActorTrackClipAuthoringService.getInstance();
                String blockKey = authoring.creationBlockReason(model, track);
                String block = blockKey == null ? null : ActorPropertyAdapterI18n.tr(blockKey);
                String propBlockKey = authoring.propEventBlockReason(model, track);
                String propBlock = propBlockKey == null ? null : ActorPropertyAdapterI18n.tr(propBlockKey);
                builder
                        .item(tr(DirectorLang.Timeline.ContextMenu.ENTITY_TRANSFORM),
                                () -> authoring.openTransformInspector(model, track),
                                null, authoring.canOpenTransformInspector(model, track))
                        .submenu(tr(DirectorLang.Timeline.ContextMenu.CREATE_ENTITY_CLIP_SUBMENU))
                            .item(tr("gui.director.actor.spawn_edit.create", (int) EntitySpawnClip.DEFAULT_DURATION_SECONDS), () -> {
                                float currentTime = model.getCurrentTime();
                                EntitySpawnClip clip =
                                    new EntitySpawnClip(
                                        tr(DirectorLang.Timeline.DefaultNames.ENTITY_SPAWN), currentTime,
                                        currentTime + EntitySpawnClip.DEFAULT_DURATION_SECONDS);
                                addEntityClip(track, clip);
                            }, null, block)
                            .item(tr(DirectorLang.Timeline.ContextMenu.ENTITY_ANIMATION), () -> {
                                float currentTime = model.getCurrentTime();
                                EntityAnimationClip clip =
                                    new EntityAnimationClip(
                                        tr(DirectorLang.Timeline.DefaultNames.ENTITY_ANIMATION), currentTime, currentTime + 2.0f);
                                addEntityClip(track, clip);
                            }, null, block)
                            .separator()
                            .submenu(tr(DirectorLang.Timeline.ContextMenu.ACTOR_ACTION_SUBMENU), actionMenu -> {
                                var actor = resolveTrackActor(track);
                                boolean any = false;
                                for (ActorActionType action : ActorActionType.values()) {
                                    if (action == ActorActionType.CUSTOM) continue;
                                    if (actor != null && !ActorCapabilities.of(actor).supports(action)) continue;
                                    any = true;
                                    ActorActionType chosen = action;
                                    actionMenu.item(ActorPropertyAdapterI18n.actionSemanticLabel(action),
                                            () -> createAuthoredActorClip(track, ActorTrackClipKind.ACTION, chosen),
                                            null, block);
                                }
                                if (!any) {
                                    // Unbound / unknown actor: still offer brush-or-IDLE create; authoring will refuse clearly.
                                    actionMenu.item(ActorPropertyAdapterI18n.actionSemanticLabel(
                                                    ActionBrushState.get() != null ? ActionBrushState.get() : ActorActionType.IDLE),
                                            () -> createAuthoredActorClip(track, ActorTrackClipKind.ACTION,
                                                    ActionBrushState.get()),
                                            null, block);
                                }
                            })
                            .item(tr(DirectorLang.Timeline.ContextMenu.ACTOR_POSE), () ->
                                    createAuthoredActorClip(track, ActorTrackClipKind.POSE), null, block)
                            .submenu(tr(DirectorLang.Timeline.ContextMenu.PROP_EVENT_SUBMENU), propMenu -> propMenu
                                .item(tr(DirectorLang.Timeline.ContextMenu.PROP_ATTACH),
                                        () -> addPropEventClip(track, EntityActionClip.ActionType.ATTACH_PROP), null, propBlock)
                                .item(tr(DirectorLang.Timeline.ContextMenu.PROP_DETACH),
                                        () -> addPropEventClip(track, EntityActionClip.ActionType.DETACH_PROP), null, propBlock)
                                .item(tr(DirectorLang.Timeline.ContextMenu.PROP_SWITCH),
                                        () -> addPropEventClip(track, EntityActionClip.ActionType.SWITCH_PROP), null, propBlock)
                                .item(tr(DirectorLang.Timeline.ContextMenu.PROP_THROW),
                                        () -> addPropEventClip(track, EntityActionClip.ActionType.THROW_PROP), null, propBlock)
                            )
                            .item(tr(DirectorLang.Timeline.ContextMenu.ENTITY_STATE), () ->
                                    createAuthoredActorClip(track, ActorTrackClipKind.STATE), null, block)
                            // Spawn-owned LookAt interval (not a track-level LookAt clip).
                            .item(tr("gui.director.actor.clip.create.look_at_spawn_interval"), () ->
                                    createAuthoredActorClip(track, ActorTrackClipKind.LOOK_AT_CAMERA), null, block)
                            .item(tr(DirectorLang.Timeline.ContextMenu.ENTITY_DESPAWN), () -> {
                                float currentTime = model.getCurrentTime();
                                EntityDespawnClip clip =
                                    new EntityDespawnClip(
                                        tr(DirectorLang.Timeline.DefaultNames.ENTITY_DESPAWN), currentTime, currentTime + 1.0f);
                                addEntityClip(track, clip);
                            }, null, block)
                            .separator()
                            .item(tr(DirectorLang.Timeline.ContextMenu.ACTOR_RELATION), () -> {
                                var created = com.director.ui.actor.track.ActorTrackClipAuthoringService.getInstance()
                                        .createRelation(model, track);
                                if (created != null && com.director.core.DirectorServices.isInitialized()
                                        && created.getEntityClip() != null) {
                                    model.selectItem(created, false);
                                    com.director.core.DirectorServices.get().uiSelection().selectClip(created.getEntityClip());
                                }
                            }, null, block)
                        .end();
            }
            default -> { /* no-op */ }
        }
    }

    private @NotNull CranePathClip getCranePathClip(float currentTime) {
        float duration = 5.0f; // 默认 5 秒

        // 创建 Crane Path Clip
        CranePathClip craneClip =
            new CranePathClip(
                tr(DirectorLang.Timeline.DefaultNames.CRANE_PATH_AT, formatTime(currentTime)),
                    currentTime,
                currentTime + duration
            );

        // 设置默认参数
        craneClip.setHeightDelta(10.0f); // 默认高度变化 10 方块（上升）

        // ⭐ 新建时固化“起始位置 = 当前相机位置”，避免播放时进入片段再捕获导致大跳变
        try {
            var sample = com.director.timeline.playback.camera.CameraRuntime.getInstance().getCurrentSample();
            if (sample != null && sample != com.director.timeline.playback.camera.CameraSample.EMPTY) {
                craneClip.alignFromContext(new com.director.timeline.model.camera.path.CameraPathEnterContext(
                        sample.position(), sample.yaw(), sample.pitch()
                ));
                craneClip.setAlignStartToCurrentPosition(false);
            }
        } catch (Exception ignored) {
        }
        return craneClip;
    }

    private @NotNull CustomPathClip getCustomPathClip(float currentTime) {
        float duration = 5.0f;
        return new CustomPathClip(
            tr(DirectorLang.Timeline.DefaultNames.CUSTOM_PATH_AT, formatTime(currentTime)),
            currentTime,
            currentTime + duration
        );
    }

    private @NotNull DollyPathClip getDollyPathClip(float currentTime) {
        float duration = 5.0f; // 默认 5 秒

        // 创建 Dolly Path Clip
        DollyPathClip dollyClip =
            new DollyPathClip(
                tr(DirectorLang.Timeline.DefaultNames.DOLLY_PATH_AT, formatTime(currentTime)),
                    currentTime,
                currentTime + duration
            );

        // 设置默认参数
        dollyClip.setDistance(5.0f); // 默认推拉距离 5 方块
        dollyClip.setDirectionMode(
            DollyPathClip.DirectionMode.CAMERA_FORWARD
        );

        // ⭐ 新建时固化“起始位置/方向 = 当前相机状态”，避免播放进入片段时重新捕获导致参数失真
        try {
            var sample = com.director.timeline.playback.camera.CameraRuntime.getInstance().getCurrentSample();
            if (sample != null && sample != com.director.timeline.playback.camera.CameraSample.EMPTY) {
                dollyClip.alignFromContext(new com.director.timeline.model.camera.path.CameraPathEnterContext(
                        sample.position(), sample.yaw(), sample.pitch()
                ));
                dollyClip.setAlignStartToCurrentPosition(false);
            }
        } catch (Exception ignored) {
        }
        return dollyClip;
    }

    private @NotNull OrbitPathClip getOrbitPathClip(float currentTime, float duration) {
        // 新建时以当前玩家视角为环绕起点：镜头在环上，注视环绕中心（方块中心或视线前方默认距离）
        OrbitPathClip clip = new OrbitPathClip(
                tr(DirectorLang.Timeline.DefaultNames.ORBIT_PATH_AT, formatTime(currentTime)),
                currentTime,
                currentTime + duration,
                net.minecraft.util.math.Vec3d.ZERO,
                10.0f,
                64.0f
        );

        try {
            net.minecraft.client.MinecraftClient client = net.minecraft.client.MinecraftClient.getInstance();
            com.director.timeline.playback.camera.CameraSample sample =
                    com.director.timeline.playback.camera.CameraAccessor.sampleFromGameCamera(client);
            if (sample == null) {
                sample = com.director.timeline.playback.camera.CameraRuntime.getInstance().getCurrentSample();
            }
            if (sample != null && sample != com.director.timeline.playback.camera.CameraSample.EMPTY) {
                var ctx = new com.director.timeline.model.camera.path.CameraPathEnterContext(
                        sample.position(), sample.yaw(), sample.pitch()
                );
                var center = com.director.timeline.model.camera.path.OrbitCenterResolver.resolve(client, ctx);
                clip.alignFromCurrentCamera(ctx, center);
                clip.setEndAngle(clip.getStartAngle() + 360f);
            }
        } catch (Exception ignored) {
        }

        return clip;
    }

    private void createAuthoredActorClip(TimelineTrack track, ActorTrackClipKind kind) {
        createAuthoredActorClip(track, kind, kind == ActorTrackClipKind.ACTION ? ActionBrushState.get() : null);
    }

    private void createAuthoredActorClip(TimelineTrack track, ActorTrackClipKind kind, ActorActionType actionType) {
        var service = ActorTrackClipAuthoringService.getInstance();
        var clip = service.createClip(model, track, kind, actionType);
        if (clip == null) {
            notifyActorClipRefusal(service.lastRefusal());
            return;
        }
        service.focusCreatedInterval(model, clip);
    }

    private static com.director.actor.Actor resolveTrackActor(TimelineTrack track) {
        if (track == null || track.getActorTrackPayload() == null
                || track.getActorTrackPayload().getActorRef() == null) return null;
        return ActorRegistryManager.getInstance()
                .getActor(track.getActorTrackPayload().getActorRef().getActorId())
                .orElse(null);
    }

    private void addPropEventClip(TimelineTrack track, EntityActionClip.ActionType type) {
        if (track == null || type == null) return;
        var service = ActorTrackClipAuthoringService.getInstance();
        var wrapper = service.createPropEvent(model, track, type);
        if (wrapper == null) {
            notifyActorClipRefusal(service.lastRefusal());
            return;
        }
        service.focusCreatedPropEvent(model, wrapper);
    }

    private void addEntityClip(TimelineTrack track, EntityClip clip) {
        if (track == null || clip == null) {
            return;
        }
        String blocked = ActorTrackClipAuthoringService.getInstance().creationBlockReason(model, track);
        if (blocked != null) {
            notifyActorClipRefusal(blocked);
            return;
        }
        commandHistory.executeCommand(new AddEntityClipCommand(model, track, clip));
        var wrapper = clip.getTimelineClip();
        if (DirectorServices.isInitialized() && wrapper != null && track.getClips().contains(wrapper)) {
            model.selectItem(wrapper, false);
            DirectorServices.get().uiSelection().selectClip(clip);
        }
    }

    private void notifyActorClipRefusal(String key) {
        LOGGER.warn("[TimelineContextMenuFactory] 未创建演员片段: {}", key);
        if (!DirectorServices.isInitialized() || key == null || key.isBlank()) return;
        var client = net.minecraft.client.MinecraftClient.getInstance();
        if (client == null || client.player == null) return;
        client.player.sendMessage(net.minecraft.text.Text.literal(
                com.director.i18n.ActorPropertyAdapterI18n.tr(key)), false);
    }

    /**
     * ⭐ 创建 Path Clip 的右键菜单
     */
    private TimelineContextMenu createPathClipMenu(com.director.ui.timeline.interaction.PathClipHit pathClipHit) {
        if (pathClipHit == null) {
            return TimelineContextMenuBuilder
                    .custom(commandHistory, "PathClipMenu")
                    .disabledItem(tr(DirectorLang.Timeline.ContextMenu.NO_PATH_CLIP))
                    .build();
        }
        
        com.director.timeline.model.camera.path.CameraPathClip clip = pathClipHit.clip();
        com.director.timeline.model.TimelineTrack track = pathClipHit.track();
        
        if (clip == null || track == null) {
            return TimelineContextMenuBuilder
                    .custom(commandHistory, "PathClipMenu")
                    .disabledItem(tr(DirectorLang.Timeline.ContextMenu.NO_PATH_CLIP))
                    .build();
        }
        
        if (track.isLocked()) {
            return TimelineContextMenuBuilder
                    .custom(commandHistory, "PathClipMenu")
                    .disabledItem(tr(DirectorLang.Timeline.ContextMenu.PATH_CLIP_LABEL, clip.getName()))
                    .disabledItem(tr(DirectorLang.Timeline.ContextMenu.TRACK_LOCKED))
                    .build();
        }
        
        TimelineContextMenuBuilder builder = TimelineContextMenuBuilder
                .custom(commandHistory, "PathClipMenu")
                .disabledItem(tr(DirectorLang.Timeline.ContextMenu.PATH_CLIP_LABEL, clip.getName()))
                .disabledItem(tr(DirectorLang.Timeline.ContextMenu.TIME_RANGE, clip.getStartTime(), clip.getEndTime()))
                .separator()
                .item(tr(DirectorLang.Timeline.ContextMenu.PATH_PROPERTIES), () -> {
                    model.selectItem(clip, false);
                    DirectorServices.get().uiSelection().setCurrentSelection(clip);
                    LOGGER.info("[TimelineContextMenuFactory] 打开 Path Clip 属性: {}", clip.getName());
                })
                .separator()
                ;

        builder.item(tr("gui.director.timeline.context.copy_camera_properties"), () ->
                com.director.ui.properties.adapters.CameraClipPropertyClipboard.copyFrom(clip));
        builder.item(tr("gui.director.timeline.context.paste_camera_properties"), () -> {
            if (!com.director.ui.properties.adapters.CameraClipPropertyClipboard.hasData() || track.isLocked()) return;
            var beforeSnap = com.director.ui.properties.adapters.CameraClipPropertyClipboard.captureSnapshot(clip);
            if (com.director.ui.properties.adapters.CameraClipPropertyClipboard.pasteTo(clip)) {
                var afterSnap = com.director.ui.properties.adapters.CameraClipPropertyClipboard.captureSnapshot(clip);
                commandHistory.executeCommand(new com.director.ui.timeline.commands.StateChangeCommand(
                        model,
                        tr("gui.director.camera.undo.paste_properties"),
                        () -> { beforeSnap.run(); com.director.timeline.playback.camera.TimelineCameraController.getInstance().onKeyframeChanged(); },
                        () -> { afterSnap.run(); com.director.timeline.playback.camera.TimelineCameraController.getInstance().onKeyframeChanged(); }));
                com.director.timeline.playback.camera.TimelineCameraController.getInstance().onKeyframeChanged();
            }
        }, null, com.director.ui.properties.adapters.CameraClipPropertyClipboard.hasData());
        builder.separator();

        if (com.director.timeline.playback.camera.ProceduralToCustomCameraConverter.isConvertibleType(clip)) {
            builder.item(tr("gui.director.timeline.context.convert_to_custom_camera"), () -> {
                var cmd = new com.director.ui.timeline.commands.ConvertProceduralCameraToCustomCommand(model, track, clip);
                var res = commandHistory.executeCommand(cmd);
                if (res == com.director.ui.timeline.commands.TimelineCommand.Result.APPLIED && cmd.getConvertedClip() != null) {
                    DirectorServices.get().uiSelection().setCurrentSelection(cmd.getConvertedClip());
                } else if (cmd.getRejectReason() != null) {
                    var client = net.minecraft.client.MinecraftClient.getInstance();
                    if (client != null && client.inGameHud != null) {
                        client.inGameHud.setOverlayMessage(
                                net.minecraft.text.Text.translatable(cmd.getRejectReason()), false);
                    }
                }
            });
            builder.separator();
        }
        if (clip instanceof com.director.timeline.model.camera.path.FollowPathClip
                || clip instanceof com.director.timeline.model.camera.path.RecordedPathClip) {
            for (int fps : new int[]{30, 60}) {
                builder.item(tr("gui.director.camera.follow.bake") + " · " + fps + " FPS", () -> {
                    var baked = com.director.timeline.playback.camera.FollowCameraBaker.bake(
                            track, clip, fps, clip.getName() + " · " + fps + " FPS");
                    if (baked.isPresent()) {
                        commandHistory.executeCommand(new com.director.ui.timeline.commands.AddTrackCommand(model, baked.get()));
                    } else {
                        var client = net.minecraft.client.MinecraftClient.getInstance();
                        if (client != null && client.inGameHud != null) client.inGameHud.setOverlayMessage(
                                net.minecraft.text.Text.translatable("gui.director.camera.follow.bakeFailed"), false);
                    }
                });
            }
            builder.separator();
        }
        if (clip instanceof CustomPathClip customPathClip) {
            builder.item(tr(DirectorLang.Timeline.ContextMenu.ADD_CAMERA_KEYFRAME), () -> {
                float currentTime = Math.max(customPathClip.getStartTime(),
                        Math.min(customPathClip.getEndTime(), model.getCurrentTime()));
                String timeLabel = formatTime(currentTime);
                CameraKeyframe keyframe = new CameraKeyframe(
                        tr(DirectorLang.Timeline.DefaultNames.CAMERA_AT, timeLabel), currentTime);
                boolean captured = com.director.ui.camera.path.CameraCaptureFeedback.capture(keyframe);
                if (!captured) {
                    LOGGER.warn("[TimelineContextMenu] 摄像机状态捕获失败（可能不在玩家模式），取消添加关键帧");
                    return;
                }
                commandHistory.executeCommand(
                    new com.director.ui.timeline.commands.AddCameraPathKeyframeCommand(model, customPathClip, keyframe)
                );
            });
            builder.separator();
        } else if (clip instanceof com.director.timeline.model.camera.path.OrthoPathClip orthoPathClip) {
            builder.item(tr(DirectorLang.Timeline.ContextMenu.ADD_CAMERA_KEYFRAME), () -> {
                float maxTime = Math.max(orthoPathClip.getStartTime(), orthoPathClip.getEndTime() - 0.001f);
                float currentTime = Math.max(orthoPathClip.getStartTime(),
                        Math.min(maxTime, model.getCurrentTime()));
                var before = orthoPathClip.copy();
                var cur = orthoPathClip.sampleState(currentTime);
                orthoPathClip.upsertKeyframeFromState(
                        currentTime,
                        cur.targetCenter(),
                        cur.yaw(),
                        cur.pitch(),
                        cur.orthoHalfHeight(),
                        orthoPathClip.isManualClippingPlanes(),
                        cur.nearPlane(),
                        cur.farPlane()
                );
                var after = orthoPathClip.copy();
                commandHistory.executeCommand(new com.director.ui.timeline.commands.StateChangeCommand(
                        model,
                        "Add Ortho Camera Keyframe",
                        () -> {
                            orthoPathClip.setKeyframes(before.getKeyframes());
                            com.director.timeline.playback.camera.TimelineCameraController.getInstance().previewAt(model.getCurrentTime());
                        },
                        () -> {
                            orthoPathClip.setKeyframes(after.getKeyframes());
                            com.director.timeline.playback.camera.TimelineCameraController.getInstance().previewAt(model.getCurrentTime());
                        }
                ));
            });
            builder.separator();
        }

        builder.item(tr("gui.director.camera.copy_path_clip"), () ->
                com.director.ui.timeline.state.ClipboardManager.getInstance().copyPathClip(clip), "Ctrl+C");
        var clipboard = com.director.ui.timeline.state.ClipboardManager.getInstance();
        if (clipboard.hasPathClips()) {
            builder.item(tr("gui.director.camera.paste_path_clip"), () -> {
                var pasted = clipboard.pastePathClipsToTrack(track, model, commandHistory, model.getCurrentTime());
                if (!pasted.isEmpty()) {
                    DirectorServices.get().uiSelection().setCurrentSelection(pasted.getFirst());
                }
            }, "Ctrl+V");
        }
        builder.separator();
        builder.command(tr(DirectorLang.Timeline.ContextMenu.DELETE_PATH_CLIP),
                    new com.director.ui.timeline.commands.DeletePathClipCommand(model, track, clip), 
                    "Del");
        
        return builder.build();
    }

    private String formatTime(float time) {
        return String.format("%.2f", time);
    }
}
