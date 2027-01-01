package com.director.timeline.playback.camera;

import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.path.CameraPathClip;
import com.director.timeline.model.camera.path.CameraPathEnterContext;
import com.director.timeline.model.camera.path.CameraPathSample;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.model.camera.path.RecordedPathClip;
import net.minecraft.util.math.Vec3d;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;
import java.util.function.DoubleSupplier;
import java.util.function.BiFunction;

/**
 * CameraTrackSampler v1.0
 *
 * <p>
 * 负责对单个摄像机轨道进行采样。
 * 
 * <p>
 * 核心功能：
 * <ul>
 * <li>维护一组 CameraKeyframe（通常来自某条 CAMERA 轨道）</li>
 * <li>根据关键帧的 SegmentPathType / RotationInterpolation 等进行插值</li>
 * <li>提供 sample(time) 方法，返回 CameraSample</li>
 * </ul>
 *
 * <p>
 * 注意：
 * <ul>
 * <li>只负责采样逻辑，不关心轨道管理</li>
 * <li>采样策略与 TimelineCameraPathManager 保持一致</li>
 * <li>为了代码复用，内部使用 TimelineCameraPathManager 进行实际采样</li>
 * </ul>
 */
public final class CameraTrackSampler {

    private static final Logger LOGGER = LoggerFactory.getLogger(CameraTrackSampler.class);

    /** 排序后的关键帧列表 */
    private final List<CameraKeyframe> keyframes = new ArrayList<>();

    /** 摄像机轨道引用（用于访问 Path Clips） */
    private TimelineTrack cameraTrack;

    /** 内部使用的 PathManager（用于实际采样） */
    private final TimelineCameraPathManager pathManager = new TimelineCameraPathManager();

    /** ⭐ 记录上一帧激活的 PathClip，用于检测"刚进入"事件 */
    private CameraPathClip lastActivePathClip = null;

    /** ⭐ 记录上一帧的摄像机状态，用于传递给 onEnter() */
    private CameraSample lastSample = null;

    /** 当前 PathClip 入口处的朝向（Dolly/Crane 保持构图用） */
    private CameraPathClip entryOrientationClip = null;
    private float entryOrientationYaw = 0f;
    private float entryOrientationPitch = 0f;

    /** ⭐ 是否正在接管摄像机控制权（用于 tick() 状态管理） */
    private boolean active = false;
    /** Deterministic project/cut seeds vs temporary Minecraft free-look seeds (DIR-027-R02). */
    enum EntrySource { DETERMINISTIC, RUNTIME }

    private record EnterCache(CameraPathEnterContext context, EntrySource source) {}

    private final Map<CameraPathClip, EnterCache> entries = new IdentityHashMap<>();
    private final Set<CameraPathClip> resolving = Collections.newSetFromMap(new IdentityHashMap<>());
    private CameraSample entrySeed;
    private EntrySource entrySeedSource;
    private boolean allowRuntimeSeed=true;
    public void resetPathState() {
        entries.clear(); resolving.clear(); lastActivePathClip = null;
        entryOrientationClip = null; lastSample = null; entrySeed = null; entrySeedSource = null;
    }

    private final DoubleSupplier defaultFov;
    private final BiFunction<UUID, Float, Vec3d> actorEyeAt;

    public CameraTrackSampler() {
        this(CameraSample.EMPTY::fov);
    }

    CameraTrackSampler(DoubleSupplier defaultFov) {
        this(defaultFov, (actorId, time) -> null);
    }

    CameraTrackSampler(DoubleSupplier defaultFov, BiFunction<UUID, Float, Vec3d> actorEyeAt) {
        this.defaultFov = defaultFov;
        this.actorEyeAt = actorEyeAt;
    }

    /**
     * 设置摄像机轨道引用（用于访问 Path Clips）
     * 
     * <p>
     * ⭐ 重要：当轨道切换时，重置状态跟踪，确保新的 PathClip 能正确触发 onEnter()
     */
    public void setCameraTrack(TimelineTrack track) {
        // ⭐ 如果轨道切换，重置状态跟踪
        if (this.cameraTrack != track) {
            this.lastActivePathClip = null;
            this.lastSample = null;
            this.entryOrientationClip = null;
        }
        if (this.cameraTrack != track) resetPathState();
        this.cameraTrack = track;
    }

    /**
     * 设置关键帧列表（会自动排序）
     */
    public void setKeyframes(Collection<CameraKeyframe> frames) {
        entries.clear(); resolving.clear();
        lastActivePathClip = null; entryOrientationClip = null;
        keyframes.clear();
        if (frames != null && !frames.isEmpty()) {
            keyframes.addAll(frames);
            keyframes.sort(Comparator.comparingDouble(CameraKeyframe::getTime));
        }
        // 同步到 PathManager
        pathManager.setKeyframes(keyframes);
    }

    /**
     * 获取当前关键帧列表（只读）
     */
    public List<CameraKeyframe> getKeyframes() {
        return Collections.unmodifiableList(keyframes);
    }

    /**
     * ⭐ 停止播放时调用，清空 PathClip 状态，确保下次播放时 onEnter() 能重新触发
     * 
     * <p>
     * 这是解决"播放停止后再次播放时 PathClip 不响应"的关键方法
     */
    public void onStop() {
        entries.clear();
        entrySeed = null;
        entrySeedSource = null;
        lastActivePathClip = null;
        entryOrientationClip = null;
        // Keep the previous sample for orientation fallback.
        active = false;
        if (LOGGER.isDebugEnabled()) {
            LOGGER.debug("[CameraTrackSampler] 停止播放，清空 PathClip 状态");
        }
    }

    /**
     * ⭐ 在播放模式下，每一帧调用（统一的 tick 驱动入口）
     * 
     * <p>
     * 这是从"UI 驱动"升级为"时间驱动"的核心方法。
     * 所有播放相关的采样都通过此方法统一管理。
     * 
     * <p>
     * 工作流程：
     * <ul>
     * <li>PLAYING：采样当前时间（时间推进由 TimelinePanel.updatePlayback() 负责）</li>
     * <li>SCRUBBING：采样当前时间（不推进时间）</li>
     * <li>STOPPED：清空状态，释放控制权</li>
     * </ul>
     * 
     * <p>
     * ⭐ 注意：虽然建议架构中 tick() 应该推进时间，但当前 TimelinePanel 已经在推进时间。
     * 为了保持兼容性，这里只负责采样，不推进时间。未来可以重构让 tick() 完全负责时间推进。
     * 
     * @param timelineModel 时间轴模型（提供时间与播放状态）
     * @return 如果成功采样则返回 CameraSample，否则返回 empty
     */
    public Optional<CameraSample> tick(TimelineModel timelineModel) {
        if (timelineModel == null) {
            return Optional.empty();
        }

        boolean playing = timelineModel.isPlaying();
        boolean scrubbing = timelineModel.isScrubbing();

        // ⭐ 判断播放状态
        if (playing) {
            // ▶️ 播放：采样当前时间
            float currentTime = timelineModel.getCurrentTime();
            Optional<CameraSample> result = sampleAtTime(currentTime);
            active = true;
            return result;

        } else if (scrubbing) {
            // 🖱️ Scrubbing：采样当前帧
            float currentTime = timelineModel.getCurrentTime();
            Optional<CameraSample> result = sampleAtTime(currentTime);
            active = true;
            return result;

        } else {
            // ⏹️ 停止：释放摄像机控制权
            if (active) {
                onStop();
            }
            return Optional.empty();
        }
    }

    /**
     * ⭐ 公共接口：在指定时间采样摄像机状态（向后兼容）
     * 
     * <p>
     * 注意：建议使用 tick() 方法进行统一的播放驱动。
     * 此方法保留用于 Scrubbing 等需要直接采样的场景。
     * 
     * @param clip 时间（秒）
     * @return 如果成功采样则返回 CameraSample，否则返回 empty
     */
    /** Package-visible for export preflight / tests (DIR-032-02). */
    static boolean hasExplicitEntry(CameraPathClip clip) {
        if (clip instanceof RecordedPathClip || clip instanceof CustomPathClip
                || clip instanceof com.director.timeline.model.camera.path.FollowPathClip
                || clip instanceof com.director.timeline.model.camera.path.OrthoPathClip) return true;
        if(clip instanceof com.director.timeline.model.camera.path.DollyPathClip value)
            return !value.isAlignStartToCurrentPosition() && value.getStartPosition()!=null && value.getDollyDirection()!=null;
        if(clip instanceof com.director.timeline.model.camera.path.CranePathClip value)
            return !value.isAlignStartToCurrentPosition() && value.getStartPosition()!=null;
        if(clip instanceof com.director.timeline.model.camera.path.OrbitPathClip value) {
            boolean explicitHeight = value.getHeightMode() == com.director.timeline.model.camera.path.OrbitPathClip.HeightMode.ABSOLUTE
                    || (value.getHeightMode() == com.director.timeline.model.camera.path.OrbitPathClip.HeightMode.KEEP_CURRENT
                        && value.getCachedHeight() != null && Float.isFinite(value.getCachedHeight()));
            return explicitHeight
                    && value.getRadiusMode() == com.director.timeline.model.camera.path.OrbitPathClip.RadiusMode.ABSOLUTE
                    && value.getStartAngleMode() == com.director.timeline.model.camera.path.OrbitPathClip.StartAngleMode.CUSTOM;
        }
        return false;
    }

    /**
     * Relative Dolly/Crane/Orbit that need a deterministic predecessor, cut seed, or fixed anchor
     * before offline export (DIR-032-02). Explicit anchors and self-contained clips return false.
     */
    public static boolean needsRelativeDeterministicEntry(CameraPathClip clip) {
        if (clip == null || hasExplicitEntry(clip)) return false;
        return clip instanceof com.director.timeline.model.camera.path.DollyPathClip
                || clip instanceof com.director.timeline.model.camera.path.CranePathClip
                || clip instanceof com.director.timeline.model.camera.path.OrbitPathClip;
    }

    void setScheduledEntry(boolean scheduled, CameraSample seed) {
        allowRuntimeSeed = !scheduled;
        entrySeed = seed;
        entrySeedSource = seed == null ? null : EntrySource.DETERMINISTIC;
        lastSample = null;
        entries.clear();
        lastActivePathClip = null;
        entryOrientationClip = null;
    }

    /**
     * Apply runtime entry-seed policy for the current sampling mode.
     * Transitioning to {@code false} drops RUNTIME caches/seeds once — not every frame.
     */
    void setAllowRuntimeSeed(boolean allow) {
        if (this.allowRuntimeSeed == allow) {
            return;
        }
        this.allowRuntimeSeed = allow;
        if (!allow) {
            discardRuntimeEntryState();
        }
    }

    boolean allowsRuntimeSeed() {
        return allowRuntimeSeed;
    }

    EntrySource entrySeedSource() {
        return entrySeedSource;
    }

    /** Drop temporary free-look seeds/caches; keep deterministic cut/keyframe entries. */
    private void discardRuntimeEntryState() {
        if (entrySeedSource == EntrySource.RUNTIME) {
            entrySeed = null;
            entrySeedSource = null;
        }
        entries.entrySet().removeIf(e -> e.getValue().source() == EntrySource.RUNTIME);
        // Force re-enter so PathClip.onEnter cannot keep a RUNTIME-aligned start pose.
        lastActivePathClip = null;
        entryOrientationClip = null;
    }

    /** Query on detached clips/keys; never consumes playback entry state or current camera. */
    public Optional<CameraSample> sampleSnapshot(TimelineTrack source,Collection<CameraKeyframe> frames,float time) {
        // Only deterministic scheduled/cut seeds may cross into snapshot (DIR-027-R03).
        CameraSample seed = source == cameraTrack && entrySeedSource == EntrySource.DETERMINISTIC
                ? entrySeed : null;
        return sampleSnapshot(source, frames, time, seed);
    }

    Optional<CameraSample> sampleSnapshot(TimelineTrack source, Collection<CameraKeyframe> frames,
                                          float time, CameraSample seed) {
        if(source==null || source.isMuted() || !Float.isFinite(time) || time<0) return Optional.empty();
        // A custom shot is self-contained. A keys-only track likewise needs no clip entry state.
        var activeClip = source.findActivePathClip(time);
        if (activeClip instanceof RecordedPathClip recorded)
            return Optional.of(applyClipProjection(recorded,
                    applyActorFraming(recorded, recorded.sampleCamera(time), time)));
        if (activeClip instanceof CustomPathClip custom && !custom.getKeyframes().isEmpty()) {
            return Optional.ofNullable(sampleCustomClip(custom, time, source.getCameraDefaultInterpolation(), true));
        }
        if (!source.hasCameraPathClips()) {
            return sampleDetachedKeys(frames, time, source.getCameraDefaultInterpolation(), false);
        }

        var track=new TimelineTrack(source.getName(),com.director.timeline.model.TrackType.CAMERA);
        track.setCameraDefaultInterpolation(source.getCameraDefaultInterpolation());
        for(var clip:source.getCameraPathClips()) {
            var copy=clip.copy();
            if(clip instanceof com.director.timeline.model.camera.path.DollyPathClip original && copy instanceof com.director.timeline.model.camera.path.DollyPathClip value)
                value.setAlignStartToCurrentPosition(original.isAlignStartToCurrentPosition());
            if(clip instanceof com.director.timeline.model.camera.path.CranePathClip original && copy instanceof com.director.timeline.model.camera.path.CranePathClip value)
                value.setAlignStartToCurrentPosition(original.isAlignStartToCurrentPosition());
            track.addCameraPathClip(copy);
        }
        var query=new CameraTrackSampler(defaultFov, actorEyeAt);query.setCameraTrack(track);
        query.setKeyframes(frames.stream().map(CameraKeyframe::copy).toList());
        query.entrySeed = seed;
        query.entrySeedSource = seed == null ? null : EntrySource.DETERMINISTIC;
        query.allowRuntimeSeed = false;
        return query.sample(time);
    }

    private static Optional<CameraSample> sampleDetachedKeys(Collection<CameraKeyframe> frames, float time,
                                                             CameraKeyframe.SegmentPathType interpolation,
                                                             boolean uniformArcLength) {
        if (frames.isEmpty()) return Optional.empty();
        var path = new TimelineCameraPathManager();
        path.setDefaultInterpolation(interpolation);
        path.setUniformArcLength(uniformArcLength);
        path.setKeyframes(frames.stream().map(CameraKeyframe::copy).toList());
        return path.sample(time);
    }

    public Optional<CameraSample> sample(float timeSeconds) {
        return sampleAtTime(timeSeconds);
    }

    /**
     * ⭐ 内部采样方法：在指定时间采样摄像机状态（优先使用 Path Clip）
     * 
     * <p>
     * 这是所有采样逻辑的统一入口（tick() 和 sample() 都调用此方法）。
     * 
     * <p>
     * 采样优先级：
     * <ol>
     * <li>如果存在激活的 CameraPathClip，使用 Path Clip 计算位置和朝向</li>
     * <li>否则，使用关键帧插值计算位置和朝向</li>
     * <li>FOV、Roll、DOF 等参数从关键帧获取（如果没有关键帧，使用默认值）</li>
     * </ol>
     * 
     * <p>
     * ⭐ 新增功能：检测"刚进入"PathClip 事件，触发 onEnter() 生命周期钩子
     * 
     * @param timeSeconds 时间（秒）
     * @return 如果成功采样则返回 CameraSample，否则返回 empty
     */
    private CameraKeyframe.SegmentPathType trackInterpolation() {
        return cameraTrack == null ? CameraKeyframe.SegmentPathType.CATMULL_ROM
                : cameraTrack.getCameraDefaultInterpolation();
    }

    private Optional<CameraSample> sampleAtTime(float timeSeconds) {
        // Live tick/sample must honor mute the same way as sampleSnapshot (DIR-028-03).
        if (cameraTrack != null && cameraTrack.isMuted()) {
            return Optional.empty();
        }
        if (pathManager.setDefaultInterpolation(trackInterpolation())) {
            entries.clear();
            lastActivePathClip = null;
            entryOrientationClip = null;
        }
        // ⭐ 优先检查 Path Clip
        CameraPathClip activePathClip = null;
        if (cameraTrack != null && cameraTrack.hasCameraPathClips()) {
            activePathClip = cameraTrack.findActivePathClip(timeSeconds);

            // ⭐ 调试日志：检查 PathClip 检测
            if (LOGGER.isTraceEnabled()) {
                if (activePathClip != null) {
                    LOGGER.trace("[CameraTrackSampler] 找到激活的 PathClip: {} @ {}s (轨道: {})",
                            activePathClip.getClass().getSimpleName(), timeSeconds,
                            cameraTrack != null ? cameraTrack.getName() : "null");
                } else {
                    LOGGER.trace("[CameraTrackSampler] 未找到激活的 PathClip @ {}s (轨道: {}, 有PathClips: {})",
                            timeSeconds,
                            cameraTrack != null ? cameraTrack.getName() : "null",
                            cameraTrack != null && cameraTrack.hasCameraPathClips());
                }
            }
        }

        // ⭐ 检测是否"刚进入"PathClip（关键逻辑）
        if (activePathClip != null && activePathClip != lastActivePathClip) {
            if (LOGGER.isDebugEnabled()) {
                LOGGER.debug("[CameraTrackSampler] 检测到进入 PathClip: {} @ {}s",
                        activePathClip.getClass().getSimpleName(), timeSeconds);
            }

            CameraPathEnterContext ctx = resolvePathClipEnterContext(activePathClip);
            if(ctx==null && !allowRuntimeSeed && !hasExplicitEntry(activePathClip)) return Optional.empty();
            if (ctx != null) {
                activePathClip.onEnter(ctx);
                entryOrientationClip = activePathClip;
                entryOrientationYaw = ctx.yaw;
                entryOrientationPitch = ctx.pitch;
            } else if (!hasExplicitEntry(activePathClip) && LOGGER.isWarnEnabled()) {
                // Custom/Recorded/Follow are self-contained — missing enter context is not an error.
                LOGGER.warn("[CameraTrackSampler] 无法解析 PathClip 进入上下文: {} @ {}s",
                        activePathClip.getClass().getSimpleName(), timeSeconds);
            }
        }

        Vec3d position;
        float yaw, pitch;

        // ⭐ 缓存关键帧采样结果，避免后续 FOV/Roll/DOF 部分重复调用 pathManager.sample()
        CameraSample cachedKeyframeSample = null;

        if (activePathClip != null) {
            com.director.client.camera.CameraRenderOverride.publishHideClouds(activePathClip.isHideClouds());
        } else {
            com.director.client.camera.CameraRenderOverride.publishHideClouds(false);
        }

        if (activePathClip != null) {
            if (activePathClip instanceof RecordedPathClip recorded) {
                lastActivePathClip = recorded;
                lastSample = applyClipProjection(recorded,
                        applyActorFraming(recorded, recorded.sampleCamera(timeSeconds), timeSeconds));
                return Optional.of(lastSample);
            }
            if (activePathClip instanceof CustomPathClip customPathClip) {
                CameraSample customSample = sampleCustomClip(customPathClip, timeSeconds, trackInterpolation(), false);
                if (customSample != null) {
                    lastActivePathClip = activePathClip;
                    lastSample = applyClipProjection(customPathClip, customSample);
                    return Optional.of(lastSample);
                }
            }
            if (activePathClip instanceof com.director.timeline.model.camera.path.OrthoPathClip orthoClip) {
                var orthoState = orthoClip.sampleState(timeSeconds);
                var mode = orthoClip.getProjectionMode();
                CameraSample orthoSample = new CameraSample(
                        orthoState.cameraPosition(),
                        orthoState.yaw(),
                        orthoState.pitch(),
                        0.0f,
                        orthoClip.effectiveFov(),
                        orthoState.nearPlane(),
                        orthoState.farPlane(),
                        false,
                        10.0f,
                        2.8f,
                        mode,
                        orthoState.orthoHalfHeight()
                );
                lastActivePathClip = orthoClip;
                lastSample = applyActorFraming(orthoClip, orthoSample, timeSeconds);
                return Optional.of(lastSample);
            }
            // 使用 Path Clip 计算位置和朝向
            CameraPathSample pathSample = activePathClip.sample(timeSeconds);

            // ⭐ 防御：如果 pathSample 为 null，fallback 到关键帧
            if (pathSample == null) {
                if (LOGGER.isWarnEnabled()) {
                    LOGGER.warn("[CameraTrackSampler] PathClip.sample() 返回 null @ {}s，fallback 到关键帧", timeSeconds);
                }
                // Fallback 到关键帧采样
                if (keyframes.isEmpty()) {
                    lastActivePathClip = null;
                    lastSample = null;
                    return Optional.empty();
                }
                Optional<CameraSample> keyframeSample = pathManager.sample(timeSeconds);
                if (keyframeSample.isEmpty()) {
                    lastActivePathClip = null;
                    lastSample = null;
                    return Optional.empty();
                }
                CameraSample kfSample = keyframeSample.get();
                cachedKeyframeSample = kfSample;
                position = kfSample.position();
                yaw = kfSample.yaw();
                pitch = kfSample.pitch();
            } else {
                position = pathSample.getPosition();

                // ⭐ 处理 lookAt 为 null 的情况（Dolly/Crane 保持构图）
                if (pathSample.hasLookAt()) {
                    // 有明确的 lookAt，从 lookAt 安全计算 yaw/pitch（含零半径/重合/垂直奇点保护）
                    Vec3d rawDelta = pathSample.getLookAt().subtract(position);
                    float fallbackYaw = (activePathClip == entryOrientationClip) ? entryOrientationYaw : 0f;
                    float fallbackPitch = (activePathClip == entryOrientationClip) ? entryOrientationPitch : 0f;
                    float[] yp = CustomPathClip.directionToYawPitch(rawDelta, fallbackYaw, fallbackPitch);
                    yaw = yp[0];
                    pitch = yp[1];
                } else {
                    // lookAt 为 null：优先使用 Dolly/Crane 自身固化的入口朝向，其次使用前序/轨道入口上下文，保持构图稳定。
                    if (activePathClip instanceof com.director.timeline.model.camera.path.DollyPathClip dolly && dolly.hasEntryOrientation()) {
                        yaw = dolly.getEntryYaw();
                        pitch = dolly.getEntryPitch();
                    } else if (activePathClip instanceof com.director.timeline.model.camera.path.CranePathClip crane && crane.hasEntryOrientation()) {
                        yaw = crane.getEntryYaw();
                        pitch = crane.getEntryPitch();
                    } else if (activePathClip == entryOrientationClip) {
                        yaw = entryOrientationYaw;
                        pitch = entryOrientationPitch;
                    } else {
                        CameraPathEnterContext rebound = resolvePathClipEnterContext(activePathClip);
                        if (rebound != null) {
                            entryOrientationClip = activePathClip;
                            entryOrientationYaw = rebound.yaw;
                            entryOrientationPitch = rebound.pitch;
                            yaw = rebound.yaw;
                            pitch = rebound.pitch;
                        } else if (allowRuntimeSeed && lastSample != null) {
                            yaw = lastSample.yaw();
                            pitch = lastSample.pitch();
                        } else if (!keyframes.isEmpty()) {
                            Optional<CameraSample> keyframeSample = pathManager.sample(timeSeconds);
                            if (keyframeSample.isPresent()) {
                                CameraSample kfSample = keyframeSample.get();
                                cachedKeyframeSample = kfSample;
                                yaw = kfSample.yaw();
                                pitch = kfSample.pitch();
                            } else {
                                yaw = 0f;
                                pitch = 0f;
                            }
                        } else {
                            yaw = 0f;
                            pitch = 0f;
                        }
                    }
                }

                // ⭐ 调试日志：确认 PathClip 采样成功
                if (LOGGER.isDebugEnabled()) {
                    if (pathSample.hasLookAt()) {
                        Vec3d lookAt = pathSample.getLookAt();
                        if (lookAt != null) {
                            LOGGER.debug(
                                    "[CameraTrackSampler] 使用 PathClip 采样: {} @ {}s, pos=({}, {}, {}), lookAt=({}, {}, {})",
                                    activePathClip.getClass().getSimpleName(), timeSeconds,
                                    String.format("%.2f", position.x), String.format("%.2f", position.y), String.format("%.2f", position.z),
                                    String.format("%.2f", lookAt.x), String.format("%.2f", lookAt.y), String.format("%.2f", lookAt.z));
                        }
                    } else {
                        LOGGER.debug(
                                "[CameraTrackSampler] 使用 PathClip 采样: {} @ {}s, pos=({}, {}, {}), lookAt=null (沿用上一帧)",
                                activePathClip.getClass().getSimpleName(), timeSeconds,
                                String.format("%.2f", position.x), String.format("%.2f", position.y), String.format("%.2f", position.z));
                    }
                }
            }
        } else {
            // 使用关键帧插值计算位置和朝向
            if (keyframes.isEmpty()) {
                lastActivePathClip = null;
                entryOrientationClip = null;
                var gapSample = sampleGap(timeSeconds);
                lastSample = gapSample.orElse(null);
                return gapSample;
            }
            Optional<CameraSample> keyframeSample = pathManager.sample(timeSeconds);
            if (keyframeSample.isEmpty()) {
                lastActivePathClip = null;
                lastSample = null;
                return Optional.empty();
            }
            CameraSample kfSample = keyframeSample.get();
            cachedKeyframeSample = kfSample;
            position = kfSample.position();
            yaw = kfSample.yaw();
            pitch = kfSample.pitch();
        }

        // FOV、Roll、DOF 等参数从关键帧获取（如果没有关键帧，使用默认值）
        float roll = 0f;
        float fov = (float) defaultFov.getAsDouble();
        float nearPlane = 0.1f;
        float farPlane = 1000f;
        boolean depthOfFieldEnabled = false;
        float focusDistance = 10f;
        float aperture = 2.8f;

        if (!keyframes.isEmpty()) {
            // ⭐ 优化：复用上面已经采样过的关键帧结果（如果有的话），
            //   避免对 pathManager.sample() 进行重复计算。
            //   仅当前面的分支没有调用过 pathManager.sample() 时才重新采样。
            CameraSample kfSampleForParams = cachedKeyframeSample;

            if (kfSampleForParams == null) {
                // 前面的分支没有采样过（例如 PathClip 有 lookAt 且有 lastSample 的情况）
                Optional<CameraSample> freshSample = pathManager.sample(timeSeconds);
                if (freshSample.isPresent()) {
                    kfSampleForParams = freshSample.get();
                }
            }

            if (kfSampleForParams != null) {
                roll = kfSampleForParams.roll();
                fov = kfSampleForParams.fov();
                nearPlane = kfSampleForParams.nearPlane();
                farPlane = kfSampleForParams.farPlane();
                depthOfFieldEnabled = kfSampleForParams.depthOfFieldEnabled();
                focusDistance = kfSampleForParams.focusDistance();
                aperture = kfSampleForParams.aperture();
            }
        }

        // Phase 2.12-A: 通用摄像机片段投影解耦（Dolly/Orbit/Crane/Follow 等任意运动类型均可启用真正交投影）
        com.director.timeline.model.camera.CameraProjectionMode projectionMode =
                com.director.timeline.model.camera.CameraProjectionMode.PERSPECTIVE;
        float orthoHalfHeight = 0.0f;
        if (activePathClip != null && activePathClip.isOrthographicProjection()) {
            projectionMode = com.director.timeline.model.camera.CameraProjectionMode.TRUE_ORTHO;
            orthoHalfHeight = activePathClip.getOrthoHalfHeight();
            depthOfFieldEnabled = false;
        }

        // 组合结果：位置/朝向来自 Path Clip（如果有），其他参数来自关键帧（或默认值）
        CameraSample result = new CameraSample(
                position,
                yaw,
                pitch,
                roll,
                fov,
                nearPlane,
                farPlane,
                depthOfFieldEnabled,
                focusDistance,
                aperture,
                projectionMode,
                orthoHalfHeight);

        // ⭐ 更新状态记录（用于下一帧检测"刚进入"事件）
        // ⭐ 重要：当离开 PathClip 时，需要重置 lastActivePathClip，确保下次进入时能触发 onEnter
        if (activePathClip == null && lastActivePathClip != null) {
            // 离开 PathClip，重置状态
            lastActivePathClip = null;
            entryOrientationClip = null;
            // 注意：保留 lastSample，因为可能立即进入另一个 PathClip
        } else {
            lastActivePathClip = activePathClip;
        }
        lastSample = applyActorFraming(activePathClip, result, timeSeconds);

        return Optional.of(lastSample);
    }

    /** Phase 2.12-A: 将任意摄像机片段的解耦投影模式与正交视野尺寸应用到采样快照。 */
    private static CameraSample applyClipProjection(CameraPathClip clip, CameraSample sample) {
        if (clip == null || sample == null || !clip.isOrthographicProjection()) {
            return sample;
        }
        float safeNear = com.director.client.camera.CameraProjectionMath.sanitizeNearPlane(sample.nearPlane());
        float safeFar = com.director.client.camera.CameraProjectionMath.sanitizeFarPlane(sample.farPlane(), safeNear);
        return new CameraSample(
                sample.position(),
                sample.yaw(),
                sample.pitch(),
                sample.roll(),
                sample.fov(),
                safeNear,
                safeFar,
                false,
                sample.focusDistance(),
                sample.aperture(),
                com.director.timeline.model.camera.CameraProjectionMode.TRUE_ORTHO,
                clip.getOrthoHalfHeight()
        );
    }

    /**
     * 解析进入 PathClip 时传给 onEnter() 的上下文。
     *
     * <p>使用片段起点处的摄像机状态（不含本片段自身的位移/旋转），
     * 确保 Dolly/Crane/Orbit 的起始点与关键帧或前序片段无缝衔接；
     * 直接 scrub 到片段中间时也不会把“当前 scrub 位置”误当成起点。
     */
    private CameraPathEnterContext resolvePathClipEnterContext(CameraPathClip enteringClip) {
        if (enteringClip == null) return null;
        var cached = entries.get(enteringClip);
        if (cached != null) {
            if (cached.source() == EntrySource.RUNTIME && !allowRuntimeSeed) {
                entries.remove(enteringClip);
            } else {
                return cached.context();
            }
        }
        if (!resolving.add(enteringClip)) return null;
        try {
            float entryTime = enteringClip.getStartTime();
            // Select the predecessor just before the cut, or the latest held predecessor across a gap.
            var previous = cameraTrack == null ? null
                    : cameraTrack.findActivePathClip(Math.nextDown(entryTime));
            float predecessorSampleTime = entryTime;
            if (previous == null && cameraTrack != null) {
                for (var clip : cameraTrack.getCameraPathClips()) {
                    if (clip == enteringClip || !clip.isEnabled() || clip.getEndTime() <= clip.getStartTime()) continue;
                    if (clip.getEndTime() <= entryTime
                            && (previous == null || clip.getEndTime() > previous.getEndTime())) {
                        previous = clip;
                    }
                }
                if (previous != null) {
                    predecessorSampleTime = previous.getEndTime();
                }
            }
            Optional<CameraSample> before = Optional.empty();
            EntrySource source = EntrySource.DETERMINISTIC;
            if (previous != null && previous != enteringClip
                    && previous.getStartTime() < entryTime) {
                before = samplePredecessorAt(predecessorSampleTime, previous);
                if (before.isPresent()) {
                    var prev = entries.get(previous);
                    // Predecessor that itself needed RUNTIME must not become a "deterministic" entry.
                    source = prev != null ? prev.source() : EntrySource.DETERMINISTIC;
                }
            }
            if (before.isEmpty() && !keyframes.isEmpty()) {
                before = pathManager.sample(entryTime);
                source = EntrySource.DETERMINISTIC;
            }
            CameraSample seed = before.orElse(null);
            if (seed == null) {
                if (entrySeed != null
                        && (entrySeedSource != EntrySource.RUNTIME || allowRuntimeSeed)) {
                    seed = entrySeed;
                    source = entrySeedSource == null ? EntrySource.DETERMINISTIC : entrySeedSource;
                } else if (allowRuntimeSeed) {
                    // Live sequential play may align relative PathClips to the current camera
                    // (including an explicit EMPTY sample). Never invent EMPTY when null.
                    var sample = CameraRuntime.getInstance().getCurrentSample();
                    if (sample == null) {
                        return null;
                    }
                    entrySeed = sample;
                    entrySeedSource = EntrySource.RUNTIME;
                    seed = entrySeed;
                    source = EntrySource.RUNTIME;
                } else {
                    return null;
                }
            }
            Vec3d focusTarget = enteringClip instanceof com.director.timeline.model.camera.path.DollyPathClip dolly
                    && dolly.getDirectionMode() == com.director.timeline.model.camera.path.DollyPathClip.DirectionMode.TOWARDS_TARGET
                    && dolly.hasLookAtTarget()
                    ? resolveTargetEyeAt(dolly, entryTime)
                    : null;
            var ctx = focusTarget != null && Double.isFinite(focusTarget.lengthSquared())
                    ? new CameraPathEnterContext(seed.position(), focusTarget)
                    : new CameraPathEnterContext(seed.position(), seed.yaw(), seed.pitch());
            entries.put(enteringClip, new EnterCache(ctx, source));
            return ctx;
        } finally { resolving.remove(enteringClip); }
    }

    /**
     * Resolves the world-space eye target for {@code clip} at {@code time}:
     * supports both single-actor targeting ({@link CameraPathClip#getLookAtActorId()})
     * and ActorGroup centroid targeting ({@link CameraPathClip#getLookAtGroupId()}).
     */
    private CameraSample sampleCustomClip(CustomPathClip custom, float timeSeconds,
                                          CameraKeyframe.SegmentPathType interpolation, boolean detached) {
        if (custom == null) return null;
        Vec3d actorTarget = resolveCustomActorTargetAt(custom, timeSeconds);
        CameraSample base = detached
                ? custom.sampleCameraDetached(timeSeconds, interpolation, actorTarget)
                : custom.sampleCamera(timeSeconds, interpolation, actorTarget);
        if (base == null) return null;
        if (custom.isFollowActorMovement() && actorTarget != null && timeSeconds != custom.getStartTime()) {
            Vec3d anchor = resolveTargetEyeAt(custom, custom.getStartTime());
            if (anchor != null && Double.isFinite(anchor.lengthSquared())) {
                Vec3d shiftedPos = base.position().add(actorTarget.subtract(anchor));
                float yOff = custom.getLookAtTargetHeightOffset();
                Vec3d aimTarget = Math.abs(yOff) > 1e-5f
                        ? new Vec3d(actorTarget.x, actorTarget.y + yOff, actorTarget.z)
                        : actorTarget;
                float[] yp = CustomPathClip.directionToYawPitch(aimTarget.subtract(shiftedPos), base.yaw(), base.pitch());
                base = new CameraSample(shiftedPos, yp[0], yp[1], base.roll(), base.fov(),
                        base.nearPlane(), base.farPlane(),
                        base.depthOfFieldEnabled(), base.focusDistance(), base.aperture());
            }
        }
        return applyClipProjection(custom, applyFovOverride(custom, base));
    }

    private Vec3d resolveCustomActorTargetAt(CustomPathClip custom, float time) {
        if (custom == null) return null;
        CustomPathClip.OrientationMode mode = custom.getOrientationMode();
        if (mode == CustomPathClip.OrientationMode.LOOK_AT_ACTOR
                || (mode == CustomPathClip.OrientationMode.KEYFRAMED && custom.hasLookAtTarget())) {
            return resolveTargetEyeAt(custom, time);
        }
        return null;
    }

    private Vec3d resolveTargetEyeAt(CameraPathClip clip, float time) {
        if (clip.getLookAtGroupId() != null) {
            var groupOpt = com.director.actor.ActorRegistryManager.getInstance().getGroup(clip.getLookAtGroupId());
            if (groupOpt.isEmpty()) return null;
            double sx = 0, sy = 0, sz = 0;
            int count = 0;
            for (UUID memberId : groupOpt.get().getActorIds()) {
                Vec3d p = actorEyeAt.apply(memberId, time);
                if (p != null && Double.isFinite(p.lengthSquared())) {
                    sx += p.x;
                    sy += p.y;
                    sz += p.z;
                    count++;
                }
            }
            return count > 0 ? new Vec3d(sx / count, sy / count, sz / count) : null;
        }
        if (clip.getLookAtActorId() != null) {
            return actorEyeAt.apply(clip.getLookAtActorId(), time);
        }
        return null;
    }

    private static CameraSample applyFovOverride(CameraPathClip clip, CameraSample sample) {
        if (clip == null || sample == null) return sample;
        Float fovOverride = clip.getFovOverride();
        float fov = (fovOverride != null && Float.isFinite(fovOverride)) ? fovOverride : sample.fov();
        float roll = clip.isKeepLevelHorizon() ? 0f : sample.roll();
        if (fov == sample.fov() && roll == sample.roll()) return sample;
        return new CameraSample(sample.position(), sample.yaw(), sample.pitch(), roll,
                fov, sample.nearPlane(), sample.farPlane(),
                sample.depthOfFieldEnabled(), sample.focusDistance(), sample.aperture(),
                sample.projectionMode(), sample.orthoHalfHeight());
    }

    private CameraSample applyActorFraming(CameraPathClip clip, CameraSample sample, float time) {
        sample = applyFovOverride(clip, sample);
        if (clip == null || clip instanceof com.director.timeline.model.camera.path.FollowPathClip
                || !clip.hasLookAtTarget()) return sample;
        var eye = resolveTargetEyeAt(clip, time);
        if (eye == null || !Double.isFinite(eye.lengthSquared())) return sample;
        var position = sample.position();
        if (clip instanceof com.director.timeline.model.camera.path.OrbitPathClip orbit && orbit.centerOnActor) {
            position = position.subtract(orbit.getCenter()).add(eye);
        } else if (clip.isFollowActorMovement() && time != clip.getStartTime()) {
            var anchor = resolveTargetEyeAt(clip, clip.getStartTime());
            if (anchor != null && Double.isFinite(anchor.lengthSquared())) {
                position = position.add(eye.subtract(anchor));
            }
        }
        var delta = eye.subtract(position);
        double lengthSquared = delta.lengthSquared();
        float yaw = sample.yaw();
        float pitch = sample.pitch();
        if (Double.isFinite(lengthSquared) && lengthSquared >= 1e-10) {
            double horizontal = Math.hypot(delta.x, delta.z);
            if (horizontal >= 1e-5) {
                yaw = (float) Math.toDegrees(Math.atan2(-delta.x, delta.z));
                pitch = (float) Math.toDegrees(Math.atan2(-delta.y, horizontal));
            } else {
                yaw = sample.yaw();
                pitch = Math.copySign(89.5f, (float) -delta.y);
            }
        }
        return new CameraSample(position, yaw, pitch, sample.roll(), sample.fov(), sample.nearPlane(),
                sample.farPlane(), sample.depthOfFieldEnabled(), sample.focusDistance(), sample.aperture(),
                sample.projectionMode(), sample.orthoHalfHeight());
    }

    /** Holds the preceding shot only in gaps bounded by two enabled clips. */
    private Optional<CameraSample> sampleGap(float timeSeconds) {
        if (cameraTrack == null || !Float.isFinite(timeSeconds)) return Optional.empty();
        CameraPathClip previous = null;
        boolean hasFollowingClip = false;
        for (var clip : cameraTrack.getCameraPathClips()) {
            if (!clip.isEnabled() || clip.getEndTime() <= clip.getStartTime()) continue;
            if (clip.getStartTime() > timeSeconds) {
                hasFollowingClip = true;
            } else if (clip.getEndTime() <= timeSeconds
                    && (previous == null || clip.getEndTime() > previous.getEndTime())) {
                previous = clip;
            }
        }
        if (!hasFollowingClip || previous == null) return Optional.empty();
        var heldClip = previous;
        float endpoint = heldClip.getEndTime();
        return samplePredecessorAt(endpoint, heldClip);
    }

    /**
     * 按时间线递归初始化前序片段，并采样其边界值。
     */
    private Optional<CameraSample> samplePredecessorAt(float timeSeconds, CameraPathClip predecessor) {
        CameraPathClip activePathClip = predecessor == null ? null : predecessor.copy();
        if (predecessor instanceof com.director.timeline.model.camera.path.DollyPathClip original
                && activePathClip instanceof com.director.timeline.model.camera.path.DollyPathClip copy) {
            copy.setAlignStartToCurrentPosition(original.isAlignStartToCurrentPosition());
        }
        if (predecessor instanceof com.director.timeline.model.camera.path.CranePathClip original
                && activePathClip instanceof com.director.timeline.model.camera.path.CranePathClip copy) {
            copy.setAlignStartToCurrentPosition(original.isAlignStartToCurrentPosition());
        }

        if (activePathClip == null) {
            if (keyframes.isEmpty()) {
                return Optional.empty();
            }
            return pathManager.sample(timeSeconds);
        }

        if (activePathClip instanceof CustomPathClip customPathClip) {
            CameraSample customSample = sampleCustomClip(customPathClip, timeSeconds, trackInterpolation(), false);
            if (customSample != null) {
                return Optional.of(customSample);
            }
            return pathManager.sample(timeSeconds);
        }

        if (activePathClip instanceof RecordedPathClip recorded)
            return Optional.of(applyClipProjection(predecessor,
                    applyActorFraming(predecessor, recorded.sampleCamera(timeSeconds), timeSeconds)));
        if (activePathClip instanceof com.director.timeline.model.camera.path.OrthoPathClip orthoClip) {
            var orthoState = orthoClip.sampleState(timeSeconds);
            return Optional.of(new CameraSample(
                    orthoState.cameraPosition(), orthoState.yaw(), orthoState.pitch(), 0.0f,
                    orthoClip.effectiveFov(), orthoState.nearPlane(), orthoState.farPlane(),
                    false, 10.0f, 2.8f, orthoClip.getProjectionMode(), orthoState.orthoHalfHeight()));
        }
        var context = resolvePathClipEnterContext(predecessor);
        if(context==null && !allowRuntimeSeed && !hasExplicitEntry(activePathClip)) return Optional.empty();
        if (context != null) activePathClip.onEnter(context);
        CameraPathSample pathSample = activePathClip.sample(timeSeconds);
        if (pathSample == null) {
            return pathManager.sample(timeSeconds);
        }

        Vec3d position = pathSample.getPosition();
        float yaw;
        float pitch;

        if (pathSample.hasLookAt()) {
            Vec3d rawDelta = pathSample.getLookAt().subtract(position);
            float fbYaw = context != null ? context.yaw : 0f;
            float fbPitch = context != null ? context.pitch : 0f;
            float[] yp = CustomPathClip.directionToYawPitch(rawDelta, fbYaw, fbPitch);
            yaw = yp[0];
            pitch = yp[1];
        } else if (activePathClip instanceof com.director.timeline.model.camera.path.DollyPathClip dolly && dolly.hasEntryOrientation()) {
            yaw = dolly.getEntryYaw();
            pitch = dolly.getEntryPitch();
        } else if (activePathClip instanceof com.director.timeline.model.camera.path.CranePathClip crane && crane.hasEntryOrientation()) {
            yaw = crane.getEntryYaw();
            pitch = crane.getEntryPitch();
        } else if (context != null) {
            yaw = context.yaw; pitch = context.pitch;
        } else if (!keyframes.isEmpty()) {
            Optional<CameraSample> keyframeSample = pathManager.sample(timeSeconds);
            if (keyframeSample.isPresent()) {
                CameraSample kfSample = keyframeSample.get();
                yaw = kfSample.yaw();
                pitch = kfSample.pitch();
            } else {
                yaw = 0f;
                pitch = 0f;
            }
        } else {
            yaw = 0f;
            pitch = 0f;
        }

        return Optional.of(applyClipProjection(predecessor,
                applyActorFraming(predecessor, buildCameraSampleFromPath(position, yaw, pitch, timeSeconds), timeSeconds)));
    }

    private CameraSample buildCameraSampleFromPath(Vec3d position, float yaw, float pitch, float timeSeconds) {
        float roll = 0f;
        float fov = (float) defaultFov.getAsDouble();
        float nearPlane = 0.1f;
        float farPlane = 1000f;
        boolean depthOfFieldEnabled = false;
        float focusDistance = 10f;
        float aperture = 2.8f;

        if (!keyframes.isEmpty()) {
            Optional<CameraSample> keyframeSample = pathManager.sample(timeSeconds);
            if (keyframeSample.isPresent()) {
                CameraSample kfSample = keyframeSample.get();
                roll = kfSample.roll();
                fov = kfSample.fov();
                nearPlane = kfSample.nearPlane();
                farPlane = kfSample.farPlane();
                depthOfFieldEnabled = kfSample.depthOfFieldEnabled();
                focusDistance = kfSample.focusDistance();
                aperture = kfSample.aperture();
            }
        }

        return new CameraSample(
                position,
                yaw,
                pitch,
                roll,
                fov,
                nearPlane,
                farPlane,
                depthOfFieldEnabled,
                focusDistance,
                aperture);
    }
}
