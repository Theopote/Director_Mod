package com.director.timeline.persistence;

import com.director.persistence.WorldJsonFile;
import com.director.persistence.ActorLibrarySaveGuard;
import com.director.core.animation.ClipAnimationConfig;
import com.director.core.container.AnimationMode;
import com.director.core.animation.sequence.SequenceMode;
import com.director.core.animation.sequence.SequenceParameters;
import com.director.core.animation.sequence.evaluator.FillType;
import com.director.core.animation.sequence.evaluator.FlowType;
import com.director.core.animation.sequence.evaluator.OriginType;
import com.director.timeline.audio.TimelineAudioLoadHook;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineMarker;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineInterpolation;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.model.audio.AudioClipKeyframe;
import com.director.timeline.model.audio.AudioEvent;
import com.director.timeline.model.audio.AudioTrack;
import com.director.timeline.model.audio.AudioTimelineClip;
import com.director.timeline.model.camera.CameraKeyframe;
import com.director.timeline.model.camera.CameraViewportProfile;
import com.director.timeline.model.camera.path.CranePathClip;
import com.director.timeline.model.camera.path.CustomPathClip;
import com.director.timeline.model.camera.path.OrbitPathClip;
import com.director.timeline.model.clip.ClipKeyframe;
import com.director.timeline.model.entity.EntityClip;
import com.director.timeline.model.entity.EntityClipType;
import com.director.timeline.model.season.SeasonKeyframe;
import com.director.timeline.model.time.TimeKeyframe;
import com.director.timeline.model.weather.WeatherKeyframe;
import com.director.timeline.model.VisibilityKeyframe;
import com.director.util.ParseUtils;
import com.director.util.WorldIdentifier;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import org.jetbrains.annotations.NotNull;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Instant;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * TimelineModel 持久化管理器：将时间线工程序列化到当前世界
 * {@code saves/<world>/director/timeline_model.json}。
 *
 * <p><b>权威数据源</b>：内存中的 {@link TimelineModel}（及可选 {@link TimelineViewportState}）；
 * 磁盘文件仅作会话间快照。</p>
 *
 * <p><b>当前行为</b>：{@link #toDTO}/{@link #fromDTO} 做 Gson 往返；
 * {@link #saveToFile}/{@link #loadFromFile} 按世界目录读写；加载后调用
 * {@code LightLifecycle.cleanLoadedProject} 清理灯光一致性。</p>
 *
 * <p>时间线 DTO 带有 schema 版本；加载器按版本顺序迁移旧工程，并拒绝未知的未来版本。</p>
 *
 * @author Director Team
 * @version 1.0
 */
public class TimelineModelPersistence {
    public static final int CURRENT_SCHEMA_VERSION = 2;
    private static final ActorLibrarySaveGuard SAVE_GUARD = new ActorLibrarySaveGuard();
    private static final Logger LOGGER = LoggerFactory.getLogger(TimelineModelPersistence.class);
    private static final Gson GSON = new GsonBuilder()
            .registerTypeAdapterFactory(new AutomationKeyframeDtoTypeAdapterFactory())
            .create();

    /** 使用类型感知序列化器将 TimelineDTO 序列化为紧凑 JSON（Schema 保持 v2）。 */
    public static String toCompactJson(TimelineDTO dto) {
        return GSON.toJson(dto);
    }

    /** 使用与保存端一致的 Gson 实例反序列化 TimelineDTO（完全兼容旧格式化/完整字段 JSON）。 */
    public static TimelineDTO fromJson(String json) {
        return GSON.fromJson(json, TimelineDTO.class);
    }
    
    private static final Set<String> RESERVED_SEQUENCE_KEYS = Set.of(
        "layerStep", "floodSeedMode", "concurrencyMode", "batchSize", "batchInterval",
        "timeMappingStrategy", "perBlockDuration", "globalDelay",
        "flowType",
        "fillType",
        "originType",
        "planeYaw",
        "planePitch",
        "customX",
        "customY",
        "customZ",
        "priorityWeight",
        "reverse",
        "alternating",
        "extraParams"
    );
    
    /**
     * 获取当前世界的时间线文件路径
     */
    private static Path getTimelineFile() {
        Path worldDir = getWorldDirectorDir();
        if (worldDir != null) {
            // ✅ 最佳实践：把工程文件写进世界存档目录，天然“仅绑定当前存档”
            return worldDir.resolve("timeline_model.json");
        }
        return null;
    }

    /**
     * 获取当前世界的 Director 工作目录（saves/<world>/director），不存在则返回 null。
     */
    private static Path getWorldDirectorDir() {
        try {
            Path savePath = WorldIdentifier.getWorldSavePath();
            if (savePath != null) {
                return savePath.resolve("director");
            }
        } catch (RuntimeException e) {
            LOGGER.debug("[TimelineModelPersistence] Cannot resolve world save path: {}", e.getMessage());
        }
        return null;
    }
    
    /**
     * 时间线数据传输对象
     */
    public static class TimelineDTO {
        /** Zero identifies timeline files written before schema versioning. */
        public int schemaVersion;
        public List<TrackDTO> tracks = new ArrayList<>();
        public List<com.director.core.voxel.VoxelAsset> voxelAssets = new ArrayList<>();
        public List<com.director.lighting.PointLight> pointLights = new ArrayList<>();
        public java.util.Map<String,com.director.lighting.LightGroup> lightGroups = new java.util.LinkedHashMap<>();
        public int lightingVersion;
        public float pixelsPerSecond = 80.0f;
        public float scrollX = 0f;
        public boolean snapEnabled = true;
        public float snapInterval = 0.1f;
        public boolean snapToGrid = true;
        public boolean snapToClipEdges = true;
        public boolean snapToKeyframes = true;
        public float snapPixelThreshold = 8.0f;
        public float frameRate = 30.0f;
        public int timeUnit = 0;
        public boolean loopEnabled = false;
        public float playbackSpeed = 1.0f;
        public Float duration = null;
        public Float currentTime = null;
        public Float inPoint = null;
        public Float outPoint = null;
        public String activeCameraTrackId;
        public List<MarkerDTO> markers = new ArrayList<>();
        public long timestamp;
        public String worldFingerprint;
    }

    public static class MarkerDTO {
        public String id;
        public String name;
        public float time;
        public int color = 0xFFBBBBBB;
        public String note;
    }
    
    /**
     * 轨道数据传输对象
     */
    public static class TrackDTO {
        public String id;
        public String name;
        public String typeName;  // TrackType 的名称
        public List<ClipDTO> clips = new ArrayList<>();
        public List<AutomationKeyframeDTO> automationKeyframes = new ArrayList<>();
        /** 摄像机路径片段列表 */
        public List<PathClipDTO> pathClips = new ArrayList<>();
        public CameraViewportDTO cameraViewport;
        public String cameraDefaultInterpolation;
        public List<Float> cameraCutTimes;
        public boolean locked = false;
        public boolean visible = true;
        public int zOrder = 0;
        public boolean muted = false;
        public boolean solo = false;
        /** 音频轨道混音音量（0.0~1.0）；旧存档缺失时为 null，加载默认 1.0f。 */
        public Float audioTrackVolume;
        public String boundContainerName;
        public String clipId;
        public String sourceClipId;
        public String boundContainerId;
        /** 演员轨道 payload（type=ACTOR 时有效） */
        public ActorTrackDTO actorTrackPayload;
    }

    public static final class CameraViewportDTO {
        public Boolean autoClamp;
        public String displayName;
        public String aspectMode;
        public Integer customAspectW;
        public Integer customAspectH;
        public Integer previewWidth;
        public Integer previewHeight;
        public String previewScalePolicy;
        public Boolean showLetterboxMask;
        public Float letterboxAlpha;
        public Boolean showCenterCross;
        public Boolean showRuleOfThirds;
        public Boolean showSafeAreas;
        public Float actionSafe;
        public Float titleSafe;

        static CameraViewportDTO from(CameraViewportProfile profile) {
            var dto = new CameraViewportDTO();
            dto.autoClamp = profile.isAutoClamp();
            dto.displayName = profile.getDisplayName();
            dto.aspectMode = profile.getAspectMode().name();
            dto.customAspectW = profile.getCustomAspectW();
            dto.customAspectH = profile.getCustomAspectH();
            dto.previewWidth = profile.getPreviewWidth();
            dto.previewHeight = profile.getPreviewHeight();
            dto.previewScalePolicy = profile.getPreviewScalePolicy().name();
            dto.showLetterboxMask = profile.isShowLetterboxMask();
            dto.letterboxAlpha = profile.getLetterboxAlpha();
            dto.showCenterCross = profile.isShowCenterCross();
            dto.showRuleOfThirds = profile.isShowRuleOfThirds();
            dto.showSafeAreas = profile.isShowSafeAreas();
            dto.actionSafe = profile.getActionSafe();
            dto.titleSafe = profile.getTitleSafe();
            return dto;
        }

        void applyTo(CameraViewportProfile profile) {
            profile.setAutoClamp(false);
            if (displayName != null) profile.setDisplayName(displayName);
            if (aspectMode != null) ParseUtils.setEnumIfValid(aspectMode, CameraViewportProfile.AspectRatioMode.class,
                    "AspectMode", profile::setAspectMode);
            if (customAspectW != null) profile.setCustomAspectW(customAspectW);
            if (customAspectH != null) profile.setCustomAspectH(customAspectH);
            if (previewWidth != null) profile.setPreviewWidth(previewWidth);
            if (previewHeight != null) profile.setPreviewHeight(previewHeight);
            if (previewScalePolicy != null) ParseUtils.setEnumIfValid(previewScalePolicy, CameraViewportProfile.PreviewScalePolicy.class,
                    "PreviewScalePolicy", profile::setPreviewScalePolicy);
            if (showLetterboxMask != null) profile.setShowLetterboxMask(showLetterboxMask);
            if (letterboxAlpha != null && Float.isFinite(letterboxAlpha)) profile.setLetterboxAlpha(letterboxAlpha);
            if (showCenterCross != null) profile.setShowCenterCross(showCenterCross);
            if (showRuleOfThirds != null) profile.setShowRuleOfThirds(showRuleOfThirds);
            if (showSafeAreas != null) profile.setShowSafeAreas(showSafeAreas);
            if (actionSafe != null && Float.isFinite(actionSafe)) profile.setActionSafe(actionSafe);
            if (titleSafe != null && Float.isFinite(titleSafe)) profile.setTitleSafe(titleSafe);
            profile.setAutoClamp(autoClamp == null || autoClamp);
        }
    }

    /**
     * 演员轨道 DTO
     */
    public static final class ActorTrackDTO {
        public String actorRefId;       // ActorRef UUID
        public String displayName;
        public EntityBindingDTO binding;
        public boolean enabled = true;
        public int colorRgba = com.director.timeline.model.entity.ActorTrack.DEFAULT_CLIP_COLOR_ABGR;
        public boolean surfaceFollow = false;
        public List<EntityClipDTO> clips = new ArrayList<>();
    }

    /**
     * 演员绑定 DTO
     */
    public static final class EntityBindingDTO {
        public String mode;             // EntityBinding.Mode.name()
        public String targetEntityUuid;
        public String targetPlayerName;
        public String entityTypeId = "minecraft:villager";
        public boolean persistent = true;
    }

    /**
     * EntityClip DTO（覆盖所有 7 种 clip 类型的全部字段）
     */
    public static final class EntityClipDTO {
        public Float sourceOffset;
        public Float sourceLength;
        // ===== 公共字段 =====
        public String id;               // UUID
        public String clipType;         // EntityClipType.name()
        public String name;
        public float startTime;
        public float endTime;
        public boolean muted = false;
        public float weight = 1.0f;
        public String groupBatchId;     // Optional UUID linking group-generated sub-clips

        // 关键帧（EntityClipKeyframe）
        public List<EntityClipKeyframeDTO> keyframes = new ArrayList<>();

        // ===== EntitySpawnClip =====
        public Float spawnX, spawnY, spawnZ;
        public Float yawDeg, pitchDeg;
        public String spawnBoneAnimationId;
        public EntityClipDTO spawnBoneAnimation;
        public Boolean spawnBoneAnimationMuted;
        public EntityClipDTO spawnPreset;
        public EntityClipDTO spawnSecondaryPreset;
        public List<EntityClipDTO> spawnIntervals;
        // Raw optional values isolate malformed blend fields from the rest of the clip DTO.
        public com.google.gson.JsonElement poseBlendMode,poseBlendWeight,poseBlendChannels,poseBlendAllBones,
                poseBlendBones,poseBlendFadeIn,poseBlendFadeOut;
        public void setPoseBlend(com.director.actor.rig.skeleton.PoseBlendSettings settings) {
            poseBlendMode=new com.google.gson.JsonPrimitive(settings.mode().name());
            poseBlendWeight=new com.google.gson.JsonPrimitive(settings.weight());
            poseBlendChannels=new com.google.gson.JsonPrimitive(settings.channels());
            poseBlendAllBones=new com.google.gson.JsonPrimitive(settings.allBones());
            var bones=new com.google.gson.JsonArray();settings.boneIds().stream().sorted().forEach(bones::add);poseBlendBones=bones;
            poseBlendFadeIn=new com.google.gson.JsonPrimitive(settings.fadeIn());
            poseBlendFadeOut=new com.google.gson.JsonPrimitive(settings.fadeOut());
        }
        private ActorPoseBlendRecovery.Result readPoseBlend() {
            var data=new com.google.gson.JsonObject();
            if(poseBlendMode!=null)data.add("poseBlendMode",poseBlendMode);
            if(poseBlendWeight!=null)data.add("poseBlendWeight",poseBlendWeight);
            if(poseBlendChannels!=null)data.add("poseBlendChannels",poseBlendChannels);
            if(poseBlendAllBones!=null)data.add("poseBlendAllBones",poseBlendAllBones);
            if(poseBlendBones!=null)data.add("poseBlendBones",poseBlendBones);
            if(poseBlendFadeIn!=null)data.add("poseBlendFadeIn",poseBlendFadeIn);
            if(poseBlendFadeOut!=null)data.add("poseBlendFadeOut",poseBlendFadeOut);
            return ActorPoseBlendRecovery.read(data);
        }
        public void restorePoseBlend(EntityClip clip) {
            var restored=readPoseBlend();
            if(clip instanceof com.director.timeline.model.entity.EntitySpawnClip spawn) spawn.setBlendSettings(restored.settings());
            else if(clip instanceof com.director.timeline.model.entity.EntityAnimationClip animation) animation.setBlendSettings(restored.settings());
            clip.setLoadWarnings(restored.issues());
            if(!restored.issues().isEmpty()) LOGGER.warn("[TimelineModelPersistence] 已恢复片段 {} 的骨骼混合参数：{}",name,String.join("；",restored.issues()));
        }
        public Float spawnRoll, spawnScaleX, spawnScaleY, spawnScaleZ;
        public Boolean visibleOnSpawn;

        // ===== EntityTransformClip =====
        public String transformInterpolation;
        public Vec3DTO fromPos, toPos;
        public com.director.timeline.model.entity.EntityTransformClip.CrowdPosition crowdPosition;
        public com.director.timeline.model.entity.EntityTransformClip.EnsemblePosition ensemblePosition;
        public Vec3DTO fromRot, toRot;
        public Vec3DTO fromScale, toScale;
        public String pathId;
        public Boolean followPath;

        // ===== EntityLookAtClip =====
        public String lookAtMode;       // EntityLookAtClip.TargetMode.name()
        public Vec3DTO lookAtWorldPoint;
        public String lookAtTargetEntityUuid;
        public Float lookAtStrength;
        public Float lookAtFadeIn;
        public Float lookAtFadeOut;
        public com.director.actor.runtime.ActorGazeSettings gazeSettings;

        // ===== EntityAnimationClip =====
        public String animationSource;  // AnimationSource.name()
        public String animationId;
        public Boolean animationLoop;
        public Float animationSpeed;
        public com.director.timeline.model.entity.EntityAnimationClip.CrowdSetup crowdSetup;
        public List<AnimationEventDTO> animationEvents;

        // ===== EntityStateClip =====
        public Boolean sneaking, sprinting, glowing, invulnerable;
        public Float stateVisibility;

        // ===== EntityDialogueClip =====
        public com.director.dialogue.DialogueConfig dialogueConfig;

        // ===== EntityActionClip =====
        public String actionType;       // EntityActionClip.ActionType.name()
        public Map<String, Object> actionParams = new HashMap<>();
        public Boolean triggerOnce;

        // ===== EntityDespawnClip =====
        public String despawnMode;      // EntityDespawnClip.DespawnMode.name()

        // ===== ActorActionClip =====
        public String actorActionType;  // ActorActionType.name()
        public Float actorActionIntensity;
        public Boolean actorActionLoop;

        // ===== ActorPoseClip =====
        public Boolean poseOverrideBody;
        public Boolean poseOverrideHead;
        public Boolean poseOverrideArms;
        public Boolean poseOverrideLegs;
        public Float poseBodyPitch, poseBodyYaw, poseBodyRoll;
        public Float poseHeadPitch, poseHeadYaw;
        public Float poseLeftArmPitch, poseRightArmPitch;
        public Float poseLeftArmYaw, poseLeftArmRoll;
        public Float poseRightArmYaw, poseRightArmRoll;
        public Float poseLeftLegPitch, poseRightLegPitch;

        // ===== ActorRouteClip =====
        public List<Vec3DTO> routeWaypoints = new ArrayList<>();
        public String routeInterpolationMode;
        public Boolean routeClosed;
        public String routeLoopMode;
        public Boolean routeSmoothTravel;
        public Float routeEntryYaw,routeEntryTurnSeconds;
        public Float routeEndpointTurnDuration;
        public String routeSourcePathId;
        public Float routeSpeed;
        public Boolean routeAlignRotation;
        public Float routeJumpStart;
        public Float routeJumpDuration;
        public Float routeJumpHeight;

        // ===== ActorRelationClip =====
        public String relationTargetActorId;
        public String relationType;
        public Float relationDistance;
        public Float relationAngle;
        public Float relationAngularSpeed;
        public Float relationHeightOffset;
        public Boolean relationMaintainLookAt;
        public Float relationFacingOffset;
        public String relationLookAtPart;
    }

    /**
     * EntityClipKeyframe DTO
     */
    public static final class EntityClipKeyframeDTO {
        public int channels;
        public String id;               // UUID
        public float time;
        public String interpolation;    // TimelineInterpolation.name()
        public Vec3DTO position;
        public Vec3DTO rotation;
        public Vec3DTO scale;
        public String actionType;       // EntityKeyframe.ActionType.name()
        public Float actionSpeed;
        public Boolean actionLoop;
        public Float visibility;
        public Boolean active;
        public String displayName;
        public Boolean showNameTag;
        public String entityType;       // EntityKeyframe.EntityType.name()
        public String segmentMotionMode; // EntityClipKeyframe.SegmentMotionMode.name()
        public List<Vec3DTO> navigatedWaypoints;
        public Boolean navigatedHasClimb;
    }

    /** Serializable event shape; domain callbacks and future runtime state never enter project JSON. */
    public static final class AnimationEventDTO {
        public Float normalizedTime;
        public String timing;
        public EntityActionEventDTO action;

        static AnimationEventDTO from(com.director.timeline.model.entity.AnimationEvent event) {
            var dto = new AnimationEventDTO();
            dto.normalizedTime = event.getNormalizedTime();
            dto.timing = event.getTiming().name();
            dto.action = EntityActionEventDTO.from(event.getAction());
            return dto;
        }

        com.director.timeline.model.entity.AnimationEvent toDomain() {
            if (normalizedTime == null || !Float.isFinite(normalizedTime) || normalizedTime < 0 || normalizedTime > 1)
                throw new IllegalArgumentException("动画事件时间必须位于 0–1");
            if (action == null) throw new IllegalArgumentException("动画事件缺少动作");
            var mode = timing == null || timing.isBlank()
                    ? com.director.timeline.model.entity.AnimationEvent.Timing.CLIP
                    : com.director.timeline.model.entity.AnimationEvent.Timing.valueOf(timing);
            return new com.director.timeline.model.entity.AnimationEvent(normalizedTime, action.toDomain(), mode);
        }
    }

    public static final class EntityActionEventDTO {
        public String type;
        public Map<String, Object> params = new HashMap<>();

        static EntityActionEventDTO from(com.director.timeline.playback.entity.EntityActionEvent event) {
            var dto = new EntityActionEventDTO();
            dto.type = event.type().name();
            dto.params = com.director.actor.prop.PropEventParameters.copy(event.params(), false);
            return dto;
        }

        com.director.timeline.playback.entity.EntityActionEvent toDomain() {
            if (type == null || type.isBlank()) throw new IllegalArgumentException("动画事件缺少动作类型");
            var actionType = com.director.timeline.model.entity.EntityActionClip.ActionType.valueOf(type);
            var values = params == null ? Map.<String, Object>of() : params;
            return new com.director.timeline.playback.entity.EntityActionEvent(actionType,
                    com.director.actor.prop.PropEventParameters.copy(values, false));
        }
    }
    
    /**
     * 片段数据传输对象
     */
    public static class ClipDTO {
        public com.director.core.voxel.VoxelGrid voxelGrid;
        public Boolean voxelHidden;
        public java.util.UUID voxelSource;
        public com.director.core.voxel.VoxelGraphic voxel;
        public com.director.core.voxel.VoxelEffects voxelEffects;
        public String lightId;
        public com.director.lighting.LightTurnOn lightTurnOn;
        public com.director.lighting.LightEffect lightEffect;
        public float lightFadeIn;
        public float lightFadeOut;
        public com.director.atmosphere.ParticleEmitterConfig particleEmitter;
        public String label;
        public float startTime;
        public float endTime;
        public int color;
        /** ClipKeyframe 对象（支持插值/选择/属性面板/UndoRedo） */
        public List<ClipKeyframeDTO> clipKeyframes = new ArrayList<>();
        /** 可见性关键帧（淡入淡出/隐藏显示等） */
        public List<VisibilityKeyframeDTO> visibilityKeyframes = new ArrayList<>();
        public String animationMode;
        public String animationScope;
        public String animationPhase;
        public boolean occlusionTransparencyEnabled = true;
        public float postAnimationFadeStart = 0;
        public boolean postAnimationFadeEnabled = false;
        public float postAnimationFadeEnd = 2;
        public List<com.director.core.animation.effect.EffectInstance> animationEffects = new ArrayList<>();
        public com.director.core.animation.WholeContainerAnimationConfig wholeContainerAnimation;
        public float animationDuration = 2.0f;
        public float animationDelay = 0.0f;
        public String animationEasing = "Linear";
        public Map<String, Object> animationParams = new HashMap<>();
        // 序列策略配置
        public String sequenceMode; // SequenceMode.name() (只支持 EVALUATOR_BASED)
        // 新排序系统参数（通过 sequenceParams 存储）
        public Map<String, Object> sequenceParams = new HashMap<>();
        public String clipId;
        public String sourceClipId;
        public String boundContainerId;
        public String boundContainerName;
        public boolean autoFadePreviousClips = true;
        public float autoFadeOpacity = 0.35f;
        public boolean autoFadeOnlyOccluding = false;
    }

    /**
     * 三维向量 DTO（避免直接序列化 JOML Vector3f）
     */
    public static final class Vec3DTO {
        public float x;
        public float y;
        public float z;

        public Vec3DTO(float x, float y, float z) {
            this.x = x;
            this.y = y;
            this.z = z;
        }

        public static Vec3DTO from(org.joml.Vector3f v) {
            if (v == null) return null;
            return new Vec3DTO(v.x, v.y, v.z);
        }
        
        public static Vec3DTO fromVec3d(net.minecraft.util.math.Vec3d v) {
            if (v == null) return null;
            return new Vec3DTO((float) v.x, (float) v.y, (float) v.z);
        }
        
        public net.minecraft.util.math.Vec3d toVec3d() {
            return new net.minecraft.util.math.Vec3d(x, y, z);
        }

        public org.joml.Vector3f toVector3f() {
            return new org.joml.Vector3f(x, y, z);
        }
    }
    
    /**
     * 摄像机路径片段 DTO
     */
    public record CameraTargetDTO(double x, double y, double z, double eyeX, double eyeY, double eyeZ, float yaw) {}

    public static final class PathClipDTO {
        public String customSpeedMode;
        public String customOrientationMode;
        public String customHorizonMode;
        public Float customPathLookAhead;
        public Vec3DTO customLookAtPosition;
        public Float customLookAtTargetHeightOffset;
        public String recordedData;
        public Float recordedIn, recordedOut, stabilization;
        public boolean reverseTake, fixedTakeFov;
        public String followEntity, aimActorId, offsetEasing, positionBone, aimBone;
        public Float followSmoothing;
        public java.util.Map<Float, CameraTargetDTO> motion;
        public String anchor, aim, orbitDrive;
        public Boolean localOffset, centerOnActor;
        public Vec3DTO offset, fallback;
        public java.util.Map<Float, Vec3DTO> offsetKeys;
        public Float turns, degreesPerSecond, endRadius;
        public String lookAtActorId;
        public String lookAtGroupId;
        public boolean followActorMovement;
        public Float fovOverride;
        public String motionEasing;
        public Boolean keepLevelHorizon;
        public Float entryYaw;
        public Float entryPitch;
        public String type; // CameraPathType.name() (ORBIT, DOLLY, CRANE, etc.)
        public String name;
        public float startTime;
        public float endTime;
        public boolean enabled = true;
        
        // OrbitPathClip 参数
        public Vec3DTO center;
        public Vec3DTO lookAt;
        public Float radius;
        public String radiusMode; // RadiusMode.name()
        public String heightMode; // HeightMode.name()
        public Float height;
        public Float cachedHeight;
        public Float startAngle;
        public Float endAngle;
        public String startAngleMode; // StartAngleMode.name()
        public Boolean clockwise;
        
        // DollyPathClip 参数
        public Float distance;
        public String directionMode; // DirectionMode.name()
        public Vec3DTO fixedDirection;
        public Boolean alignStartToCurrentPosition;
        public Vec3DTO startPosition;
        public Vec3DTO dollyDirection;
        
        // CranePathClip 参数
        public Float heightDelta;
        public Vec3DTO craneStartPosition;

        // OrthoPathClip 参数 (Phase 3.0)
        public String orthoProjectionMode;
        public String orthoViewPreset;
        public Vec3DTO orthoTargetCenter;
        public Float orthoYaw;
        public Float orthoPitch;
        public Float orthoHalfHeight;
        public Float orthoEndHalfHeight;
        public Float orthoFramingPadding;
        public Float orthoTelephotoFov;
        public Float orthoPullbackDistance;
        public Float orthoSectionNearOffset;
        public Boolean orthoWaterFillEnabled;
        public Float orthoWaterFillOpacity;
        public Boolean hideClouds;
        public Boolean orthoManualClipping;
        public Float orthoNearPlane;
        public Float orthoFarPlane;
        public List<OrthoKeyframeDTO> orthoKeyframes;
        public String orthoAlignedContainerId;
        public Boolean blueprintEnabled;
        public Boolean blueprintShowBorder;
        public Boolean blueprintShowScaleBar;
        public Boolean blueprintShowNorthArrow;
        public Boolean blueprintShowTitleBlock;
        public String blueprintTheme;
        public String blueprintTitle;
        public String blueprintSubtitle;

        // CustomPathClip 参数
        public List<AutomationKeyframeDTO> cameraKeyframes = new ArrayList<>();
    }

    /**
     * OrthoKeyframe DTO（Phase 3.0 正交相机动画关键帧）
     */
    public static final class OrthoKeyframeDTO {
        public String id;
        public float time;
        public Vec3DTO targetCenter;
        public float yaw;
        public float pitch;
        public float orthoHalfHeight;
        public boolean manualClippingPlanes;
        public float nearPlane;
        public float farPlane;
        public String interpolation;
    }

    /**
     * ClipKeyframe DTO（新版片段关键帧）
     */
    public static final class ClipKeyframeDTO {
        public float time;
        public String interpolation; // TimelineInterpolation.name()
        public Float audioVolume;
        public com.director.core.voxel.VoxelGraphic.Pose voxelPose;
        public com.director.core.voxel.VoxelChannels voxelChannels;
        public com.director.lighting.PointLight lightValue;
        public Float particleIntensity;
    }

    /**
     * VisibilityKeyframe DTO
     */
    public static final class VisibilityKeyframeDTO {
        public float time; // 相对 clip 开始时间（秒）
        public float alpha;
        public String mode; // VisibilityMode.name()
    }

    /**
     * 轨道级自动化关键帧 DTO（相机/时间/天气/季节等）
     */
    public static final class AutomationKeyframeDTO {
        public String type; // CameraKeyframe / TimeKeyframe / WeatherKeyframe / SeasonKeyframe
        /** Stable selectable identity; optional on legacy files (pre Phase 1.2). */
        public String id;
        public String name;
        public float time;

        // ===== AudioEvent =====
        public String audioLabel;
        public String audioSoundId;
        public float audioVolume = 1.0f;
        public float audioPitch = 1.0f;
        public boolean audioEnabled = true;

        // ===== CameraKeyframe =====
        public Vec3DTO position;
        public Vec3DTO rotation;
        public Float fov;
        public Float nearPlane;
        public Float farPlane;
        public String cameraKeyType;
        public String cameraSegmentType;
        public String cameraRotationInterpolation;
        public String cameraTimeEasing;
        public Vec3DTO bezierInHandle;
        public Vec3DTO bezierOutHandle;
        public String cameraHandleMode;
        public boolean dofEnabled;
        public Float focusDistance;
        public Float aperture;

        // ===== TimeKeyframe =====
        public long worldTimeTicks;
        public boolean useNaturalTime;
        public float sunElevation;
        public float sunAzimuth;
        public String timePathInterpolation;
        public String timeAngleInterpolation;

        // ===== WeatherKeyframe =====
        public String weatherType;
        public String weatherInterpolation;
        public float rainStrength;
        public float snowStrength;
        public String rainType;
        public float rainParticleDensity;
        public float puddleLevel;
        public float thunderStrength;
        public float lightningFrequency;
        public boolean visualOnlyThunder;
        public float windStrength;
        public float windDirectionDegrees;
        public float stormDarkness;
        public float cloudDensity;
        public float cloudSpeed;
        public float cloudBrightness;
        public float fogDensity;
        public Vec3DTO fogColor;
        public float tempBias;
        public float humidityBias;
        public String specialWeatherType;
        public float specialWeatherIntensity;
        public String ambientParticlePreset;
        public Float ambientParticleDensity;
        public Float ambientParticleWindSpeed;
        public Boolean ambientParticleCustomBox;
        public Vec3DTO ambientBoxCenter;
        public Vec3DTO ambientBoxSize;

        // ===== SeasonKeyframe =====
        public String seasonType;
        public float seasonHumidity;
        public boolean seasonHumiditySet;
        public float snowlineHeight;
        public float snowAmount;
        public int snowThickness;
        public float freezeStrength;
        public Vec3DTO grassTint;
        public Vec3DTO foliageTint;
        public Vec3DTO skyTint;
        public Vec3DTO fogTint;
        public Vec3DTO lightTint;
        public String seasonInterpolation;
    }
    
    /**
     * 将 TimelineModel 转换为 DTO
     */
    public static TimelineDTO toDTO(TimelineModel model, TimelineViewportState viewportState) {
        TimelineDTO dto = new TimelineDTO();
        dto.schemaVersion = CURRENT_SCHEMA_VERSION;
        dto.voxelAssets.addAll(model.getVoxelAssets());
        dto.pointLights.addAll(model.getPointLights());
        dto.lightGroups.putAll(model.getLightGroups());
        dto.lightingVersion=1;
        
        // 保存视图状态
        if (viewportState != null) {
            dto.pixelsPerSecond = viewportState.getPixelsPerSecond();
            dto.scrollX = viewportState.getScrollX();
        } else {
            dto.pixelsPerSecond = model.getPixelsPerSecond();
            dto.scrollX = model.getScrollX();
        }
        dto.snapEnabled = model.isSnappingEnabled();
        dto.snapInterval = model.getSnapSettings().getGridInterval();
        dto.snapToGrid = model.getSnapSettings().isSnapToGrid();
        dto.snapToClipEdges = model.getSnapSettings().isSnapToClipEdges();
        dto.snapToKeyframes = model.getSnapSettings().isSnapToKeyframes();
        dto.snapPixelThreshold = model.getSnapSettings().getPixelThreshold();
        dto.frameRate = model.getFrameRate();
        dto.timeUnit = model.getTimeUnit();
        dto.loopEnabled = model.isLoopEnabled();
        dto.playbackSpeed = model.getPlaybackSpeed();
        dto.duration = model.getDuration();
        dto.currentTime = model.getCurrentTime();
        dto.inPoint = model.hasInPoint() ? model.getInPoint() : null;
        dto.outPoint = model.hasOutPoint() ? model.getOutPoint() : null;
        dto.timestamp = System.currentTimeMillis();
        dto.worldFingerprint = getWorldFingerprint();
        dto.activeCameraTrackId = model.getActiveCameraTrackId() != null
                ? model.getActiveCameraTrackId().toString() : null;

        for (TimelineMarker marker : model.getMarkers()) {
            if (marker == null) continue;
            MarkerDTO markerDTO = new MarkerDTO();
            markerDTO.id = marker.getId().toString();
            markerDTO.name = marker.getName();
            markerDTO.time = marker.getTime();
            markerDTO.color = marker.getColor();
            markerDTO.note = marker.getNote();
            dto.markers.add(markerDTO);
        }
        
        // 保存所有轨道
        for (TimelineTrack track : model.getTracks()) {
            TrackDTO trackDTO = new TrackDTO();
            trackDTO.id = track.getId() != null ? track.getId().toString() : null;
            trackDTO.name = track.getName();
            trackDTO.typeName = track.getType() != null ? track.getType().name() : null;
            if (track.getType() == TrackType.CAMERA) {
                trackDTO.cameraViewport = CameraViewportDTO.from(track.getCameraViewportProfile());
                trackDTO.cameraDefaultInterpolation = track.getCameraDefaultInterpolation().name();
                if (!track.getCameraCutTimes().isEmpty()) trackDTO.cameraCutTimes = track.getCameraCutTimes();
            }
            trackDTO.locked = track.isLocked();
            trackDTO.visible = track.isVisible();
            trackDTO.zOrder = track.getZOrder();
            trackDTO.muted = track.isMuted();
            trackDTO.solo = track.isSolo();
            if (track instanceof AudioTrack audioTrack) {
                trackDTO.audioTrackVolume = audioTrack.getTrackVolume();
            }
            trackDTO.boundContainerName = track.getBoundContainerName();
            trackDTO.boundContainerId = track.getBoundContainerId();

            // 保存轨道级自动化关键帧（相机/时间/天气/季节等）
            for (var selectable : track.getAutomationKeyframes()) {
                if (selectable == null) continue;
                AutomationKeyframeDTO kdto = new AutomationKeyframeDTO();
                kdto.type = selectable.getType();
                if (selectable.getId() != null) {
                    kdto.id = selectable.getId().toString();
                }
                kdto.name = selectable.getName();
                kdto.time = selectable.getStartTime();

                switch (selectable) {
                    case CameraKeyframe ck -> {
                        kdto.position = Vec3DTO.from(ck.getPosition());
                        kdto.rotation = Vec3DTO.from(ck.getRotation());
                        kdto.fov = ck.getFov();
                        kdto.nearPlane = ck.getNearPlane();
                        kdto.farPlane = ck.getFarPlane();
                        kdto.cameraKeyType = ck.getKeyType() != null ? ck.getKeyType().name() : null;
                        kdto.cameraSegmentType = ck.getSegmentType() != null ? ck.getSegmentType().name() : null;
                        kdto.cameraRotationInterpolation = ck.getRotationInterpolation() != null ? ck.getRotationInterpolation().name() : null;
                        kdto.cameraTimeEasing = ck.getTimeEasing() != null ? ck.getTimeEasing().name() : null;
                        kdto.bezierInHandle = Vec3DTO.from(ck.getBezierInHandle());
                        kdto.bezierOutHandle = Vec3DTO.from(ck.getBezierOutHandle());
                        kdto.cameraHandleMode = ck.getHandleMode() != null ? ck.getHandleMode().name() : null;
                        kdto.dofEnabled = ck.isDepthOfFieldEnabled();
                        kdto.focusDistance = ck.getFocusDistance();
                        kdto.aperture = ck.getAperture();
                    }
                    case TimeKeyframe tk -> {
                        kdto.worldTimeTicks = tk.getWorldTimeTicks();
                        kdto.useNaturalTime = tk.isUseNaturalTime();
                        kdto.sunElevation = tk.getSunElevation();
                        kdto.sunAzimuth = tk.getSunAzimuth();
                        kdto.timePathInterpolation = tk.getPathInterpolation() != null ? tk.getPathInterpolation().name() : null;
                        kdto.timeAngleInterpolation = tk.getAngleInterpolation() != null ? tk.getAngleInterpolation().name() : null;
                    }
                    case WeatherKeyframe wk -> {
                        kdto.weatherType = wk.getWeatherType() != null ? wk.getWeatherType().name() : null;
                        kdto.weatherInterpolation = wk.getInterpolation() != null ? wk.getInterpolation().name() : null;
                        kdto.rainStrength = wk.getRainStrength();
                        kdto.snowStrength = wk.getSnowStrength();
                        kdto.rainType = wk.getRainType() != null ? wk.getRainType().name() : null;
                        kdto.rainParticleDensity = wk.getRainParticleDensity();
                        kdto.puddleLevel = wk.getPuddleLevel();
                        kdto.thunderStrength = wk.getThunderStrength();
                        kdto.lightningFrequency = wk.getLightningFrequency();
                        kdto.visualOnlyThunder = wk.isVisualOnlyThunder();
                        kdto.windStrength = wk.getWindStrength();
                        kdto.windDirectionDegrees = wk.getWindDirectionDegrees();
                        kdto.stormDarkness = wk.getStormDarkness();
                        kdto.cloudDensity = wk.getCloudDensity();
                        kdto.cloudSpeed = wk.getCloudSpeed();
                        kdto.cloudBrightness = wk.getCloudBrightness();
                        // ⚠️ 雾功能已禁用：保留序列化以向后兼容，但值不会被使用
                        kdto.fogDensity = wk.getFogDensity();
                        kdto.fogColor = Vec3DTO.from(wk.getFogColor());
                        kdto.tempBias = wk.getTempBias();
                        kdto.humidityBias = wk.getHumidityBias();
                        kdto.specialWeatherType = wk.getSpecialWeatherType() != null ? wk.getSpecialWeatherType().name() : null;
                        kdto.specialWeatherIntensity = wk.getSpecialWeatherIntensity();
                        if (wk.getAmbientParticlePreset() != com.director.atmosphere.AmbientParticlePreset.NONE) {
                            kdto.ambientParticlePreset = wk.getAmbientParticlePreset().name();
                            kdto.ambientParticleDensity = wk.getAmbientParticleDensity();
                            kdto.ambientParticleWindSpeed = wk.getAmbientParticleWindSpeed();
                            kdto.ambientParticleCustomBox = wk.isAmbientParticleCustomBox();
                            kdto.ambientBoxCenter = new Vec3DTO(wk.getAmbientBoxCenterX(), wk.getAmbientBoxCenterY(), wk.getAmbientBoxCenterZ());
                            kdto.ambientBoxSize = new Vec3DTO(wk.getAmbientBoxSizeX(), wk.getAmbientBoxSizeY(), wk.getAmbientBoxSizeZ());
                        }
                    }
                    case SeasonKeyframe sk -> {
                        kdto.seasonType = sk.getSeasonType() != null ? sk.getSeasonType().name() : null;
                        kdto.seasonHumidity = sk.getHumidity();
                        kdto.seasonHumiditySet = true;
                        kdto.snowlineHeight = sk.getSnowlineHeight();
                        kdto.snowAmount = sk.getSnowAmount();
                        kdto.snowThickness = sk.getSnowThickness();
                        kdto.freezeStrength = sk.getFreezeStrength();
                        kdto.grassTint = Vec3DTO.from(sk.getGrassTint());
                        kdto.foliageTint = Vec3DTO.from(sk.getFoliageTint());
                        kdto.skyTint = Vec3DTO.from(sk.getSkyTint());
                        kdto.fogTint = Vec3DTO.from(sk.getFogTint());
                        kdto.lightTint = Vec3DTO.from(sk.getLightTint());
                        kdto.seasonInterpolation = sk.getInterpolation() != null ? sk.getInterpolation().name() : null;
                    }
                    case AudioEvent ae -> {
                        kdto.audioLabel = ae.getLabel();
                        kdto.audioSoundId = ae.getSoundId();
                        kdto.audioVolume = ae.getVolume();
                        kdto.audioPitch = ae.getPitch();
                        kdto.audioEnabled = ae.isEnabled();
                    }
                    default -> {
                    }
                }

                trackDTO.automationKeyframes.add(kdto);
            }
            
            // 保存轨道的所有片段
            for (TimelineClip clip : track.getClips()) {
                ClipDTO clipDTO = new ClipDTO();
                if (clip instanceof com.director.core.voxel.VoxelClip voxel) {
                    clipDTO.voxelGrid = voxel.grid();
                    if (voxel.hidden()) clipDTO.voxelHidden = true;
                    clipDTO.voxelSource = voxel.sourceAsset();
                    clipDTO.voxel = voxel.graphic();
                    clipDTO.voxelEffects = voxel.effects();
                }
                if (clip instanceof com.director.lighting.LightTimelineClip light) {
                    clipDTO.lightId = light.lightId().toString();
                    clipDTO.lightTurnOn = light.turnOn();
                    clipDTO.lightEffect = light.effect();
                    clipDTO.lightFadeIn = light.fadeIn();
                    clipDTO.lightFadeOut = light.fadeOut();
                }
                if (clip instanceof com.director.atmosphere.ParticleEmitterClip emitter) {
                    clipDTO.particleEmitter = emitter.getConfig();
                }
                clipDTO.label = clip.getLabel();
                clipDTO.startTime = clip.getStartTime();
                clipDTO.endTime = clip.getEndTime();
                clipDTO.color = clip.getColor();
                // ClipKeyframe 对象关键帧
                for (ClipKeyframe ckf : clip.getClipKeyframes()) {
                    if (ckf == null) continue;
                    ClipKeyframeDTO ckfdto = new ClipKeyframeDTO();
                    ckfdto.time = ckf.getTime();
                    ckfdto.interpolation = ckf.getInterpolation() != null ? ckf.getInterpolation().name() : TimelineInterpolation.LINEAR.name();
                    if (ckf instanceof AudioClipKeyframe audioKeyframe) {
                        ckfdto.audioVolume = audioKeyframe.getVolume();
                    }
                    if (ckf instanceof com.director.core.voxel.VoxelKeyframe voxel) {
                        ckfdto.voxelPose = voxel.value();
                        ckfdto.voxelChannels = voxel.channels();
                    }
                    if(ckf instanceof com.director.lighting.LightKeyframe light) ckfdto.lightValue=light.value();
                    if (ckf instanceof com.director.atmosphere.ParticleClipKeyframe pk) {
                        ckfdto.particleIntensity = pk.getIntensity();
                    }
                    clipDTO.clipKeyframes.add(ckfdto);
                }

                // 可见性关键帧
                for (VisibilityKeyframe vkf : clip.getVisibilityKeyframes()) {
                    if (vkf == null) continue;
                    VisibilityKeyframeDTO vdto = new VisibilityKeyframeDTO();
                    vdto.time = vkf.getTime();
                    vdto.alpha = vkf.getAlpha();
                    vdto.mode = vkf.getMode() != null ? vkf.getMode().name() : VisibilityKeyframe.VisibilityMode.NORMAL.name();
                    clipDTO.visibilityKeyframes.add(vdto);
                }

                ClipAnimationConfig config = clip.getAnimationConfigForEditing();
                clipDTO.animationMode = config.getMode().name();
                clipDTO.animationScope = config.getScope().name();
                clipDTO.animationPhase = config.getPhase().name();
                clipDTO.occlusionTransparencyEnabled = config.isOcclusionTransparencyEnabled();
                clipDTO.postAnimationFadeStart = clip.getPostAnimationFadeStart();
                clipDTO.postAnimationFadeEnabled = clip.isPostAnimationFadeEnabled();
                clipDTO.postAnimationFadeEnd = clip.getPostAnimationFadeEnd();
                // DIR-054-03: snapshot keeps effect UUID for reproducible particle RNG across save/load.
                // Paste/edit still uses EffectInstance.copy() (fresh id) elsewhere.
                for (var effect : config.getEffects()) if (effect != null) clipDTO.animationEffects.add(effect.snapshot());
                clipDTO.wholeContainerAnimation = config.getWholeContainer().copy();
                clipDTO.animationDuration = config.getDuration();
                clipDTO.animationDelay = config.getDelay();
                clipDTO.animationEasing = config.getEasing();
                clipDTO.animationParams.putAll(config.getParams());
                // 序列策略配置
                clipDTO.sequenceMode = config.getSequenceMode().name();
                SequenceParameters seqParams = config.getSequenceParameters();
                if (seqParams != null) {
                    clipDTO.sequenceParams.clear();
                    clipDTO.sequenceParams.put("flowType", seqParams.getFlowType().name());
                    clipDTO.sequenceParams.put("fillType", seqParams.getFillType().name());
                    clipDTO.sequenceParams.put("originType", seqParams.getOriginType().name());
                    clipDTO.sequenceParams.put("planeYaw", seqParams.getPlaneYaw());
                    clipDTO.sequenceParams.put("planePitch", seqParams.getPlanePitch());
                    clipDTO.sequenceParams.put("layerStep", seqParams.getLayerStep());
                    clipDTO.sequenceParams.put("floodSeedMode", seqParams.getFloodSeedMode().name());
                    clipDTO.sequenceParams.put("concurrencyMode", seqParams.getConcurrencyMode().name());
                    clipDTO.sequenceParams.put("batchSize", seqParams.getBatchSize());
                    clipDTO.sequenceParams.put("batchInterval", seqParams.getBatchInterval());
                    clipDTO.sequenceParams.put("timeMappingStrategy", seqParams.getTimeMappingStrategy().name());
                    clipDTO.sequenceParams.put("perBlockDuration", seqParams.getPerBlockDuration());
                    clipDTO.sequenceParams.put("globalDelay", seqParams.getGlobalDelay());
                    clipDTO.sequenceParams.put("customX", seqParams.getCustomX());
                    clipDTO.sequenceParams.put("customY", seqParams.getCustomY());
                    clipDTO.sequenceParams.put("customZ", seqParams.getCustomZ());
                    clipDTO.sequenceParams.put("priorityWeight", seqParams.getPriorityWeight());
                    clipDTO.sequenceParams.put("reverse", seqParams.isReverse());
                    clipDTO.sequenceParams.put("alternating", seqParams.isAlternating());
                    if (!seqParams.getExtraParams().isEmpty()) {
                        clipDTO.sequenceParams.put("extraParams", new HashMap<>(seqParams.getExtraParams()));
                    }
                }
                if (clip.getClipId() != null) {
                    clipDTO.clipId = clip.getClipId().toString();
                }
                if (clip instanceof AudioTimelineClip audioClip && audioClip.getSourceClipId() != null) {
                    clipDTO.sourceClipId = audioClip.getSourceClipId().toString();
                }
                if (clip.getBoundContainerId() != null) {
                    clipDTO.boundContainerId = clip.getBoundContainerId().toString();
                }
                clipDTO.boundContainerName = clip.getBoundContainerName();
                clipDTO.autoFadePreviousClips = clip.isAutoFadePreviousClips();
                clipDTO.autoFadeOpacity = clip.getAutoFadeOpacity();
                clipDTO.autoFadeOnlyOccluding = clip.isAutoFadeOnlyOccluding();
                
                trackDTO.clips.add(clipDTO);
            }
            
            // 保存轨道的所有 PathClip
            for (com.director.timeline.model.camera.path.CameraPathClip pathClip : track.getCameraPathClips()) {
                if (pathClip == null) continue;
                PathClipDTO pathClipDTO = new PathClipDTO();
                pathClipDTO.type = pathClip.getPathType() != null ? pathClip.getPathType().name() : null;
                pathClipDTO.name = pathClip.getName();
                pathClipDTO.startTime = pathClip.getStartTime();
                pathClipDTO.endTime = pathClip.getEndTime();
                pathClipDTO.enabled = pathClip.isEnabled();
                pathClipDTO.followActorMovement = pathClip.isFollowActorMovement();
                if (pathClip.getLookAtActorId() != null)
                    pathClipDTO.lookAtActorId = pathClip.getLookAtActorId().toString();
                if (pathClip.getLookAtGroupId() != null)
                    pathClipDTO.lookAtGroupId = pathClip.getLookAtGroupId().toString();
                pathClipDTO.fovOverride = pathClip.getFovOverride();
                if (pathClip.isHideClouds()) {
                    pathClipDTO.hideClouds = true;
                }
                if (pathClip.getProjectionMode() != com.director.timeline.model.camera.CameraProjectionMode.PERSPECTIVE) {
                    pathClipDTO.orthoProjectionMode = pathClip.getProjectionMode().name();
                    pathClipDTO.orthoHalfHeight = pathClip.getOrthoHalfHeight();
                } else if (Math.abs(pathClip.getOrthoHalfHeight()
                        - com.director.client.camera.CameraProjectionMath.DEFAULT_ORTHO_HALF_HEIGHT) > 1e-4f) {
                    pathClipDTO.orthoHalfHeight = pathClip.getOrthoHalfHeight();
                }
                if (pathClip.getMotionEasing() != CameraKeyframe.TimeEasing.LINEAR) {
                    pathClipDTO.motionEasing = pathClip.getMotionEasing().name();
                }
                if (pathClip.isKeepLevelHorizon()) {
                    pathClipDTO.keepLevelHorizon = true;
                }
                if (pathClip instanceof com.director.timeline.model.camera.path.DollyPathClip dollyClip) {
                    pathClipDTO.entryYaw = dollyClip.getEntryYaw();
                    pathClipDTO.entryPitch = dollyClip.getEntryPitch();
                } else if (pathClip instanceof CranePathClip craneClip) {
                    pathClipDTO.entryYaw = craneClip.getEntryYaw();
                    pathClipDTO.entryPitch = craneClip.getEntryPitch();
                }
                
                // 根据类型保存特定参数
                switch (pathClip) {
                    case com.director.timeline.model.camera.path.CustomPathClip custom -> {
                        pathClipDTO.customSpeedMode = custom.getSpeedMode().name();
                        pathClipDTO.customOrientationMode = custom.getOrientationMode().name();
                        pathClipDTO.customHorizonMode = custom.getHorizonMode().name();
                        pathClipDTO.customPathLookAhead = custom.getPathLookAheadSeconds();
                        if (custom.getLookAtPosition() != null) {
                            pathClipDTO.customLookAtPosition = Vec3DTO.fromVec3d(custom.getLookAtPosition());
                        }
                        pathClipDTO.customLookAtTargetHeightOffset = custom.getLookAtTargetHeightOffset();
                        for (CameraKeyframe keyframe : custom.getKeyframes()) {
                            if (keyframe == null) continue;
                            pathClipDTO.cameraKeyframes.add(toCameraKeyframeDTO(keyframe));
                        }
                    }
                    case com.director.timeline.model.camera.path.RecordedPathClip take -> {
                        pathClipDTO.recordedData = take.encode();
                        pathClipDTO.recordedIn = take.inPoint();
                        pathClipDTO.recordedOut = take.outPoint();
                        pathClipDTO.stabilization = take.smoothing();
                        pathClipDTO.reverseTake = take.reverse;
                        pathClipDTO.fixedTakeFov = !take.dynamicFov;
                    }
                    case com.director.timeline.model.camera.path.FollowPathClip follow -> {
                        if (follow.entityId() != null) {
                            pathClipDTO.followEntity = follow.entityId().toString();
                            pathClipDTO.motion = new java.util.TreeMap<>();
                            follow.motion().forEach((t, v) -> pathClipDTO.motion.put(t, new CameraTargetDTO(
                                    v.feet().x, v.feet().y, v.feet().z, v.eyes().x, v.eyes().y, v.eyes().z, v.yaw())));
                        }
                        pathClipDTO.positionBone = follow.positionBone;
                        pathClipDTO.aimBone = follow.aimBone;
                        pathClipDTO.anchor = follow.anchor.name();
                        pathClipDTO.aim = follow.aim.name();
                        if (follow.aimActorId() != null) pathClipDTO.aimActorId = follow.aimActorId().toString();
                        pathClipDTO.offsetEasing = follow.easing.name();
                        pathClipDTO.followSmoothing = follow.smoothing();
                        pathClipDTO.localOffset = follow.local;
                        pathClipDTO.offset = Vec3DTO.fromVec3d(follow.offset);
                        pathClipDTO.fallback = Vec3DTO.fromVec3d(follow.fallback);
                        pathClipDTO.offsetKeys = new java.util.TreeMap<>();
                        follow.keys().forEach((t, v) -> pathClipDTO.offsetKeys.put(t, Vec3DTO.fromVec3d(v)));
                    }
                    case com.director.timeline.model.camera.path.OrbitPathClip orbit -> {
                        pathClipDTO.centerOnActor = orbit.centerOnActor;
                        pathClipDTO.endRadius = orbit.endRadius;
                        pathClipDTO.heightDelta = orbit.heightDelta;
                        pathClipDTO.orbitDrive = orbit.drive.name();
                        pathClipDTO.turns = orbit.turns;
                        pathClipDTO.degreesPerSecond = orbit.degreesPerSecond;
                        pathClipDTO.center = Vec3DTO.fromVec3d(orbit.getCenter());
                        pathClipDTO.lookAt = Vec3DTO.fromVec3d(orbit.getLookAt());
                        pathClipDTO.radius = orbit.getRadius();
                        pathClipDTO.radiusMode = orbit.getRadiusMode() != null ? orbit.getRadiusMode().name() : null;
                        pathClipDTO.heightMode = orbit.getHeightMode() != null ? orbit.getHeightMode().name() : null;
                        pathClipDTO.height = orbit.getHeight();
                        pathClipDTO.cachedHeight = orbit.getCachedHeight();
                        pathClipDTO.startAngle = orbit.getConfiguredStartAngle();
                        pathClipDTO.endAngle = orbit.getEndAngle();
                        pathClipDTO.startAngleMode = orbit.getStartAngleMode() != null ? orbit.getStartAngleMode().name() : null;
                        pathClipDTO.clockwise = orbit.isClockwise();
                    }
                    case com.director.timeline.model.camera.path.DollyPathClip dolly -> {
                        pathClipDTO.distance = dolly.getDistance();
                        pathClipDTO.directionMode = dolly.getDirectionMode() != null ? dolly.getDirectionMode().name() : null;
                        pathClipDTO.fixedDirection = Vec3DTO.fromVec3d(dolly.getFixedDirection());
                        pathClipDTO.alignStartToCurrentPosition = dolly.isAlignStartToCurrentPosition();
                        pathClipDTO.startPosition = Vec3DTO.fromVec3d(dolly.getStartPosition());
                        pathClipDTO.dollyDirection = Vec3DTO.fromVec3d(dolly.getDollyDirection());
                    }
                    case com.director.timeline.model.camera.path.CranePathClip crane -> {
                        pathClipDTO.heightDelta = crane.getHeightDelta();
                        pathClipDTO.alignStartToCurrentPosition = crane.isAlignStartToCurrentPosition();
                        pathClipDTO.craneStartPosition = Vec3DTO.fromVec3d(crane.getStartPosition());
                    }
                    case com.director.timeline.model.camera.path.OrthoPathClip ortho -> {
                        pathClipDTO.orthoProjectionMode = ortho.getProjectionMode().name();
                        pathClipDTO.orthoViewPreset = ortho.getViewPreset().name();
                        pathClipDTO.orthoTargetCenter = Vec3DTO.fromVec3d(ortho.getTargetCenter());
                        pathClipDTO.orthoYaw = ortho.getYaw();
                        pathClipDTO.orthoPitch = ortho.getPitch();
                        pathClipDTO.orthoHalfHeight = ortho.getOrthoHalfHeight();
                        if (ortho.hasEndOrthoHalfHeight()) {
                            pathClipDTO.orthoEndHalfHeight = ortho.getEndOrthoHalfHeight();
                        }
                        pathClipDTO.orthoFramingPadding = ortho.getFramingPadding();
                        pathClipDTO.orthoTelephotoFov = ortho.getTelephotoFov();
                        pathClipDTO.orthoPullbackDistance = ortho.getPullbackDistance();
                        pathClipDTO.orthoSectionNearOffset = ortho.getSectionNearOffset();
                        pathClipDTO.orthoWaterFillEnabled = ortho.isWaterSectionFillEnabled();
                        pathClipDTO.orthoWaterFillOpacity = ortho.getWaterSectionFillOpacity();
                        pathClipDTO.orthoManualClipping = ortho.isManualClippingPlanes();
                        pathClipDTO.orthoNearPlane = ortho.getNearPlane();
                        pathClipDTO.orthoFarPlane = ortho.getFarPlane();
                        if (ortho.hasKeyframes()) {
                            pathClipDTO.orthoKeyframes = new ArrayList<>();
                            for (var kf : ortho.getKeyframes()) {
                                OrthoKeyframeDTO kfDto = new OrthoKeyframeDTO();
                                kfDto.id = kf.getId().toString();
                                kfDto.time = kf.getTime();
                                kfDto.targetCenter = Vec3DTO.fromVec3d(kf.getTargetCenter());
                                kfDto.yaw = kf.getYaw();
                                kfDto.pitch = kf.getPitch();
                                kfDto.orthoHalfHeight = kf.getOrthoHalfHeight();
                                kfDto.manualClippingPlanes = kf.isManualClippingPlanes();
                                kfDto.nearPlane = kf.getNearPlane();
                                kfDto.farPlane = kf.getFarPlane();
                                kfDto.interpolation = kf.getInterpolation().name();
                                pathClipDTO.orthoKeyframes.add(kfDto);
                            }
                        }
                        if (ortho.getAlignedContainerId() != null) {
                            pathClipDTO.orthoAlignedContainerId = ortho.getAlignedContainerId().toString();
                        }
                        var bp = ortho.getBlueprintConfig();
                        pathClipDTO.blueprintEnabled = bp.isEnabled();
                        pathClipDTO.blueprintShowBorder = bp.isShowBorder();
                        pathClipDTO.blueprintShowScaleBar = bp.isShowScaleBar();
                        pathClipDTO.blueprintShowNorthArrow = bp.isShowNorthArrow();
                        pathClipDTO.blueprintShowTitleBlock = bp.isShowTitleBlock();
                        pathClipDTO.blueprintTheme = bp.getTheme().name();
                        pathClipDTO.blueprintTitle = bp.getCustomTitle();
                        pathClipDTO.blueprintSubtitle = bp.getSubtitle();
                    }
                    default -> {
                        // 其他类型暂不支持序列化
                    }
                }
                
                trackDTO.pathClips.add(pathClipDTO);
            }

            // 保存演员轨道 payload
            if (track.getActorTrackPayload() != null) {
                com.director.timeline.model.entity.ActorTrack actorTrack = track.getActorTrackPayload();
                ActorTrackDTO etDTO = new ActorTrackDTO();
                etDTO.displayName = actorTrack.getDisplayName();
                etDTO.enabled = actorTrack.isEnabled();
                etDTO.colorRgba = actorTrack.getColorRgba();
                etDTO.surfaceFollow = actorTrack.isSurfaceFollow();

                com.director.actor.ActorRef actorRef = actorTrack.getActorRef();
                if (actorRef != null) {
                    etDTO.actorRefId = actorRef.getActorId().toString();
                }

                com.director.timeline.model.entity.EntityBinding binding = actorTrack.getBinding();
                if (binding != null) {
                    EntityBindingDTO bdto = new EntityBindingDTO();
                    bdto.mode = binding.getMode() != null ? binding.getMode().name() : null;
                    bdto.targetEntityUuid = binding.getTargetEntityUuid() != null ? binding.getTargetEntityUuid().toString() : null;
                    bdto.targetPlayerName = binding.getTargetPlayerName();
                    bdto.entityTypeId = binding.getEntityTypeId();
                    bdto.persistent = binding.isPersistent();
                    etDTO.binding = bdto;
                }

                for (com.director.timeline.model.entity.EntityClip clip : actorTrack.getClips()) {
                    if (clip == null) continue;
                    etDTO.clips.add(entityClipToDTO(clip));
                }

                trackDTO.actorTrackPayload = etDTO;
            }

            dto.tracks.add(trackDTO);
        }
        
        return dto;
    }
    
    /**
     * 从 DTO 恢复 TimelineModel
     */
    private static void migrate(TimelineDTO dto) {
        if (dto.schemaVersion < 0 || dto.schemaVersion > CURRENT_SCHEMA_VERSION)
            throw new IllegalArgumentException("不支持的时间线 schema 版本：" + dto.schemaVersion);
        int sourceVersion = dto.schemaVersion;
        if (sourceVersion == 0) {
            if (dto.tracks == null) dto.tracks = new ArrayList<>();
            if (dto.pointLights == null) dto.pointLights = new ArrayList<>();
            if (dto.markers == null) dto.markers = new ArrayList<>();
            dto.schemaVersion = 1;
        }
        if (dto.schemaVersion == 1) {
            // Version 2 keeps events in primitive DTOs. Legacy event JSON has the same wire shape,
            // so Gson has already populated AnimationEventDTO without a structural transformation.
            dto.schemaVersion = 2;
        }
        if (sourceVersion != dto.schemaVersion)
            LOGGER.info("[TimelineModelPersistence] 时间线 schema 已从 {} 迁移到 {}",
                    sourceVersion, dto.schemaVersion);
    }

    public static void fromDTO(TimelineDTO dto, TimelineModel liveModel, TimelineViewportState viewportState) {
        restoreDTO(dto, liveModel, viewportState, false, () -> {});
    }

    /**
     * 纯暂存解码与严格校验（ARC-03 / ARC-NEW-03 / ARC-04）：
     * <ul>
     *   <li>仅构建独立的暂存 {@link TimelineModel}，绝不触碰实时模型或全局运行时服务；</li>
     *   <li>不触发 {@code WorldFocusService.onProjectSwitched()}、不绑定真实音频 hook、不修改 {@code SAVE_GUARD}；</li>
     *   <li>严格拒绝未知轨道、未知/损坏演员片段、非法片段范围及重复容器动画片段。</li>
     * </ul>
     */
    public static TimelineModel decodeToStagingStrict(TimelineDTO dto) {
        if (dto == null) {
            throw new IllegalArgumentException("时间线 DTO 不能为空");
        }
        if (hasUnknownActorClips(dto)) {
            throw new IllegalArgumentException("工程包含未知或损坏的演员片段，已拒绝加载以防止静默丢失数据");
        }
        TimelineModel staging = new TimelineModel(new TimelineViewportState(), false);
        staging.setSuppressPersistenceWrites(true);
        restoreDTOInternal(dto, staging, staging.getViewportState(), false, () -> {}, false);
        var dupConflicts = staging.findDuplicateContainerClipConflicts();
        if (!dupConflicts.isEmpty()) {
            throw new IllegalArgumentException("工程包含 " + dupConflicts.size() + " 个容器的重复动画片段冲突，已拒绝加载");
        }
        return staging;
    }

    private static void restoreDTO(TimelineDTO dto, TimelineModel liveModel, TimelineViewportState viewportState,
                                   boolean recoverTracks, Runnable preserveOriginal) {
        restoreDTOInternal(dto, liveModel, viewportState, recoverTracks, preserveOriginal, true);
    }

    private static void restoreDTOInternal(TimelineDTO dto, TimelineModel liveModel, TimelineViewportState viewportState,
                                           boolean recoverTracks, Runnable preserveOriginal,
                                           boolean notifyGlobalServices) {
        if (dto == null) {
            throw new IllegalArgumentException("时间线 DTO 不能为空");
        }
        if (liveModel == null) {
            throw new IllegalArgumentException("目标时间线模型不能为空");
        }
        migrate(dto);

        // 禁止暂存模型构造时自动读盘，否则会递归进入本加载流程。
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        TimelineAudioLoadHook audioHook = liveModel.getAudioLoadHook();
        model.setAudioLoadHook(audioHook);
        boolean prevSuppress = audioHook.isSuppressAutoCreate();
        try {
        audioHook.setSuppressAutoCreate(true);

        // 视图状态也只写入暂存模型；校验失败时不能提前改变调用方持有的 viewport。
        model.setZoom(dto.pixelsPerSecond);
        model.setScrollX(dto.scrollX);
        model.setSnappingEnabled(dto.snapEnabled);
        model.getSnapSettings().setGridInterval(dto.snapInterval);
        model.getSnapSettings().setSnapToGrid(dto.snapToGrid);
        model.getSnapSettings().setSnapToClipEdges(dto.snapToClipEdges);
        model.getSnapSettings().setSnapToKeyframes(dto.snapToKeyframes);
        model.getSnapSettings().setPixelThreshold(dto.snapPixelThreshold);
        model.setFrameRate(Float.isFinite(dto.frameRate) ? dto.frameRate : 30f);
        model.setTimeUnit(dto.timeUnit);
        model.setDuration(dto.duration != null && Float.isFinite(dto.duration) ? dto.duration : 20f);
        model.setLoopEnabled(dto.loopEnabled);
        model.setPlaybackSpeed(Float.isFinite(dto.playbackSpeed) ? dto.playbackSpeed : 1f);
        
        model.setVoxelAssets(dto.voxelAssets == null ? List.of() : dto.voxelAssets);
        // Replace scene lights too, including loading older files without lights.
        for (var light:model.getPointLights()) model.replacePointLight(light.id(),null);
        for (var group : model.getLightGroups().keySet()) model.setLightGroup(group,null);
        if (dto.lightGroups != null) dto.lightGroups.forEach(model::setLightGroup);
        if (dto.pointLights != null) for (var light:dto.pointLights) {
            if (light != null) model.replacePointLight(light.id(),light);
        }
        // 清空现有轨道
        for (TimelineTrack existing : new ArrayList<>(model.getTracks())) model.removeTrack(existing);
        for (TimelineMarker marker : model.getMarkers()) {
            if (marker != null) {
                model.removeMarker(marker.getId());
            }
        }

        model.setActiveCameraTrackId(ParseUtils.uuidOrNull(dto.activeCameraTrackId, "TimelineModel.activeCameraTrackId"));

        if (dto.markers != null) {
            for (MarkerDTO markerDTO : dto.markers) {
                if (markerDTO == null) {
                    continue;
                }
                UUID id = ParseUtils.uuidOrNull(markerDTO.id, "TimelineMarker.id");
                if (markerDTO.id != null && !markerDTO.id.isBlank() && id == null) {
                    LOGGER.warn("[TimelineModelPersistence] 无法解析标记 ID: {}", markerDTO.id);
                }
                TimelineMarker marker = new TimelineMarker(
                    id,
                    markerDTO.name != null ? markerDTO.name : "Marker",
                    markerDTO.time
                );
                marker.setColor(markerDTO.color);
                marker.setNote(markerDTO.note);
                model.addMarker(marker);
            }
        }
        
        int restoredTrackCount = 0;
        int skippedTrackCount = 0;
        int skippedActorClips = 0;
        boolean skippedClipKeyframes = false;
        boolean skippedAutomationKeyframes = false;
        // Project-scoped: TimelineModel.findTrackForKeyframe / Camera Graph match by UUID across tracks.
        Set<UUID> seenKeyframeIds = new java.util.HashSet<>();

        // 恢复所有轨道
        if (dto.tracks != null) {
        for (TrackDTO trackDTO : dto.tracks) {
            TimelineTrack track = null;
            try {
            if (trackDTO == null) {
                throw new IllegalArgumentException("时间线轨道列表包含 null");
            }
            // 创建轨道
            TrackType type = resolveTrackType(trackDTO);
            
            // 根据轨道类型创建正确的轨道实例
            TimelineTrack restoredTrack = getTimelineTrack(trackDTO, type);
            track = restoredTrack;
            // 先挂到暂存模型，使片段唯一性只检查本次恢复的数据，而非 live/global model。
            model.addTrack(restoredTrack);

            // 恢复轨道级自动化关键帧
            List<AudioEvent> audioEvents = restoredTrack instanceof AudioTrack ? new ArrayList<>() : null;
            if (trackDTO.automationKeyframes != null) {
                for (AutomationKeyframeDTO kdto : trackDTO.automationKeyframes) {
                    if (kdto == null || kdto.type == null) {
                        LOGGER.warn("[TimelineModelPersistence] 跳过无效自动化关键帧（null 或缺少 type）于轨道 {}",
                                trackDTO.name);
                        skippedAutomationKeyframes = true;
                        continue;
                    }
                    try {
                        switch (kdto.type) {
                            case "CameraKeyframe" -> {
                                restoredTrack.addAutomationKeyframe(fromCameraKeyframeDTO(kdto, seenKeyframeIds));
                            }
                            case "TimeKeyframe" -> {
                                UUID timeId = allocateUniqueId(
                                        ParseUtils.uuidOrNull(kdto.id, "TimeKeyframe.id"),
                                        seenKeyframeIds,
                                        kdto.name,
                                        "TimeKeyframe");
                                TimeKeyframe tk = new TimeKeyframe(
                                        timeId,
                                        kdto.name != null ? kdto.name : "Time Keyframe",
                                        kdto.time);
                                tk.setWorldTimeTicks(kdto.worldTimeTicks);
                                tk.setUseNaturalTime(kdto.useNaturalTime);
                                tk.setSunElevation(kdto.sunElevation);
                                tk.setSunAzimuth(kdto.sunAzimuth);
                                if (kdto.timePathInterpolation != null) {
                                    ParseUtils.setEnumIfValid(kdto.timePathInterpolation, TimeKeyframe.TimeInterpolation.class, "TimeInterpolation", tk::setPathInterpolation);
                                }
                                if (kdto.timeAngleInterpolation != null) {
                                    ParseUtils.setEnumIfValid(kdto.timeAngleInterpolation, TimeKeyframe.TimeInterpolation.class, "TimeInterpolation", tk::setAngleInterpolation);
                                }
                                restoredTrack.addAutomationKeyframe(tk);
                            }
                            case "WeatherKeyframe" -> {
                                UUID weatherId = allocateUniqueId(
                                        ParseUtils.uuidOrNull(kdto.id, "WeatherKeyframe.id"),
                                        seenKeyframeIds,
                                        kdto.name,
                                        "WeatherKeyframe");
                                WeatherKeyframe wk = new WeatherKeyframe(
                                        weatherId,
                                        kdto.name != null ? kdto.name : "Weather Keyframe",
                                        kdto.time,
                                        WeatherKeyframe.WeatherType.CUSTOM,
                                        TimelineInterpolation.SMOOTH);
                                // ✅ 修复：先以 CUSTOM 构造阻止 applyWeatherDefaults()，
                                // 再逐个恢复参数，最后设置真正的 weatherType（不触发默认值覆盖）
                                if (kdto.weatherInterpolation != null) {
                                    ParseUtils.setEnumIfValid(kdto.weatherInterpolation, TimelineInterpolation.class, "TimelineInterpolation", wk::setInterpolation);
                                }
                                wk.setRainStrength(kdto.rainStrength);
                                wk.setSnowStrength(kdto.snowStrength);
                                if (kdto.rainType != null) {
                                    ParseUtils.setEnumIfValid(kdto.rainType, WeatherKeyframe.RainType.class, "RainType", wk::setRainType);
                                }
                                wk.setRainParticleDensity(kdto.rainParticleDensity);
                                wk.setPuddleLevel(kdto.puddleLevel);
                                wk.setThunderStrength(kdto.thunderStrength);
                                wk.setLightningFrequency(kdto.lightningFrequency);
                                // ✅ 新增：只视觉雷暴（如果不存在则使用默认值 true）
                                wk.setVisualOnlyThunder(kdto.visualOnlyThunder);
                                wk.setWindStrength(kdto.windStrength);
                                // ✅ 修复：直接设置风方向，setter 内部已做 [0,360) 归一化
                                wk.setWindDirectionDegrees(kdto.windDirectionDegrees);
                                wk.setStormDarkness(kdto.stormDarkness);
                                wk.setCloudDensity(kdto.cloudDensity);
                                wk.setCloudSpeed(kdto.cloudSpeed);
                                // ✅ 新增：云亮度（如果不存在则使用默认值 1.0）
                                if (kdto.cloudBrightness > 0f) {
                                    wk.setCloudBrightness(kdto.cloudBrightness);
                                } else {
                                    wk.setCloudBrightness(1.0f); // 默认值
                                }
                                // ⚠️ 雾功能已禁用：保留反序列化以向后兼容，但值不会被使用
                                wk.setFogDensity(kdto.fogDensity);
                                if (kdto.fogColor != null) wk.setFogColor(kdto.fogColor.x, kdto.fogColor.y, kdto.fogColor.z);
                                wk.setTempBias(kdto.tempBias);
                                wk.setHumidityBias(kdto.humidityBias);
                                if (kdto.specialWeatherType != null) {
                                    ParseUtils.setEnumIfValid(kdto.specialWeatherType, WeatherKeyframe.SpecialWeatherType.class, "SpecialWeatherType", wk::setSpecialWeatherType);
                                }
                                wk.setSpecialWeatherIntensity(kdto.specialWeatherIntensity);
                                if (kdto.ambientParticlePreset != null) {
                                    ParseUtils.setEnumIfValid(kdto.ambientParticlePreset,
                                            com.director.atmosphere.AmbientParticlePreset.class,
                                            "AmbientParticlePreset", wk::setAmbientParticlePreset);
                                }
                                if (kdto.ambientParticleDensity != null) wk.setAmbientParticleDensity(kdto.ambientParticleDensity);
                                if (kdto.ambientParticleWindSpeed != null) wk.setAmbientParticleWindSpeed(kdto.ambientParticleWindSpeed);
                                if (kdto.ambientParticleCustomBox != null) wk.setAmbientParticleCustomBox(kdto.ambientParticleCustomBox);
                                if (kdto.ambientBoxCenter != null) wk.setAmbientBoxCenter(kdto.ambientBoxCenter.x, kdto.ambientBoxCenter.y, kdto.ambientBoxCenter.z);
                                if (kdto.ambientBoxSize != null) wk.setAmbientBoxSize(kdto.ambientBoxSize.x, kdto.ambientBoxSize.y, kdto.ambientBoxSize.z);
                                // ✅ 修复：最后设置 weatherType（直接写字段，不触发 applyWeatherDefaults）
                                if (kdto.weatherType != null) {
                                    ParseUtils.setEnumIfValid(kdto.weatherType, WeatherKeyframe.WeatherType.class, "WeatherType", wk::setWeatherType);
                                }
                                restoredTrack.addAutomationKeyframe(wk);
                            }
                            case "SeasonKeyframe" -> {
                                UUID seasonId = allocateUniqueId(
                                        ParseUtils.uuidOrNull(kdto.id, "SeasonKeyframe.id"),
                                        seenKeyframeIds,
                                        kdto.name,
                                        "SeasonKeyframe");
                                SeasonKeyframe sk = new SeasonKeyframe(
                                        seasonId,
                                        kdto.name != null ? kdto.name : "Season Keyframe",
                                        kdto.time);
                                if (kdto.seasonType != null) {
                                    ParseUtils.setEnumIfValid(kdto.seasonType, SeasonKeyframe.SeasonType.class, "SeasonType", sk::applySeasonPreset);
                                }
                                if (kdto.seasonHumiditySet) {
                                    sk.setHumidity(kdto.seasonHumidity);
                                }
                                sk.setSnowlineHeight(kdto.snowlineHeight);
                                sk.setSnowAmount(kdto.snowAmount);
                                sk.setSnowThickness(kdto.snowThickness);
                                sk.setFreezeStrength(kdto.freezeStrength);
                                if (kdto.grassTint != null) sk.setGrassTint(new org.joml.Vector3f(kdto.grassTint.x, kdto.grassTint.y, kdto.grassTint.z));
                                if (kdto.foliageTint != null) sk.setFoliageTint(new org.joml.Vector3f(kdto.foliageTint.x, kdto.foliageTint.y, kdto.foliageTint.z));
                                if (kdto.skyTint != null) sk.setSkyTint(new org.joml.Vector3f(kdto.skyTint.x, kdto.skyTint.y, kdto.skyTint.z));
                                if (kdto.fogTint != null) sk.setFogTint(new org.joml.Vector3f(kdto.fogTint.x, kdto.fogTint.y, kdto.fogTint.z));
                                if (kdto.lightTint != null) sk.setLightTint(new org.joml.Vector3f(kdto.lightTint.x, kdto.lightTint.y, kdto.lightTint.z));
                                if (kdto.seasonInterpolation != null) {
                                    ParseUtils.setEnumIfValid(kdto.seasonInterpolation, SeasonKeyframe.Interpolation.class, "Interpolation", sk::setInterpolation);
                                }
                                restoredTrack.addAutomationKeyframe(sk);
                            }
                            case "AudioEvent" -> {
                                AudioEvent ae = getAudioEvent(kdto, seenKeyframeIds);
                                if (audioEvents != null) {
                                    audioEvents.add(ae);
                                } else {
                                    restoredTrack.addAutomationKeyframe(ae);
                                }
                            }
                            default -> {
                                LOGGER.warn("[TimelineModelPersistence] 跳过未知自动化关键帧类型 {} @ {}s",
                                        kdto.type, kdto.time);
                                skippedAutomationKeyframes = true;
                            }
                        }
                    } catch (Exception e) {
                        LOGGER.warn("[TimelineModelPersistence] 恢复自动化关键帧失败: {} @ {}s ({})",
                                kdto.type, kdto.time, e.getMessage());
                        skippedAutomationKeyframes = true;
                    }
                }
            }
            if (restoredTrack instanceof AudioTrack audioTrack) {
                audioTrack.addEvents(audioEvents);
            }
            
            // 恢复所有片段
            if (trackDTO.clips == null) {
                throw new IllegalArgumentException("轨道 '" + trackDTO.name + "' 的 clips 不能为 null");
            }
            for (ClipDTO clipDTO : trackDTO.clips) {
                if (clipDTO == null) {
                    throw new IllegalArgumentException("轨道 '" + trackDTO.name + "' 包含 null 片段");
                }
                if (clipDTO.label == null) {
                    throw new IllegalArgumentException("轨道 '" + trackDTO.name + "' 的片段 label 不能为 null");
                }
                if (!Float.isFinite(clipDTO.startTime) || !Float.isFinite(clipDTO.endTime)
                        || clipDTO.startTime > clipDTO.endTime) {
                    throw new IllegalArgumentException("轨道 '" + trackDTO.name + "' 的片段 '"
                            + clipDTO.label + "' 时间范围非法: " + clipDTO.startTime + ".." + clipDTO.endTime);
                }
                // ✅ AUDIO 轨道上的片段必须是 AudioTimelineClip，否则会被轨道约束误判并拒绝加入轨道，导致“重启后音频面板丢失”。
                java.util.UUID lightId=ParseUtils.uuidOrNull(clipDTO.lightId,"LightClip.id");
                if(restoredTrack.getType()==TrackType.LIGHT && (lightId==null || model.getPointLight(lightId)==null)) {
                    throw new IllegalArgumentException("轨道 '" + trackDTO.name + "' 的灯光片段 '"
                            + clipDTO.label + "' 引用了不存在的灯光");
                }
                TimelineClip clip = restoredTrack.getType() == TrackType.VOXEL
                        ? new com.director.core.voxel.VoxelClip(clipDTO.label, clipDTO.startTime, clipDTO.endTime, clipDTO.voxel)
                        : restoredTrack.getType() == TrackType.PARTICLE
                        ? new com.director.atmosphere.ParticleEmitterClip(clipDTO.label, clipDTO.startTime, clipDTO.endTime, clipDTO.particleEmitter)
                        : restoredTrack.getType()==TrackType.LIGHT
                        ? new com.director.lighting.LightTimelineClip(clipDTO.label,clipDTO.startTime,clipDTO.endTime,lightId)
                        : (restoredTrack.getType() == TrackType.AUDIO)
                        ? new AudioTimelineClip(clipDTO.label, clipDTO.startTime, clipDTO.endTime, clipDTO.color)
                        : new TimelineClip(clipDTO.label, clipDTO.startTime, clipDTO.endTime, clipDTO.color);
                if (clip instanceof com.director.lighting.LightTimelineClip light) {
                    light.setTurnOn(clipDTO.lightTurnOn);
                    if (clipDTO.lightEffect != null) light.setEffect(clipDTO.lightEffect);
                    if (Float.isFinite(clipDTO.lightFadeIn) && clipDTO.lightFadeIn >= 0f) light.setFadeIn(clipDTO.lightFadeIn);
                    if (Float.isFinite(clipDTO.lightFadeOut) && clipDTO.lightFadeOut >= 0f) light.setFadeOut(clipDTO.lightFadeOut);
                }
                if (clip instanceof com.director.core.voxel.VoxelClip v && clipDTO.voxelGrid!=null) v.setGrid(clipDTO.voxelGrid);
                if (clip instanceof com.director.core.voxel.VoxelClip item) item.setHidden(Boolean.TRUE.equals(clipDTO.voxelHidden));
                if (clip instanceof com.director.core.voxel.VoxelClip linked && clipDTO.voxelSource != null
                        && model.getVoxelAssets().stream().anyMatch(asset -> asset.id().equals(clipDTO.voxelSource)))
                    linked.bindAsset(clipDTO.voxelSource);
                if (clip instanceof com.director.core.voxel.VoxelClip voxel && clipDTO.voxelEffects != null)
                    voxel.setEffects(clipDTO.voxelEffects);
                clip.setAutoFadePreviousClips(clipDTO.autoFadePreviousClips);
                clip.setAutoFadeOpacity(clipDTO.autoFadeOpacity);
                clip.setAutoFadeOnlyOccluding(clipDTO.autoFadeOnlyOccluding);
                ClipAnimationConfig config = clip.getAnimationConfigForEditing();
                if (clipDTO.animationMode != null) {
                    AnimationMode mode = ParseUtils.enumOrNull(clipDTO.animationMode, AnimationMode.class, "Clip.animationMode");
                    if (mode != null) {
                        config.setMode(mode);
                    } else {
                        LOGGER.warn("[TimelineModelPersistence] 未知的动画模式: {}", clipDTO.animationMode);
                    }
                }
                config.setDuration(clipDTO.animationDuration > 0.0f ? clipDTO.animationDuration : config.getDuration());
                if (clipDTO.animationScope != null) {
                    var scope = ParseUtils.enumOrNull(clipDTO.animationScope,
                            ClipAnimationConfig.AnimationScope.class, "Clip.animationScope");
                    config.setScope(scope);
                }
                config.setWholeContainer(clipDTO.wholeContainerAnimation);
                config.setPhase(ParseUtils.enumFromObject(clipDTO.animationPhase,
                        ClipAnimationConfig.AnimationPhase.class, config.getPhase(), "Clip.animationPhase"));
                config.setOcclusionTransparencyEnabled(clipDTO.occlusionTransparencyEnabled);
                clip.setPostAnimationFadeStart(clipDTO.postAnimationFadeStart);
                clip.setPostAnimationFadeEnabled(clipDTO.postAnimationFadeEnabled);
                clip.setPostAnimationFadeEnd(clipDTO.postAnimationFadeEnd);
                config.clearEffects();
                if (clipDTO.animationEffects != null)
                    for (var effect : clipDTO.animationEffects) if (effect != null) config.addEffect(effect.snapshot());
                config.setDelay(Math.max(0.0f, clipDTO.animationDelay));
                if (clipDTO.animationEasing != null) {
                    config.setEasing(clipDTO.animationEasing);
                }
                if (clipDTO.animationParams != null && !clipDTO.animationParams.isEmpty()) {
                    config.getParams().clear();
                    config.getParams().putAll(clipDTO.animationParams);
                }
                // 序列策略配置
                if (clipDTO.sequenceMode != null) {
                    try {
                        SequenceMode loadedMode = SequenceMode.valueOf(clipDTO.sequenceMode);
                        // 只接受 EVALUATOR_BASED，其他模式自动使用默认值
                        if (loadedMode == SequenceMode.EVALUATOR_BASED) {
                            config.setSequenceMode(loadedMode);
                        } else {
                            LOGGER.warn("[TimelineModelPersistence] 检测到废弃的序列模式: {}，已自动迁移到 EVALUATOR_BASED", clipDTO.sequenceMode);
                            config.setSequenceMode(SequenceMode.EVALUATOR_BASED);
                        }
                    } catch (IllegalArgumentException e) {
                        LOGGER.warn("[TimelineModelPersistence] 未知的序列模式: {}，使用默认值", clipDTO.sequenceMode);
                        config.setSequenceMode(SequenceMode.EVALUATOR_BASED);
                    }
                } else {
                    // 如果没有序列模式，使用新系统作为默认值
                    config.setSequenceMode(SequenceMode.EVALUATOR_BASED);
                }
                SequenceParameters seqParams = config.getSequenceParameters();
                if (seqParams != null && clipDTO.sequenceParams != null && !clipDTO.sequenceParams.isEmpty()) {
                    Map<String, Object> raw = clipDTO.sequenceParams;
                    seqParams.setFlowType(ParseUtils.enumFromObject(raw.get("flowType"), FlowType.class, seqParams.getFlowType(), "sequenceParams.flowType"));
                    seqParams.setFillType(ParseUtils.enumFromObject(raw.get("fillType"), FillType.class, seqParams.getFillType(), "sequenceParams.fillType"));
                    seqParams.setOriginType(ParseUtils.enumFromObject(raw.get("originType"), OriginType.class, seqParams.getOriginType(), "sequenceParams.originType"));
                    seqParams.setPlaneYaw(ParseUtils.asFloat(raw.get("planeYaw"), seqParams.getPlaneYaw(), "sequenceParams.planeYaw"));
                    seqParams.setPlanePitch(ParseUtils.asFloat(raw.get("planePitch"), seqParams.getPlanePitch(), "sequenceParams.planePitch"));
                    seqParams.setLayerStep(ParseUtils.asFloat(raw.get("layerStep"), seqParams.getLayerStep(), "sequenceParams.layerStep"));
                    seqParams.setFloodSeedMode(ParseUtils.enumFromObject(raw.get("floodSeedMode"), com.director.core.animation.sequence.evaluator.FloodSeedMode.class, seqParams.getFloodSeedMode(), "sequenceParams.floodSeedMode"));
                    seqParams.setConcurrencyMode(ParseUtils.enumFromObject(raw.get("concurrencyMode"), com.director.core.animation.sequence.ConcurrencyMode.class, seqParams.getConcurrencyMode(), "sequenceParams.concurrencyMode"));
                    seqParams.setBatchSize(ParseUtils.asInt(raw.get("batchSize"), seqParams.getBatchSize(), "sequenceParams.batchSize"));
                    seqParams.setBatchInterval(ParseUtils.asFloat(raw.get("batchInterval"), seqParams.getBatchInterval(), "sequenceParams.batchInterval"));
                    seqParams.setTimeMappingStrategy(ParseUtils.enumFromObject(raw.get("timeMappingStrategy"), com.director.core.animation.sequence.TimeMappingStrategy.class, seqParams.getTimeMappingStrategy(), "sequenceParams.timeMappingStrategy"));
                    seqParams.setPerBlockDuration(ParseUtils.asFloat(raw.get("perBlockDuration"), seqParams.getPerBlockDuration(), "sequenceParams.perBlockDuration"));
                    seqParams.setGlobalDelay(ParseUtils.asFloat(raw.get("globalDelay"), seqParams.getGlobalDelay(), "sequenceParams.globalDelay"));
                    int customX = ParseUtils.asInt(raw.get("customX"), seqParams.getCustomX(), "sequenceParams.customX");
                    int customY = ParseUtils.asInt(raw.get("customY"), seqParams.getCustomY(), "sequenceParams.customY");
                    int customZ = ParseUtils.asInt(raw.get("customZ"), seqParams.getCustomZ(), "sequenceParams.customZ");
                    seqParams.setCustomXYZ(customX, customY, customZ);
                    seqParams.setPriorityWeight(ParseUtils.asFloat(raw.get("priorityWeight"), seqParams.getPriorityWeight(), "sequenceParams.priorityWeight"));
                    seqParams.setReverse(ParseUtils.asBoolean(raw.get("reverse"), seqParams.isReverse()));
                    seqParams.setAlternating(ParseUtils.asBoolean(raw.get("alternating"), seqParams.isAlternating()));

                    Map<String, Object> extras = new HashMap<>();
                    Object extraObj = raw.get("extraParams");
                    if (extraObj instanceof Map<?, ?> extraMap) {
                        extras.putAll(toStringObjectMap(extraMap));
                    }
                    for (Map.Entry<String, Object> entry : raw.entrySet()) {
                        if (!RESERVED_SEQUENCE_KEYS.contains(entry.getKey())) {
                            extras.put(entry.getKey(), entry.getValue());
                        }
                    }
                    seqParams.getExtraParams().clear();
                    seqParams.getExtraParams().putAll(extras);
                }

                if (clipDTO.clipId != null && !clipDTO.clipId.isBlank()) {
                    UUID restoredClipId = ParseUtils.uuidOrNull(clipDTO.clipId, "Clip.clipId");
                    if (restoredClipId != null) {
                        clip.setClipId(restoredClipId);
                    }
                }
                if (clip instanceof AudioTimelineClip audioClip
                        && clipDTO.sourceClipId != null && !clipDTO.sourceClipId.isBlank()) {
                    UUID restoredSourceId = ParseUtils.uuidOrNull(clipDTO.sourceClipId, "Clip.sourceClipId");
                    if (restoredSourceId != null) {
                        audioClip.setSourceClipId(restoredSourceId);
                    }
                }
                if (clipDTO.boundContainerId != null && !clipDTO.boundContainerId.isBlank()) {
                    UUID containerId = ParseUtils.uuidOrNull(clipDTO.boundContainerId, "Clip.boundContainerId");
                    if (containerId != null) {
                        clip.setBoundContainerId(containerId);
                    } else {
                        LOGGER.warn("[TimelineModelPersistence] 无法解析容器 ID: {}", clipDTO.boundContainerId);
                    }
                }
                clip.setBoundContainerName(clipDTO.boundContainerName);
                
                // 恢复 ClipKeyframe
                if (clipDTO.clipKeyframes != null) {
                    for (ClipKeyframeDTO ckfdto : clipDTO.clipKeyframes) {
                        if (ckfdto == null) continue;
                        try {
                        TimelineInterpolation interp = TimelineInterpolation.LINEAR;
                        if (ckfdto.interpolation != null) {
                            interp = ParseUtils.enumOr(ckfdto.interpolation, TimelineInterpolation.class, interp, "TimelineInterpolation");
                        }
                        ClipKeyframe ckf;
                        if (restoredTrack.getType() == TrackType.VOXEL) {
                            ckf = new com.director.core.voxel.VoxelKeyframe(ckfdto.time, ckfdto.voxelPose);
                            if (ckfdto.voxelChannels!=null) ((com.director.core.voxel.VoxelKeyframe)ckf).setChannels(ckfdto.voxelChannels);
                            ckf.setInterpolation(interp);
                        } else if (restoredTrack.getType()==TrackType.LIGHT) {
                            if(ckfdto.lightValue==null || !ckfdto.lightValue.id().equals(lightId)) continue;
                            ckf=new com.director.lighting.LightKeyframe(ckfdto.time,ckfdto.lightValue);ckf.setInterpolation(interp);
                        } else if (restoredTrack.getType() == TrackType.PARTICLE || ckfdto.particleIntensity != null) {
                            float intensity = ckfdto.particleIntensity != null ? ckfdto.particleIntensity : 1.0f;
                            ckf = new com.director.atmosphere.ParticleClipKeyframe(ckfdto.time, interp, intensity);
                        } else if (restoredTrack.getType() == TrackType.AUDIO || ckfdto.audioVolume != null) {
                            float volume = ckfdto.audioVolume != null ? ckfdto.audioVolume : 1.0f;
                            ckf = new AudioClipKeyframe(ckfdto.time, interp, volume);
                        } else {
                            ckf = new ClipKeyframe(ckfdto.time, interp);
                        }
                        if (!Float.isFinite(ckfdto.time) || !clip.containsTime(ckfdto.time))
                            throw new IllegalArgumentException("Keyframe outside clip range: " + ckfdto.time);
                        clip.addKeyframe(ckf);
                        } catch (RuntimeException invalidKey) {
                            if (!recoverTracks) throw invalidKey;
                            skippedClipKeyframes = true;
                            LOGGER.warn("[TimelineModelPersistence] 跳过片段 {} 中损坏的关键帧 {}",
                                    clipDTO.label, ckfdto.time, invalidKey);
                        }
                    }
                }

                // 恢复可见性关键帧
                if (clipDTO.visibilityKeyframes != null) {
                    for (VisibilityKeyframeDTO vdto : clipDTO.visibilityKeyframes) {
                        if (vdto == null) continue;
                        VisibilityKeyframe.VisibilityMode mode = VisibilityKeyframe.VisibilityMode.NORMAL;
                        if (vdto.mode != null) {
                            mode = ParseUtils.enumOr(vdto.mode, VisibilityKeyframe.VisibilityMode.class, mode, "VisibilityMode");
                        }
                        try {
                            clip.addVisibilityKeyframe(new VisibilityKeyframe(vdto.time, vdto.alpha, mode));
                        } catch (IllegalArgumentException e) {
                            LOGGER.debug("[TimelineModelPersistence] Skip invalid visibility keyframe at {}: {}",
                                    vdto.time, e.getMessage());
                        }
                    }
                }
                
                if (!restoredTrack.addClip(clip)) {
                    if (restoredTrack.getType() == TrackType.CONTAINER
                            && !(clip instanceof AudioTimelineClip)
                            && clip.getBoundContainerId() != null) {
                        LOGGER.error("[TimelineModelPersistence] 历史工程存在重复容器动画片段冲突: containerId={}, track='{}', clip='{}'",
                                clip.getBoundContainerId(), restoredTrack.getName(), clipDTO.label);
                        com.director.core.container.ContainerStatusFeedback.show(
                                "加载失败：历史工程中容器「" + clipDTO.label + "」存在重复动画片段冲突，原始工程文件未修改");
                    }
                    throw new IllegalArgumentException("无法恢复轨道 '" + restoredTrack.getName()
                            + "' 的片段 '" + clipDTO.label + "'：轨道约束拒绝添加");
                }
            }
            
            // 恢复轨道的所有 PathClip
            if (trackDTO.pathClips != null) {
                for (PathClipDTO pathClipDTO : trackDTO.pathClips) {
                    if (pathClipDTO == null || pathClipDTO.type == null) {
                        throw new IllegalArgumentException("轨道 '" + trackDTO.name + "' 包含缺少类型的 PathClip");
                    }
                    try {
                        com.director.timeline.model.camera.path.CameraPathClip pathClip = null;
                        
                        switch (pathClipDTO.type) {
                            case "CUSTOM", "FREE" -> { // FREE 是旧存档中的 CUSTOM 别名
                                CustomPathClip custom = new CustomPathClip(
                                    pathClipDTO.name != null ? pathClipDTO.name : "Custom Path",
                                    pathClipDTO.startTime,
                                    pathClipDTO.endTime
                                );
                                if (pathClipDTO.customSpeedMode != null) {
                                    ParseUtils.setEnumIfValid(pathClipDTO.customSpeedMode,
                                            CustomPathClip.SpeedMode.class, "CustomSpeedMode", custom::setSpeedMode);
                                }
                                if (pathClipDTO.customOrientationMode != null) {
                                    ParseUtils.setEnumIfValid(pathClipDTO.customOrientationMode,
                                            CustomPathClip.OrientationMode.class, "CustomOrientationMode", custom::setOrientationMode);
                                } else if (pathClipDTO.lookAtActorId != null || pathClipDTO.lookAtGroupId != null) {
                                    // 旧工程迁移：已绑定演员/组但无 orientationMode 时自动映射为 LOOK_AT_ACTOR
                                    custom.setOrientationMode(CustomPathClip.OrientationMode.LOOK_AT_ACTOR);
                                }
                                if (pathClipDTO.customHorizonMode != null) {
                                    ParseUtils.setEnumIfValid(pathClipDTO.customHorizonMode,
                                            CustomPathClip.HorizonMode.class, "CustomHorizonMode", custom::setHorizonMode);
                                }
                                if (pathClipDTO.customPathLookAhead != null && Float.isFinite(pathClipDTO.customPathLookAhead)) {
                                    custom.setPathLookAheadSeconds(pathClipDTO.customPathLookAhead);
                                }
                                if (pathClipDTO.customLookAtPosition != null) {
                                    custom.setLookAtPosition(pathClipDTO.customLookAtPosition.toVec3d());
                                }
                                if (pathClipDTO.customLookAtTargetHeightOffset != null && Float.isFinite(pathClipDTO.customLookAtTargetHeightOffset)) {
                                    custom.setLookAtTargetHeightOffset(pathClipDTO.customLookAtTargetHeightOffset);
                                }
                                if (pathClipDTO.cameraKeyframes != null) {
                                    for (AutomationKeyframeDTO keyframeDTO : pathClipDTO.cameraKeyframes) {
                                        if (keyframeDTO != null) {
                                            custom.addKeyframe(fromCameraKeyframeDTO(keyframeDTO, seenKeyframeIds));
                                        }
                                    }
                                }
                                pathClip = custom;
                            }
                            case "ORBIT" -> {
                                OrbitPathClip orbit = getOrbitPathClip(pathClipDTO);
                                orbit.centerOnActor = Boolean.TRUE.equals(pathClipDTO.centerOnActor);
                                if (pathClipDTO.endRadius != null && Float.isFinite(pathClipDTO.endRadius))
                                    orbit.endRadius = Math.clamp(pathClipDTO.endRadius, .1f, 10000f);
                                if (pathClipDTO.heightDelta != null && Float.isFinite(pathClipDTO.heightDelta))
                                    orbit.heightDelta = Math.clamp(pathClipDTO.heightDelta, -10000f, 10000f);
                                if (pathClipDTO.orbitDrive != null)
                                    ParseUtils.setEnumIfValid(pathClipDTO.orbitDrive, OrbitPathClip.Drive.class, "orbitDrive", v -> orbit.drive = v);
                                if (pathClipDTO.turns != null && Float.isFinite(pathClipDTO.turns))
                                    orbit.turns = Math.clamp(pathClipDTO.turns, 0f, 1000f);
                                if (pathClipDTO.degreesPerSecond != null && Float.isFinite(pathClipDTO.degreesPerSecond))
                                    orbit.degreesPerSecond = Math.clamp(pathClipDTO.degreesPerSecond, 0f, 3600f);

                                if (pathClipDTO.lookAt != null) orbit.setLookAt(pathClipDTO.lookAt.toVec3d());
                                if (pathClipDTO.radiusMode != null) {
                                    ParseUtils.setEnumIfValid(pathClipDTO.radiusMode, com.director.timeline.model.camera.path.OrbitPathClip.RadiusMode.class, "RadiusMode", orbit::setRadiusMode);
                                }
                                if (pathClipDTO.heightMode != null) {
                                    ParseUtils.setEnumIfValid(pathClipDTO.heightMode, com.director.timeline.model.camera.path.OrbitPathClip.HeightMode.class, "HeightMode", orbit::setHeightMode);
                                }
                                if (pathClipDTO.cachedHeight != null) orbit.setCachedHeight(pathClipDTO.cachedHeight);
                                if (pathClipDTO.startAngle != null) orbit.setStartAngle(pathClipDTO.startAngle);
                                if (pathClipDTO.endAngle != null) orbit.setEndAngle(pathClipDTO.endAngle);
                                if (pathClipDTO.startAngleMode != null) {
                                    ParseUtils.setEnumIfValid(pathClipDTO.startAngleMode, com.director.timeline.model.camera.path.OrbitPathClip.StartAngleMode.class, "StartAngleMode", orbit::setStartAngleMode);
                                }
                                if (pathClipDTO.clockwise != null) orbit.setClockwise(pathClipDTO.clockwise);
                                
                                pathClip = orbit;
                            }
                            case "RECORDED" -> {
                                var take = com.director.timeline.model.camera.path.RecordedPathClip.decode(
                                        pathClipDTO.name, pathClipDTO.startTime, pathClipDTO.recordedData);
                                take.setEndTime(pathClipDTO.endTime);
                                if (pathClipDTO.recordedIn != null && pathClipDTO.recordedOut != null)
                                    take.trim(pathClipDTO.recordedIn, pathClipDTO.recordedOut);
                                if (pathClipDTO.stabilization != null) take.smooth(pathClipDTO.stabilization);
                                take.reverse = pathClipDTO.reverseTake;
                                take.dynamicFov = !pathClipDTO.fixedTakeFov;
                                pathClip = take;
                            }
                            case "FOLLOW" -> {
                                var follow = new com.director.timeline.model.camera.path.FollowPathClip(
                                        pathClipDTO.name == null ? "Follow" : pathClipDTO.name,
                                        pathClipDTO.startTime, pathClipDTO.endTime);
                                if (pathClipDTO.anchor != null)
                                    ParseUtils.setEnumIfValid(pathClipDTO.anchor, com.director.timeline.model.camera.path.FollowPathClip.Anchor.class, "anchor", v -> follow.anchor = v);
                                if (pathClipDTO.aim != null)
                                    ParseUtils.setEnumIfValid(pathClipDTO.aim, com.director.timeline.model.camera.path.FollowPathClip.Anchor.class, "aim", v -> follow.aim = v);
                                follow.positionBone = pathClipDTO.positionBone;
                                follow.aimBone = pathClipDTO.aimBone;
                                follow.setAimActorId(ParseUtils.uuidOrNull(pathClipDTO.aimActorId, "aimActorId"));
                                if (pathClipDTO.offsetEasing != null)
                                    ParseUtils.setEnumIfValid(pathClipDTO.offsetEasing,
                                            com.director.timeline.model.camera.path.FollowPathClip.Easing.class,
                                            "offsetEasing", v -> follow.easing = v);
                                if (pathClipDTO.followSmoothing != null) follow.setSmoothing(pathClipDTO.followSmoothing);
                                follow.local = !Boolean.FALSE.equals(pathClipDTO.localOffset);
                                if (pathClipDTO.offset != null) follow.offset = pathClipDTO.offset.toVec3d();
                                if (pathClipDTO.fallback != null) follow.fallback = pathClipDTO.fallback.toVec3d();
                                if (pathClipDTO.offsetKeys != null) pathClipDTO.offsetKeys.forEach((t, v) -> {
                                    if (t != null && v != null) follow.put(t, v.toVec3d());
                                });
                                if (pathClipDTO.followEntity != null) {
                                    follow.bindEntity(ParseUtils.uuidOrNull(pathClipDTO.followEntity, "followEntity"));
                                    if (pathClipDTO.motion != null) pathClipDTO.motion.forEach((t, v) -> {
                                        if (t != null && v != null) follow.record(t,
                                                new com.director.timeline.model.camera.path.FollowPathClip.Target(
                                                        new net.minecraft.util.math.Vec3d(v.x, v.y, v.z),
                                                        new net.minecraft.util.math.Vec3d(v.eyeX, v.eyeY, v.eyeZ), v.yaw));
                                    });
                                }
                                pathClip = follow;
                            }
                            case "DOLLY" -> {
                                com.director.timeline.model.camera.path.DollyPathClip dolly = 
                                    new com.director.timeline.model.camera.path.DollyPathClip(
                                        pathClipDTO.name != null ? pathClipDTO.name : "Dolly Path",
                                        pathClipDTO.startTime,
                                        pathClipDTO.endTime
                                    );
                                
                                if (pathClipDTO.distance != null) dolly.setDistance(pathClipDTO.distance);
                                if (pathClipDTO.directionMode != null) {
                                    ParseUtils.setEnumIfValid(pathClipDTO.directionMode, com.director.timeline.model.camera.path.DollyPathClip.DirectionMode.class, "DirectionMode", dolly::setDirectionMode);
                                }
                                if (pathClipDTO.fixedDirection != null) dolly.setFixedDirection(pathClipDTO.fixedDirection.toVec3d());
                                if (pathClipDTO.startPosition != null) dolly.setStartPosition(pathClipDTO.startPosition.toVec3d());
                                if (pathClipDTO.dollyDirection != null) dolly.setDollyDirection(pathClipDTO.dollyDirection.toVec3d());
                                if (pathClipDTO.alignStartToCurrentPosition != null) {
                                    dolly.setAlignStartToCurrentPosition(pathClipDTO.alignStartToCurrentPosition);
                                } else if (pathClipDTO.startPosition != null && pathClipDTO.dollyDirection != null) {
                                    dolly.setAlignStartToCurrentPosition(false);
                                }
                                
                                pathClip = dolly;
                            }
                            case "CRANE" -> {
                                com.director.timeline.model.camera.path.CranePathClip crane = getCranePathClip(pathClipDTO);
                                if (pathClipDTO.craneStartPosition != null) {
                                    crane.setStartPosition(pathClipDTO.craneStartPosition.toVec3d());
                                    if (pathClipDTO.alignStartToCurrentPosition == null) {
                                        crane.setAlignStartToCurrentPosition(false);
                                    }
                                }
                                pathClip = crane;
                            }
                            case "ORTHOGRAPHIC" -> {
                                var ortho = new com.director.timeline.model.camera.path.OrthoPathClip(
                                        pathClipDTO.name != null ? pathClipDTO.name : "Ortho View",
                                        pathClipDTO.startTime,
                                        pathClipDTO.endTime
                                );
                                if (pathClipDTO.orthoProjectionMode != null) {
                                    ParseUtils.setEnumIfValid(pathClipDTO.orthoProjectionMode,
                                            com.director.timeline.model.camera.CameraProjectionMode.class,
                                            "OrthoProjectionMode", ortho::setProjectionMode);
                                }
                                if (pathClipDTO.orthoViewPreset != null) {
                                    ParseUtils.setEnumIfValid(pathClipDTO.orthoViewPreset,
                                            com.director.timeline.model.camera.path.OrthoViewPreset.class,
                                            "OrthoViewPreset", ortho::setViewPreset);
                                }
                                if (pathClipDTO.orthoTargetCenter != null) ortho.setTargetCenter(pathClipDTO.orthoTargetCenter.toVec3d());
                                if (pathClipDTO.orthoYaw != null) ortho.setYaw(pathClipDTO.orthoYaw);
                                if (pathClipDTO.orthoPitch != null) ortho.setPitch(pathClipDTO.orthoPitch);
                                if (pathClipDTO.orthoHalfHeight != null) ortho.setOrthoHalfHeight(pathClipDTO.orthoHalfHeight);
                                if (pathClipDTO.orthoEndHalfHeight != null) ortho.setEndOrthoHalfHeight(pathClipDTO.orthoEndHalfHeight);
                                if (pathClipDTO.orthoFramingPadding != null) ortho.setFramingPadding(pathClipDTO.orthoFramingPadding);
                                if (pathClipDTO.orthoTelephotoFov != null) ortho.setTelephotoFov(pathClipDTO.orthoTelephotoFov);
                                if (pathClipDTO.orthoPullbackDistance != null) ortho.setPullbackDistance(pathClipDTO.orthoPullbackDistance);
                                if (pathClipDTO.orthoSectionNearOffset != null) ortho.setSectionNearOffset(pathClipDTO.orthoSectionNearOffset);
                                if (pathClipDTO.orthoWaterFillEnabled != null) ortho.setWaterSectionFillEnabled(pathClipDTO.orthoWaterFillEnabled);
                                if (pathClipDTO.orthoWaterFillOpacity != null) ortho.setWaterSectionFillOpacity(pathClipDTO.orthoWaterFillOpacity);
                                if (pathClipDTO.orthoManualClipping != null) ortho.setManualClippingPlanes(pathClipDTO.orthoManualClipping);
                                if (pathClipDTO.orthoNearPlane != null) ortho.setNearPlane(pathClipDTO.orthoNearPlane);
                                if (pathClipDTO.orthoFarPlane != null) ortho.setFarPlane(pathClipDTO.orthoFarPlane);
                                if (pathClipDTO.orthoKeyframes != null && !pathClipDTO.orthoKeyframes.isEmpty()) {
                                    List<com.director.timeline.model.camera.path.OrthoPathClip.OrthoKeyframe> loadedKfs = new ArrayList<>();
                                    for (OrthoKeyframeDTO kfDto : pathClipDTO.orthoKeyframes) {
                                        if (kfDto == null) continue;
                                        UUID kfId = kfDto.id != null ? ParseUtils.uuidOrNull(kfDto.id, "OrthoKeyframe.id") : null;
                                        TimelineInterpolation interp = TimelineInterpolation.SMOOTH;
                                        if (kfDto.interpolation != null) {
                                            try {
                                                interp = TimelineInterpolation.valueOf(kfDto.interpolation);
                                            } catch (IllegalArgumentException ignored) {
                                            }
                                        }
                                        loadedKfs.add(new com.director.timeline.model.camera.path.OrthoPathClip.OrthoKeyframe(
                                                kfId,
                                                kfDto.time,
                                                kfDto.targetCenter != null ? kfDto.targetCenter.toVec3d() : net.minecraft.util.math.Vec3d.ZERO,
                                                kfDto.yaw,
                                                kfDto.pitch,
                                                kfDto.orthoHalfHeight,
                                                kfDto.manualClippingPlanes,
                                                kfDto.nearPlane,
                                                kfDto.farPlane,
                                                interp
                                        ));
                                    }
                                    ortho.setKeyframes(loadedKfs);
                                }
                                if (pathClipDTO.orthoAlignedContainerId != null) {
                                    ortho.setAlignedContainerId(ParseUtils.uuidOrNull(pathClipDTO.orthoAlignedContainerId, "orthoAlignedContainerId"));
                                }
                                var bp = ortho.getBlueprintConfig();
                                if (pathClipDTO.blueprintEnabled != null) bp.setEnabled(pathClipDTO.blueprintEnabled);
                                if (pathClipDTO.blueprintShowBorder != null) bp.setShowBorder(pathClipDTO.blueprintShowBorder);
                                if (pathClipDTO.blueprintShowScaleBar != null) bp.setShowScaleBar(pathClipDTO.blueprintShowScaleBar);
                                if (pathClipDTO.blueprintShowNorthArrow != null) bp.setShowNorthArrow(pathClipDTO.blueprintShowNorthArrow);
                                if (pathClipDTO.blueprintShowTitleBlock != null) bp.setShowTitleBlock(pathClipDTO.blueprintShowTitleBlock);
                                if (pathClipDTO.blueprintTheme != null) {
                                    ParseUtils.setEnumIfValid(pathClipDTO.blueprintTheme,
                                            com.director.timeline.model.camera.path.BlueprintOverlayConfig.Theme.class,
                                            "BlueprintTheme", bp::setTheme);
                                }
                                if (pathClipDTO.blueprintTitle != null) bp.setCustomTitle(pathClipDTO.blueprintTitle);
                                if (pathClipDTO.blueprintSubtitle != null) bp.setSubtitle(pathClipDTO.blueprintSubtitle);
                                pathClip = ortho;
                            }
                            default -> throw new IllegalArgumentException("未知的 PathClip 类型: " + pathClipDTO.type);
                        }
                        
                        if (pathClip != null) {
                            pathClip.setEnabled(pathClipDTO.enabled);
                            pathClip.setFollowActorMovement(pathClipDTO.followActorMovement);
                            pathClip.setLookAtActorId(ParseUtils.uuidOrNull(pathClipDTO.lookAtActorId,
                                    "CameraPathClip.lookAtActorId"));
                            if (pathClipDTO.lookAtGroupId != null && !pathClipDTO.lookAtGroupId.isBlank()) {
                                pathClip.setLookAtGroupId(ParseUtils.uuidOrNull(pathClipDTO.lookAtGroupId,
                                        "CameraPathClip.lookAtGroupId"));
                            }
                            if (pathClipDTO.fovOverride != null && Float.isFinite(pathClipDTO.fovOverride)) {
                                pathClip.setFovOverride(pathClipDTO.fovOverride);
                            }
                            if (pathClipDTO.hideClouds != null) {
                                pathClip.setHideClouds(pathClipDTO.hideClouds);
                            }
                            if (!(pathClip instanceof com.director.timeline.model.camera.path.OrthoPathClip)) {
                                if (pathClipDTO.orthoProjectionMode != null) {
                                    ParseUtils.setEnumIfValid(pathClipDTO.orthoProjectionMode,
                                            com.director.timeline.model.camera.CameraProjectionMode.class,
                                            "CameraPathClip.orthoProjectionMode", pathClip::setProjectionMode);
                                }
                                if (pathClipDTO.orthoHalfHeight != null && Float.isFinite(pathClipDTO.orthoHalfHeight)) {
                                    pathClip.setOrthoHalfHeight(pathClipDTO.orthoHalfHeight);
                                }
                            }
                            if (pathClipDTO.motionEasing != null) {
                                ParseUtils.setEnumIfValid(pathClipDTO.motionEasing,
                                        CameraKeyframe.TimeEasing.class, "MotionEasing", pathClip::setMotionEasing);
                            }
                            if (Boolean.TRUE.equals(pathClipDTO.keepLevelHorizon)) {
                                pathClip.setKeepLevelHorizon(true);
                            }
                            if (pathClip instanceof com.director.timeline.model.camera.path.DollyPathClip dollyRestored) {
                                dollyRestored.setEntryYaw(pathClipDTO.entryYaw);
                                dollyRestored.setEntryPitch(pathClipDTO.entryPitch);
                            } else if (pathClip instanceof CranePathClip craneRestored) {
                                craneRestored.setEntryYaw(pathClipDTO.entryYaw);
                                craneRestored.setEntryPitch(pathClipDTO.entryPitch);
                            }
                            restoredTrack.addCameraPathClip(pathClip);
                        }
                    } catch (RuntimeException e) {
                        throw new IllegalArgumentException("恢复轨道 '" + trackDTO.name
                                + "' 的 PathClip '" + pathClipDTO.name + "' 失败", e);
                    }
                }
            }
            
            // 恢复演员轨道 payload
            if (trackDTO.actorTrackPayload != null) {
                try {
                    ActorTrackDTO etDTO = trackDTO.actorTrackPayload;
                    com.director.timeline.model.entity.ActorTrack actorTrack = new com.director.timeline.model.entity.ActorTrack(etDTO.displayName);
                    actorTrack.setEnabled(etDTO.enabled);
                    actorTrack.setColorRgba(etDTO.colorRgba);
                    actorTrack.setSurfaceFollow(etDTO.surfaceFollow);

                    if (etDTO.actorRefId != null) {
                        { UUID actorRefId = ParseUtils.uuidOrNull(etDTO.actorRefId, "ActorTrack.actorRefId"); if (actorRefId != null) actorTrack.setActorRef(new com.director.actor.ActorRef(actorRefId)); }
                    }

                    if (etDTO.binding != null) {
                        EntityBindingDTO bdto = etDTO.binding;
                        com.director.timeline.model.entity.EntityBinding binding = new com.director.timeline.model.entity.EntityBinding();
                        if (bdto.mode != null) {
                            ParseUtils.setEnumIfValid(bdto.mode, com.director.timeline.model.entity.EntityBinding.Mode.class, "Mode", binding::setMode);
                        }
                        if (bdto.targetEntityUuid != null) {
                            ParseUtils.setUuidIfValid(bdto.targetEntityUuid, "binding.setTargetEntityUuid", binding::setTargetEntityUuid);
                        }
                        binding.setTargetPlayerName(bdto.targetPlayerName);
                        if (bdto.entityTypeId != null) binding.setEntityTypeId(bdto.entityTypeId);
                        binding.setPersistent(bdto.persistent);
                        actorTrack.setBinding(binding);
                    }

                    if (etDTO.clips != null) {
                        for (EntityClipDTO cdto : etDTO.clips) {
                            if (cdto == null || cdto.clipType == null) {
                                LOGGER.warn("[TimelineModelPersistence] 跳过演员轨道 {} 中缺少类型的片段", trackDTO.name);
                                skippedActorClips++;
                                continue;
                            }
                            if (!isKnownEntityClipType(cdto.clipType)) {
                                LOGGER.warn("[TimelineModelPersistence] 跳过演员轨道 {} 中未知类型 {} 的片段 {}",
                                        trackDTO.name, cdto.clipType, cdto.name);
                                skippedActorClips++;
                                continue;
                            }
                            try {
                            int previousClipCount = actorTrack.getClipCount();
                            actorTrack.addClip(entityClipFromDTO(cdto));
                            if (actorTrack.getClipCount() == previousClipCount) {
                                throw new IllegalArgumentException("演员轨道 '" + trackDTO.name
                                        + "' 的 EntityClip '" + cdto.name + "' 被拒绝添加或 ID 重复");
                            }
                            } catch (RuntimeException invalidClip) {
                                LOGGER.warn("[TimelineModelPersistence] 跳过演员轨道 {} 中损坏的片段 {}",
                                        trackDTO.name, cdto.name, invalidClip);
                                skippedActorClips++;
                            }
                        }
                    }

                    restoredTrack.setActorTrackPayload(actorTrack);
                    // Actor payload is authoritative; generic deserialized clips cannot edit it.
                    for(var stale:new java.util.ArrayList<>(restoredTrack.getClips()))restoredTrack.removeClip(stale);
                    skippedActorClips += restoreActorWrappers(restoredTrack, recoverTracks);
                } catch (RuntimeException e) {
                    throw new IllegalArgumentException("恢复演员轨道 '" + trackDTO.name + "' 失败", e);
                }
            }

            restoredTrackCount++;
            } catch (RuntimeException invalidTrack) {
                if (!recoverTracks) throw invalidTrack;
                if (track != null && model.getTracks().contains(track)) model.removeTrack(track);
                skippedTrackCount++;
                LOGGER.warn("[TimelineModelPersistence] 跳过损坏轨道 {}",
                        trackDTO == null ? "(null)" : trackDTO.name, invalidTrack);
            }
        }
        }

        com.director.lighting.LightLifecycle.cleanLoadedProject(model);
        model.clearInOut();
        if (dto.inPoint != null) {
            model.setInPoint(dto.inPoint);
        }
        if (dto.outPoint != null) {
            model.setOutPoint(dto.outPoint);
        }
        if (dto.currentTime != null && Float.isFinite(dto.currentTime)) {
            model.setCurrentTime(dto.currentTime);
        }
        
        LOGGER.info("[TimelineModelPersistence] 成功恢复 {} 条轨道", restoredTrackCount);

        // A partial recovery may commit only after its complete source is durably preserved.
        if (skippedTrackCount > 0 || skippedClipKeyframes || skippedActorClips > 0 || skippedAutomationKeyframes) {
            preserveOriginal.run();
        }
        liveModel.commitRestoredState(model, viewportState);
        if (notifyGlobalServices) {
            com.director.client.focus.WorldFocusService.getInstance().onProjectSwitched();
        }
        var duplicateContainerConflicts = liveModel.findDuplicateContainerClipConflicts();
        if (notifyGlobalServices && !duplicateContainerConflicts.isEmpty()) {
            LOGGER.error("[TimelineModelPersistence] 检测到历史工程存在 {} 个容器的重复动画片段冲突，已保留全部数据并暂停冲突容器的动画控制，请手动删除多余片段: {}",
                    duplicateContainerConflicts.size(),
                    duplicateContainerConflicts.keySet());
            com.director.core.container.ContainerStatusFeedback.show(
                    "检测到历史工程中 " + duplicateContainerConflicts.size()
                            + " 个容器存在多个动画片段冲突，已暂停控制直至删除多余片段");
        }
        if (notifyGlobalServices && skippedActorClips > 0) {
            var client = net.minecraft.client.MinecraftClient.getInstance();
            final int count = skippedActorClips;
            if (client != null) client.execute(() -> {
                if (client.player != null) client.player.sendMessage(net.minecraft.text.Text.translatable(
                        "gui.director.timeline.recovered_actor_clips", count), false);
            });
        }
        // 链接重建期间继续保持 suppressed，避免加载动作生成音频片段或事件。
        if (notifyGlobalServices) {
            audioHook.setTimelineModel(liveModel);
        }
        if (notifyGlobalServices && skippedTrackCount > 0) {
            notifyTrackRecovery(skippedTrackCount);
        }
        } finally {
            audioHook.setSuppressAutoCreate(prevSuppress);
        }
    }


    static int restoreActorWrappers(TimelineTrack track, boolean recover) {
        var payload = track.getActorTrackPayload();
        if (payload == null) return 0;
        int skipped = 0;
        for (var entity : new java.util.ArrayList<>(payload.getClips())) {
            com.director.timeline.model.entity.EntityTimelineClip wrapper = null;
            try {
                wrapper = new com.director.timeline.model.entity.EntityTimelineClip(entity, payload.getColorRgba());
                if (!track.addClip(wrapper)) throw new IllegalArgumentException("Actor clip wrapper rejected: " + entity.getName());
            } catch (RuntimeException invalid) {
                if (!recover) throw invalid;
                if (wrapper != null) track.removeClip(wrapper);
                entity.setTimelineClip(null);
                payload.removeClip(entity.getId());
                skipped++;
                LOGGER.warn("Skipping actor clip {} in track {}", entity.getName(), track.getName(), invalid);
            }
        }
        return skipped;
    }

    private static void notifyTrackRecovery(int skipped) {
        var client = net.minecraft.client.MinecraftClient.getInstance();
        if (client != null) client.execute(() -> {
            if (client.player != null) client.player.sendMessage(net.minecraft.text.Text.literal(
                    com.director.i18n.DirectorI18n.translate("gui.director.timeline.recovered_tracks", skipped)), false);
        });
    }

    public static EntityClipDTO entityClipToDTO(EntityClip clip) {
        EntityClipDTO cdto = new EntityClipDTO();
        cdto.id = clip.getId().toString();
        cdto.clipType = clip.getClipType().name();
        cdto.name = clip.getName();
        cdto.sourceOffset = clip.getSourceOffset();
        cdto.sourceLength = clip.getStoredSourceLength();
        cdto.startTime = clip.getStartTime();
        cdto.endTime = clip.getEndTime();
        cdto.muted = clip.isMuted();
        cdto.weight = clip.getWeight();
        cdto.groupBatchId = clip.getGroupBatchId() != null ? clip.getGroupBatchId().toString() : null;

        // 关键帧
        for (com.director.timeline.model.entity.EntityClipKeyframe kf : clip.getKeyframes()) {
            if (kf == null) continue;
            EntityClipKeyframeDTO kfdto = new EntityClipKeyframeDTO();
            kfdto.id = kf.getId().toString();
            kfdto.time = kf.getTime();
            kfdto.interpolation = kf.getInterpolation() != null ? kf.getInterpolation().name() : null;
            kfdto.position = Vec3DTO.from(kf.getPosition());
            kfdto.rotation = Vec3DTO.from(kf.getRotation());
            kfdto.scale = Vec3DTO.from(kf.getScale());
            kfdto.channels = kf.getChannels();
            kfdto.actionType = kf.getActionType() != null ? kf.getActionType().name() : null;
            kfdto.actionSpeed = kf.getActionSpeed();
            kfdto.actionLoop = kf.isActionLoop();
            kfdto.visibility = kf.getVisibility();
            kfdto.active = kf.isActive();
            kfdto.displayName = kf.getDisplayName();
            kfdto.showNameTag = kf.isShowNameTag();
            kfdto.entityType = kf.getEntityType() != null ? kf.getEntityType().name() : null;
            if (kf.getSegmentMotionMode() != com.director.timeline.model.entity.EntityClipKeyframe.SegmentMotionMode.FREE) {
                kfdto.segmentMotionMode = kf.getSegmentMotionMode().name();
            }
            if (!kf.getNavigatedWaypoints().isEmpty()) {
                kfdto.navigatedWaypoints = new ArrayList<>(kf.getNavigatedWaypoints().size());
                for (var wp : kf.getNavigatedWaypoints()) {
                    kfdto.navigatedWaypoints.add(Vec3DTO.from(wp));
                }
                kfdto.navigatedHasClimb = kf.isNavigatedHasClimb();
            }
            cdto.keyframes.add(kfdto);
        }

        // 类型特定字段
        switch (clip) {
            case com.director.timeline.model.entity.EntitySpawnClip sc -> {
                cdto.spawnX = sc.getPosition().x;
                cdto.spawnY = sc.getPosition().y;
                cdto.spawnZ = sc.getPosition().z;
                cdto.yawDeg = sc.getYawDeg();
                cdto.pitchDeg = sc.getPitchDeg();
                cdto.spawnBoneAnimationId = sc.getBoneAnimationId();
                if (sc.getBoneAnimation() != null) cdto.spawnBoneAnimation = entityClipToDTO(sc.getBoneAnimation());
                cdto.spawnBoneAnimationMuted=sc.isBoneAnimationMuted();
                cdto.spawnPreset = writeSpawnPreset(sc.getPreset());
                cdto.spawnSecondaryPreset = writeSpawnPreset(sc.getSecondaryPreset());
                var intervals = new ArrayList<EntityClipDTO>();
                sc.getLookTargets().forEach(look -> intervals.add(entityClipToDTO(look)));
                sc.getStateIntervals().forEach(state -> intervals.add(entityClipToDTO(state)));
                sc.getDialogueIntervals().forEach(dialogue -> intervals.add(entityClipToDTO(dialogue)));
                sc.getActionIntervals().forEach(action -> intervals.add(entityClipToDTO(action)));
                sc.getPoseIntervals().forEach(pose -> intervals.add(entityClipToDTO(pose)));
                if (!intervals.isEmpty()) cdto.spawnIntervals = intervals;
                cdto.setPoseBlend(sc.getBlendSettings());
                cdto.spawnRoll = sc.getRollDeg();
                cdto.spawnScaleX = sc.getScale().x; cdto.spawnScaleY = sc.getScale().y; cdto.spawnScaleZ = sc.getScale().z;
                cdto.visibleOnSpawn = sc.isVisibleOnSpawn();
            }
            case com.director.timeline.model.entity.EntityTransformClip tc -> {
                cdto.transformInterpolation = tc.getInterpolation() != null ? tc.getInterpolation().name() : null;
                cdto.crowdPosition = tc.getCrowdPosition();
                cdto.ensemblePosition = tc.getEnsemblePosition();
                cdto.fromPos = Vec3DTO.from(tc.getFromPos());
                cdto.toPos = Vec3DTO.from(tc.getToPos());
                cdto.fromRot = Vec3DTO.from(tc.getFromRot());
                cdto.toRot = Vec3DTO.from(tc.getToRot());
                cdto.fromScale = Vec3DTO.from(tc.getFromScale());
                cdto.toScale = Vec3DTO.from(tc.getToScale());
                cdto.pathId = tc.getPathId();
                cdto.followPath = tc.isFollowPath();
            }
            case com.director.timeline.model.entity.EntityLookAtClip lc -> {
                cdto.lookAtMode = lc.getMode() != null ? lc.getMode().name() : null;
                cdto.lookAtWorldPoint = Vec3DTO.from(lc.getWorldPoint());
                cdto.lookAtTargetEntityUuid = lc.getTargetEntityUuid() != null ? lc.getTargetEntityUuid().toString() : null;
                cdto.lookAtStrength = lc.getStrength();
                cdto.lookAtFadeIn = lc.getFadeIn();
                cdto.lookAtFadeOut = lc.getFadeOut();
                cdto.gazeSettings=lc.getGazeSettings();
            }
            case com.director.timeline.model.entity.EntityAnimationClip ac -> {
                cdto.animationSource = ac.getSource() != null ? ac.getSource().name() : null;
                cdto.animationId = ac.getAnimationId();
                cdto.animationLoop = ac.isLoop();
                cdto.animationSpeed = ac.getSpeed();
                cdto.crowdSetup = ac.getCrowdSetup();
                cdto.animationEvents=ac.getEvents().stream().map(AnimationEventDTO::from).toList();
                cdto.setPoseBlend(ac.getBlendSettings());
            }
            case com.director.timeline.model.entity.EntityStateClip stc -> {
                cdto.sneaking = stc.getSneakingOverride();
                cdto.sprinting = stc.getSprintingOverride();
                cdto.glowing = stc.getGlowingOverride();
                cdto.invulnerable = stc.getInvulnerableOverride();
                cdto.stateVisibility = stc.getVisibilityOverride();
            }
            case com.director.timeline.model.entity.EntityDialogueClip dc -> {
                cdto.dialogueConfig = dc.getConfig();
            }
            case com.director.timeline.model.entity.EntityActionClip xac -> {
                cdto.actionType = xac.getActionType() != null ? xac.getActionType().name() : null;
                cdto.actionParams.putAll(com.director.actor.prop.PropEventParameters.copy(xac.getParams(), false));
                cdto.triggerOnce = xac.isTriggerOnce();
            }
            case com.director.timeline.model.entity.EntityDespawnClip dc -> cdto.despawnMode = dc.getMode() != null ? dc.getMode().name() : null;
            case com.director.timeline.model.entity.ActorActionClip aac -> {
                cdto.actorActionType = aac.getActionType() != null ? aac.getActionType().name() : null;
                cdto.actorActionIntensity = aac.getIntensity();
                cdto.actorActionLoop = aac.isLoop();
            }
            case com.director.timeline.model.entity.ActorPoseClip pc -> {
                cdto.poseOverrideBody = pc.isOverrideBody();
                cdto.poseOverrideHead = pc.isOverrideHead();
                cdto.poseOverrideArms = pc.isOverrideArms();
                cdto.poseOverrideLegs = pc.isOverrideLegs();
                cdto.poseBodyPitch = pc.getBodyPitch();
                cdto.poseBodyYaw = pc.getBodyYaw();
                cdto.poseBodyRoll = pc.getBodyRoll();
                cdto.poseHeadPitch = pc.getHeadPitch();
                cdto.poseHeadYaw = pc.getHeadYaw();
                cdto.poseLeftArmPitch = pc.getLeftArmPitch();
                cdto.poseLeftArmYaw = pc.getLeftArmYaw();
                cdto.poseLeftArmRoll = pc.getLeftArmRoll();
                cdto.poseRightArmPitch = pc.getRightArmPitch();
                cdto.poseRightArmYaw = pc.getRightArmYaw();
                cdto.poseRightArmRoll = pc.getRightArmRoll();
                cdto.poseLeftLegPitch = pc.getLeftLegPitch();
                cdto.poseRightLegPitch = pc.getRightLegPitch();
            }
            case com.director.timeline.model.entity.ActorRouteClip rc -> {
                for (org.joml.Vector3f waypoint : rc.getWaypoints()) {
                    cdto.routeWaypoints.add(Vec3DTO.from(waypoint));
                }
                cdto.routeInterpolationMode = rc.getInterpolationMode() != null ? rc.getInterpolationMode().name() : null;
                if (rc.isClosed()) {
                    cdto.routeClosed = true;
                }
                cdto.routeLoopMode = rc.getLoopMode() != null ? rc.getLoopMode().name() : null;
                cdto.routeSourcePathId = rc.getSourcePathId() == null ? null : rc.getSourcePathId().toString();
                cdto.routeSmoothTravel = rc.isSmoothTravel();
                if (rc.getEntryTurnSeconds()>0) {
                    cdto.routeEntryYaw=rc.getEntryYaw();
                    cdto.routeEntryTurnSeconds=rc.getEntryTurnSeconds();
                }
                cdto.routeEndpointTurnDuration=rc.getEndpointTurnDuration();
                cdto.routeSpeed = rc.getSpeed();
                cdto.routeAlignRotation = rc.isAlignRotationToRoute();
                cdto.routeJumpStart = rc.getJumpStart();
                cdto.routeJumpDuration = rc.getJumpDuration();
                cdto.routeJumpHeight = rc.getJumpHeight();
            }
            case com.director.timeline.model.entity.ActorRelationClip rel -> {
                cdto.relationTargetActorId = rel.getTargetActorId() != null ? rel.getTargetActorId().toString() : null;
                cdto.relationType = rel.getRelationType() != null ? rel.getRelationType().name() : null;
                cdto.relationDistance = rel.getDistance();
                cdto.relationAngle = rel.getAngle();
                cdto.relationAngularSpeed = rel.getAngularSpeed();
                cdto.relationHeightOffset = rel.getHeightOffset();
                cdto.relationMaintainLookAt = rel.isMaintainLookAt();
                if (Math.abs(rel.getFacingYawOffset()) > 1e-5f) cdto.relationFacingOffset = rel.getFacingYawOffset();
                if (rel.getLookAtPart() != com.director.timeline.model.entity.ActorRelationClip.LookAtPart.EYES) {
                    cdto.relationLookAtPart = rel.getLookAtPart().name();
                }
            }
            default -> {
            }
        }

        return cdto;
    }

    private static EntityClipDTO writeSpawnPreset(com.director.timeline.model.entity.ActorPresetBinding binding) {
        if (binding == null) return null;
        var preset = new EntityClipDTO();
        preset.animationId = binding.animationId();
        preset.animationLoop = binding.loop();
        preset.animationSpeed = binding.speed();
        preset.setPoseBlend(binding.blend());
        return preset;
    }

    private static com.director.timeline.model.entity.ActorPresetBinding readSpawnPreset(EntityClipDTO preset) {
        if (preset == null) return null;
        try {
            var recovered = preset.readPoseBlend();
            if (!recovered.issues().isEmpty()) LOGGER.warn("[TimelineModelPersistence] 已恢复预设混合参数：{}", recovered.issues());
            return new com.director.timeline.model.entity.ActorPresetBinding(preset.animationId,
                    preset.animationLoop == null || preset.animationLoop,
                    preset.animationSpeed == null ? 1 : preset.animationSpeed, recovered.settings());
        } catch (IllegalArgumentException invalid) {
            LOGGER.warn("[TimelineModelPersistence] 已跳过无效演员预设: {}", invalid.getMessage());
            return null;
        }
    }

    @FunctionalInterface
    interface RelationFloatSetter {
        void set(float value);
    }

    static void applyRelationFloat(
            Float value, String field, float min, float max,
            RelationFloatSetter apply, List<String> warnings) {
        if (value == null) return;
        if (!Float.isFinite(value)) {
            LOGGER.warn("[TimelineModelPersistence] 已忽略非有限关系参数 {}={}，保留默认值", field, value);
            if (warnings != null) {
                warnings.add("已忽略无效关系参数 " + field + "=" + value + "，保留默认值");
            }
            return;
        }
        try {
            apply.set(value);
        } catch (IllegalArgumentException invalid) {
            float clamped = Math.clamp(value, min, max);
            apply.set(clamped);
            LOGGER.warn("[TimelineModelPersistence] 关系参数 {}={} 超出范围 [{}, {}]，已夹取为 {}", field, value, min, max, clamped);
            if (warnings != null) {
                warnings.add("关系参数 " + field + "=" + value + " 超出范围，已夹取为 " + clamped);
            }
        }
    }

    private static void restoreSpawnPresets(EntityClipDTO dto, com.director.timeline.model.entity.EntitySpawnClip spawn) {
        var primary = readSpawnPreset(dto.spawnPreset);
        var secondary = readSpawnPreset(dto.spawnSecondaryPreset);
        var warnings = new ArrayList<>(spawn.getLoadWarnings());
        primary = validateLoadedPreset(primary, spawn.getBoneAnimationId(), warnings);
        secondary = validateLoadedPreset(secondary, spawn.getBoneAnimationId(), warnings);
        if (primary != null && secondary != null && secondary.conflictsWith(primary)) {
            // D.1-C: keep the authored secondary — downgrade OVERRIDE→ADDITIVE instead of deleting.
            var blend = secondary.blend();
            float weight = Math.min(0.5f, blend.weight());
            secondary = new com.director.timeline.model.entity.ActorPresetBinding(
                    secondary.animationId(), secondary.loop(), secondary.speed(),
                    new com.director.actor.rig.skeleton.PoseBlendSettings(
                            com.director.actor.rig.skeleton.PoseLayer.BlendMode.ADDITIVE,
                            weight, blend.channels(), blend.allBones(), blend.boneIds(),
                            blend.fadeIn(), blend.fadeOut()));
            warnings.add("第二预设与主预设骨骼冲突，已降级为叠加：" + secondary.animationId());
        }
        spawn.setPreset(primary);
        spawn.setSecondaryPreset(secondary);
        spawn.setLoadWarnings(warnings);
    }

    private static com.director.timeline.model.entity.ActorPresetBinding validateLoadedPreset(
            com.director.timeline.model.entity.ActorPresetBinding binding, String manualId, List<String> warnings) {
        if (binding == null) return null;
        String id = binding.animationId();
        if (com.director.actor.runtime.ActorPresetClock.purpose(id)
                == com.director.actor.animation.AnimationData.Purpose.STATIC_POSE) {
            warnings.add("已移除绑定到动作预设的静态姿态：" + id);
            return null;
        }
        if (id.equals(manualId)) {
            warnings.add("已移除与手工修正层重复的动作预设：" + id);
            return null;
        }
        return binding;
    }

    private static boolean hasUnknownActorClips(TimelineDTO dto) {
        if (dto == null || dto.tracks == null) return false;
        for (TrackDTO track : dto.tracks) {
            if (track == null || track.actorTrackPayload == null || track.actorTrackPayload.clips == null) continue;
            var ids = new java.util.HashSet<java.util.UUID>();
            for (EntityClipDTO clip : track.actorTrackPayload.clips) {
                if (clip == null || clip.clipType == null || !isKnownEntityClipType(clip.clipType)) return true;
                try {
                    EntityClip decoded = entityClipFromDTO(clip);
                    if (!ids.add(decoded.getId())) return true;
                } catch (RuntimeException invalid) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isKnownEntityClipType(String name) {
        try {
            com.director.timeline.model.entity.EntityClipType.valueOf(name);
            return true;
        } catch (IllegalArgumentException unknown) {
            return false;
        }
    }

    public static EntityClip entityClipFromDTO(EntityClipDTO cdto) {
        com.director.timeline.model.entity.EntityClipType clipType =
            com.director.timeline.model.entity.EntityClipType.valueOf(cdto.clipType);
        EntityClip clip = getEntityClip(cdto, clipType);

        // 恢复关键帧
        if (cdto.keyframes != null) {
            for (EntityClipKeyframeDTO kfdto : cdto.keyframes) {
                if (kfdto == null) continue;
                try {
                    var kf = new com.director.timeline.model.entity.EntityClipKeyframe(readEntityId(kfdto.id), kfdto.time);
                    if (kfdto.interpolation != null) {
                        ParseUtils.setEnumIfValid(kfdto.interpolation, com.director.timeline.model.TimelineInterpolation.class, "TimelineInterpolation", kf::setInterpolation);
                    }
                    if (kfdto.position != null) kf.setPosition(kfdto.position.x, kfdto.position.y, kfdto.position.z);
                    if (kfdto.rotation != null) kf.setRotation(kfdto.rotation.x, kfdto.rotation.y, kfdto.rotation.z);
                    if (kfdto.scale != null) kf.setScale(kfdto.scale.x, kfdto.scale.y, kfdto.scale.z);
                    kf.setChannels(kfdto.channels);
                    if (kfdto.actionType != null) {
                        ParseUtils.setEnumIfValid(kfdto.actionType, com.director.timeline.model.entity.EntityKeyframe.ActionType.class, "ActionType", kf::setActionType);
                    }
                    if (kfdto.actionSpeed != null) kf.setActionSpeed(kfdto.actionSpeed);
                    if (kfdto.actionLoop != null) kf.setActionLoop(kfdto.actionLoop);
                    if (kfdto.visibility != null) kf.setVisibility(kfdto.visibility);
                    if (kfdto.active != null) kf.setActive(kfdto.active);
                    if (kfdto.displayName != null) kf.setDisplayName(kfdto.displayName);
                    if (kfdto.showNameTag != null) kf.setShowNameTag(kfdto.showNameTag);
                    if (kfdto.entityType != null) {
                        ParseUtils.setEnumIfValid(kfdto.entityType, com.director.timeline.model.entity.EntityKeyframe.EntityType.class, "EntityType", kf::setEntityType);
                    }
                    if (kfdto.segmentMotionMode != null) {
                        ParseUtils.setEnumIfValid(kfdto.segmentMotionMode, com.director.timeline.model.entity.EntityClipKeyframe.SegmentMotionMode.class, "SegmentMotionMode", kf::setSegmentMotionMode);
                    }
                    if (kfdto.navigatedWaypoints != null && !kfdto.navigatedWaypoints.isEmpty()) {
                        var wps = new ArrayList<org.joml.Vector3f>(kfdto.navigatedWaypoints.size());
                        for (var wpDto : kfdto.navigatedWaypoints) {
                            if (wpDto != null) wps.add(new org.joml.Vector3f(wpDto.x, wpDto.y, wpDto.z));
                        }
                        kf.setNavigatedPath(wps, Boolean.TRUE.equals(kfdto.navigatedHasClimb));
                    }
                    clip.restoreKeyframe(kf);
                } catch (RuntimeException e) {
                    LOGGER.debug("[TimelineModelPersistence] Skip invalid entity clip keyframe at {}: {}",
                            kfdto.time, e.getMessage());
                }
            }
        }

        // 类型特定字段
        switch (clip) {
            case com.director.timeline.model.entity.EntitySpawnClip sc -> {
                if (cdto.spawnX != null && cdto.spawnY != null && cdto.spawnZ != null)
                    sc.setPosition(cdto.spawnX, cdto.spawnY, cdto.spawnZ);
                if (cdto.yawDeg != null) sc.setYawDeg(cdto.yawDeg);
                if (cdto.pitchDeg != null) sc.setPitchDeg(cdto.pitchDeg);
                sc.setBoneAnimationId(cdto.spawnBoneAnimationId);
                if (cdto.spawnBoneAnimation != null && "ANIMATION".equals(cdto.spawnBoneAnimation.clipType)) {
                    try {
                        sc.restoreBoneAnimation((com.director.timeline.model.entity.EntityAnimationClip)
                                entityClipFromDTO(cdto.spawnBoneAnimation));
                    } catch (RuntimeException invalid) {
                        LOGGER.warn("Unable to restore embedded animation for spawn {}; retaining legacy reference", sc.getId(), invalid);
                    }
                }
                sc.setBoneAnimationMuted(Boolean.TRUE.equals(cdto.spawnBoneAnimationMuted));
                cdto.restorePoseBlend(sc);
                restoreSpawnPresets(cdto, sc);
                if (cdto.spawnIntervals != null) {
                    for (var interval : cdto.spawnIntervals) {
                        if (interval == null || interval.clipType == null) continue;
                        try {
                            switch (interval.clipType) {
                                case "LOOK_AT" -> sc.addLookTarget((com.director.timeline.model.entity.EntityLookAtClip) entityClipFromDTO(interval));
                                case "STATE" -> sc.addStateInterval((com.director.timeline.model.entity.EntityStateClip) entityClipFromDTO(interval));
                                case "DIALOGUE" -> sc.addDialogueInterval((com.director.timeline.model.entity.EntityDialogueClip) entityClipFromDTO(interval));
                                case "ACTOR_ACTION" -> sc.addActionInterval((com.director.timeline.model.entity.ActorActionClip) entityClipFromDTO(interval));
                                case "ACTOR_POSE" -> sc.addPoseInterval((com.director.timeline.model.entity.ActorPoseClip) entityClipFromDTO(interval));
                                default -> LOGGER.warn("Unsupported spawn interval type {}", interval.clipType);
                            }
                        } catch (RuntimeException invalid) {
                            LOGGER.warn("Unable to restore spawn interval {}", interval.id, invalid);
                        }
                    }
                }
                if (cdto.spawnRoll != null) sc.setRollDeg(cdto.spawnRoll);
                if (cdto.spawnScaleX != null && cdto.spawnScaleY != null && cdto.spawnScaleZ != null)
                    sc.setScale(cdto.spawnScaleX, cdto.spawnScaleY, cdto.spawnScaleZ);
                if (cdto.visibleOnSpawn != null) sc.setVisibleOnSpawn(cdto.visibleOnSpawn);
            }
            case com.director.timeline.model.entity.EntityTransformClip tc -> {
                if (cdto.transformInterpolation != null) {
                    ParseUtils.setEnumIfValid(cdto.transformInterpolation, com.director.timeline.model.TimelineInterpolation.class, "TimelineInterpolation", tc::setInterpolation);
                }
                tc.setCrowdPosition(cdto.crowdPosition);
                tc.setEnsemblePosition(cdto.ensemblePosition);
                if (cdto.fromPos != null) tc.setFromPos(cdto.fromPos.x, cdto.fromPos.y, cdto.fromPos.z);
                if (cdto.toPos != null) tc.setToPos(cdto.toPos.x, cdto.toPos.y, cdto.toPos.z);
                if (cdto.fromRot != null) tc.setFromRot(cdto.fromRot.x, cdto.fromRot.y, cdto.fromRot.z);
                if (cdto.toRot != null) tc.setToRot(cdto.toRot.x, cdto.toRot.y, cdto.toRot.z);
                if (cdto.fromScale != null) tc.setFromScale(cdto.fromScale.x, cdto.fromScale.y, cdto.fromScale.z);
                if (cdto.toScale != null) tc.setToScale(cdto.toScale.x, cdto.toScale.y, cdto.toScale.z);
                if (cdto.pathId != null) tc.setPathId(cdto.pathId);
                if (cdto.followPath != null) tc.setFollowPath(cdto.followPath);
            }
            case com.director.timeline.model.entity.EntityLookAtClip lc -> {
                if (cdto.lookAtMode != null) {
                    ParseUtils.setEnumIfValid(cdto.lookAtMode, com.director.timeline.model.entity.EntityLookAtClip.TargetMode.class, "TargetMode", lc::setMode);
                }
                if (cdto.lookAtWorldPoint != null) lc.setWorldPoint(cdto.lookAtWorldPoint.x, cdto.lookAtWorldPoint.y, cdto.lookAtWorldPoint.z);
                if (cdto.lookAtTargetEntityUuid != null) {
                    ParseUtils.setUuidIfValid(cdto.lookAtTargetEntityUuid, "lc.setTargetEntityUuid", lc::setTargetEntityUuid);
                }
                if (cdto.lookAtStrength != null) lc.setStrength(cdto.lookAtStrength);
                // Missing fade fields → 0 (legacy instant). Present values restore authored fades.
                if (cdto.lookAtFadeIn != null && Float.isFinite(cdto.lookAtFadeIn) && cdto.lookAtFadeIn >= 0f)
                    lc.setFadeIn(cdto.lookAtFadeIn);
                if (cdto.lookAtFadeOut != null && Float.isFinite(cdto.lookAtFadeOut) && cdto.lookAtFadeOut >= 0f)
                    lc.setFadeOut(cdto.lookAtFadeOut);
                if(cdto.gazeSettings!=null) lc.setGazeSettings(cdto.gazeSettings);
            }
            case com.director.timeline.model.entity.EntityAnimationClip ac -> {
                if (cdto.animationSource != null) {
                    ParseUtils.setEnumIfValid(cdto.animationSource, com.director.timeline.model.entity.EntityAnimationClip.AnimationSource.class, "AnimationSource", ac::setSource);
                }
                if (cdto.animationId != null) ac.setAnimationId(cdto.animationId);
                if (cdto.animationLoop != null) ac.setLoop(cdto.animationLoop);
                if (cdto.animationSpeed != null) ac.setSpeed(cdto.animationSpeed);
                if (cdto.crowdSetup != null) ac.setCrowdSetup(cdto.crowdSetup);
                if(cdto.animationEvents!=null) for(var event:cdto.animationEvents) {
                    if(event==null) continue;
                    try {
                        ac.addEvent(event.toDomain());
                    } catch (IllegalArgumentException | NullPointerException invalid) {
                        LOGGER.warn("[TimelineModelPersistence] 忽略片段 {} 的无效动画事件: {}",
                                ac.getName(), invalid.getMessage());
                    }
                }
                cdto.restorePoseBlend(ac);
            }
            case com.director.timeline.model.entity.EntityStateClip stc -> {
                if (cdto.sneaking != null) stc.setSneaking(cdto.sneaking);
                if (cdto.sprinting != null) stc.setSprinting(cdto.sprinting);
                if (cdto.glowing != null) stc.setGlowing(cdto.glowing);
                if (cdto.invulnerable != null) stc.setInvulnerable(cdto.invulnerable);
                if (cdto.stateVisibility != null) stc.setVisibility(cdto.stateVisibility);
            }
            case com.director.timeline.model.entity.EntityDialogueClip dc -> {
                if (cdto.dialogueConfig != null) dc.setConfig(cdto.dialogueConfig);
            }
            case com.director.timeline.model.entity.EntityActionClip xac -> {
                if (cdto.actionType != null) {
                    ParseUtils.setEnumIfValid(cdto.actionType, com.director.timeline.model.entity.EntityActionClip.ActionType.class, "ActionType", xac::setActionType);
                }
                if (cdto.actionParams != null) xac.setParams(cdto.actionParams);
                if (cdto.triggerOnce != null) xac.setTriggerOnce(cdto.triggerOnce);
            }
            case com.director.timeline.model.entity.EntityDespawnClip dc -> {
                if (cdto.despawnMode != null) {
                    ParseUtils.setEnumIfValid(cdto.despawnMode, com.director.timeline.model.entity.EntityDespawnClip.DespawnMode.class, "DespawnMode", dc::setMode);
                }
            }
            case com.director.timeline.model.entity.ActorActionClip aac -> {
                if (cdto.actorActionType != null) {
                    ParseUtils.setEnumIfValid(cdto.actorActionType, com.director.actor.action.ActorActionType.class, "ActorActionType", aac::setActionType);
                }
                if (cdto.actorActionIntensity != null) aac.setIntensity(cdto.actorActionIntensity);
                if (cdto.actorActionLoop != null) aac.setLoop(cdto.actorActionLoop);
            }
            case com.director.timeline.model.entity.ActorPoseClip pc -> {
                if (cdto.poseOverrideBody != null) pc.setOverrideBody(cdto.poseOverrideBody);
                if (cdto.poseOverrideHead != null) pc.setOverrideHead(cdto.poseOverrideHead);
                if (cdto.poseOverrideArms != null) pc.setOverrideArms(cdto.poseOverrideArms);
                if (cdto.poseOverrideLegs != null) pc.setOverrideLegs(cdto.poseOverrideLegs);
                if (cdto.poseBodyPitch != null) pc.setBodyPitch(cdto.poseBodyPitch);
                if (cdto.poseBodyYaw != null) pc.setBodyYaw(cdto.poseBodyYaw);
                if (cdto.poseBodyRoll != null) pc.setBodyRoll(cdto.poseBodyRoll);
                if (cdto.poseHeadPitch != null) pc.setHeadPitch(cdto.poseHeadPitch);
                if (cdto.poseHeadYaw != null) pc.setHeadYaw(cdto.poseHeadYaw);
                if (cdto.poseLeftArmPitch != null) pc.setLeftArmPitch(cdto.poseLeftArmPitch);
                if (cdto.poseLeftArmYaw != null) pc.setLeftArmYaw(cdto.poseLeftArmYaw);
                if (cdto.poseLeftArmRoll != null) pc.setLeftArmRoll(cdto.poseLeftArmRoll);
                if (cdto.poseRightArmPitch != null) pc.setRightArmPitch(cdto.poseRightArmPitch);
                if (cdto.poseRightArmYaw != null) pc.setRightArmYaw(cdto.poseRightArmYaw);
                if (cdto.poseRightArmRoll != null) pc.setRightArmRoll(cdto.poseRightArmRoll);
                if (cdto.poseLeftLegPitch != null) pc.setLeftLegPitch(cdto.poseLeftLegPitch);
                if (cdto.poseRightLegPitch != null) pc.setRightLegPitch(cdto.poseRightLegPitch);
            }
            case com.director.timeline.model.entity.ActorRouteClip rc -> {
                if (cdto.routeWaypoints != null) {
                    java.util.List<org.joml.Vector3f> points = new java.util.ArrayList<>();
                    for (Vec3DTO point : cdto.routeWaypoints) {
                        if (point != null) {
                            points.add(point.toVector3f());
                        }
                    }
                    rc.setWaypoints(points);
                }
                if (cdto.routeInterpolationMode != null) {
                    ParseUtils.setEnumIfValid(cdto.routeInterpolationMode, com.director.timeline.model.entity.ActorRouteClip.InterpolationMode.class, "InterpolationMode", rc::setInterpolationMode);
                }
                if (Boolean.TRUE.equals(cdto.routeClosed)) {
                    rc.setClosed(true);
                }
                if (cdto.routeLoopMode != null) {
                    ParseUtils.setEnumIfValid(cdto.routeLoopMode, com.director.timeline.model.entity.ActorRouteClip.LoopMode.class, "LoopMode", rc::setLoopMode);
                }
                if (cdto.routeSourcePathId != null) {
                    try { rc.setSourcePathId(java.util.UUID.fromString(cdto.routeSourcePathId)); }
                    catch (IllegalArgumentException invalid) { /* Keep old geometry fallback. */ }
                }
                if (cdto.routeSmoothTravel != null) rc.setSmoothTravel(cdto.routeSmoothTravel);
                if (cdto.routeEntryYaw!=null && cdto.routeEntryTurnSeconds!=null
                        && Float.isFinite(cdto.routeEntryYaw) && Float.isFinite(cdto.routeEntryTurnSeconds)
                        && cdto.routeEntryTurnSeconds>0)
                    rc.setEntryTurn(cdto.routeEntryYaw,cdto.routeEntryTurnSeconds);
                if(cdto.routeEndpointTurnDuration!=null) {
                    float turn=cdto.routeEndpointTurnDuration;
                    if(Float.isFinite(turn) && turn>=0 && turn<=2) rc.setEndpointTurnDuration(turn);
                    else LOGGER.warn("[TimelineModelPersistence] 已忽略无效路径转身时长，保留路线数据");
                }
                if (cdto.routeSpeed != null) rc.setSpeed(cdto.routeSpeed);
                if (cdto.routeAlignRotation != null) rc.setAlignRotationToRoute(cdto.routeAlignRotation);
                if (cdto.routeJumpStart != null) rc.setJumpStart(cdto.routeJumpStart);
                if (cdto.routeJumpDuration != null) rc.setJumpDuration(cdto.routeJumpDuration);
                if (cdto.routeJumpHeight != null) rc.setJumpHeight(cdto.routeJumpHeight);
            }
            case com.director.timeline.model.entity.ActorRelationClip rel -> {
                if (cdto.relationTargetActorId != null) {
                    ParseUtils.setUuidIfValid(cdto.relationTargetActorId, "rel.setTargetActorId", rel::setTargetActorId);
                }
                if (cdto.relationType != null) {
                    ParseUtils.setEnumIfValid(cdto.relationType, com.director.timeline.model.entity.ActorRelationClip.RelationType.class, "RelationType", rel::setRelationType);
                }
                // Soft-load: clamp finite out-of-range values to bounds and record user-visible warnings;
                // non-finite values keep defaults with a warning.
                var relationWarnings = new ArrayList<>(rel.getLoadWarnings());
                applyRelationFloat(cdto.relationDistance, "distance",
                        com.director.timeline.model.entity.ActorRelationClip.MIN_DISTANCE,
                        com.director.timeline.model.entity.ActorRelationClip.MAX_DISTANCE,
                        rel::setDistance, relationWarnings);
                applyRelationFloat(cdto.relationAngle, "angle",
                        com.director.timeline.model.entity.ActorRelationClip.MIN_ANGLE,
                        com.director.timeline.model.entity.ActorRelationClip.MAX_ANGLE,
                        rel::setAngle, relationWarnings);
                applyRelationFloat(cdto.relationAngularSpeed, "angularSpeed",
                        com.director.timeline.model.entity.ActorRelationClip.MIN_ANGULAR_SPEED,
                        com.director.timeline.model.entity.ActorRelationClip.MAX_ANGULAR_SPEED,
                        rel::setAngularSpeed, relationWarnings);
                applyRelationFloat(cdto.relationHeightOffset, "heightOffset",
                        com.director.timeline.model.entity.ActorRelationClip.MIN_HEIGHT_OFFSET,
                        com.director.timeline.model.entity.ActorRelationClip.MAX_HEIGHT_OFFSET,
                        rel::setHeightOffset, relationWarnings);
                if (!relationWarnings.isEmpty()) {
                    rel.setLoadWarnings(relationWarnings);
                }
                if (cdto.relationMaintainLookAt != null) rel.setMaintainLookAt(cdto.relationMaintainLookAt);
                if (cdto.relationFacingOffset != null && Float.isFinite(cdto.relationFacingOffset)) {
                    rel.setFacingYawOffset(Math.clamp(cdto.relationFacingOffset,
                            com.director.timeline.model.entity.ActorRelationClip.MIN_FACING_OFFSET,
                            com.director.timeline.model.entity.ActorRelationClip.MAX_FACING_OFFSET));
                }
                if (cdto.relationLookAtPart != null && !cdto.relationLookAtPart.isBlank()) {
                    try {
                        rel.setLookAtPart(com.director.timeline.model.entity.ActorRelationClip.LookAtPart.valueOf(cdto.relationLookAtPart));
                    } catch (IllegalArgumentException ignored) {
                    }
                }
            }
            default -> {
            }
        }

        return clip;
    }
    private static UUID readEntityId(String value) {
        if (value != null) {
            try {
                return UUID.fromString(value);
            } catch (IllegalArgumentException invalid) {
                LOGGER.warn("[TimelineModelPersistence] 已重新生成无效的演员时间线 ID: {}", value);
            }
        }
        return UUID.randomUUID();
    }

    private static @NotNull EntityClip getEntityClip(EntityClipDTO cdto, EntityClipType clipType) {
        String cname = cdto.name != null ? cdto.name : cdto.clipType;
        UUID id = readEntityId(cdto.id);
        EntityClip clip = switch (clipType) {
            case SPAWN -> new com.director.timeline.model.entity.EntitySpawnClip(id, cname, cdto.startTime, cdto.endTime);
            case TRANSFORM -> new com.director.timeline.model.entity.EntityTransformClip(id, cname, cdto.startTime, cdto.endTime);
            case LOOK_AT -> new com.director.timeline.model.entity.EntityLookAtClip(id, cname, cdto.startTime, cdto.endTime);
            case ANIMATION -> new com.director.timeline.model.entity.EntityAnimationClip(id, cname, cdto.startTime, cdto.endTime);
            case STATE -> new com.director.timeline.model.entity.EntityStateClip(id, cname, cdto.startTime, cdto.endTime);
            case ACTION -> new com.director.timeline.model.entity.EntityActionClip(id, cname, cdto.startTime, cdto.endTime);
            case DESPAWN -> new com.director.timeline.model.entity.EntityDespawnClip(id, cname, cdto.startTime, cdto.endTime);
            case ACTOR_ACTION -> new com.director.timeline.model.entity.ActorActionClip(id, cname, cdto.startTime, cdto.endTime);
            case ACTOR_POSE -> new com.director.timeline.model.entity.ActorPoseClip(id, cname, cdto.startTime, cdto.endTime);
            case ACTOR_ROUTE -> new com.director.timeline.model.entity.ActorRouteClip(id, cname, cdto.startTime, cdto.endTime);
            case ACTOR_RELATION -> new com.director.timeline.model.entity.ActorRelationClip(id, cname, cdto.startTime, cdto.endTime);
            case DIALOGUE -> new com.director.timeline.model.entity.EntityDialogueClip(id, cname, cdto.startTime, cdto.endTime);
        };
        clip.setSourceClock(cdto.sourceOffset == null ? 0 : cdto.sourceOffset, cdto.sourceLength);
        clip.setMuted(cdto.muted);
        clip.setWeight(cdto.weight);
        if (cdto.groupBatchId != null && !cdto.groupBatchId.isBlank()) {
            try {
                clip.setGroupBatchId(UUID.fromString(cdto.groupBatchId));
            } catch (IllegalArgumentException ignored) {
            }
        }
        return clip;
    }

    private static @NotNull OrbitPathClip getOrbitPathClip(PathClipDTO pathClipDTO) {
        net.minecraft.util.math.Vec3d center = pathClipDTO.center != null ? pathClipDTO.center.toVec3d() : net.minecraft.util.math.Vec3d.ZERO;
        float radius = pathClipDTO.radius != null ? pathClipDTO.radius : 10.0f;
        float height = pathClipDTO.height != null ? pathClipDTO.height : 64.0f;

        return new OrbitPathClip(
            pathClipDTO.name != null ? pathClipDTO.name : "Orbit Path",
            pathClipDTO.startTime,
            pathClipDTO.endTime,
            center,
            radius,
            height
        );
    }

    private static AutomationKeyframeDTO toCameraKeyframeDTO(CameraKeyframe ck) {
        AutomationKeyframeDTO kdto = new AutomationKeyframeDTO();
        kdto.type = ck.getType();
        if (ck.getId() != null) {
            kdto.id = ck.getId().toString();
        }
        kdto.name = ck.getName();
        kdto.time = ck.getTime();
        kdto.position = Vec3DTO.from(ck.getPosition());
        kdto.rotation = Vec3DTO.from(ck.getRotation());
        kdto.fov = ck.getFov();
        kdto.nearPlane = ck.getNearPlane();
        kdto.farPlane = ck.getFarPlane();
        kdto.cameraKeyType = ck.getKeyType() != null ? ck.getKeyType().name() : null;
        kdto.cameraSegmentType = ck.getSegmentType() != null ? ck.getSegmentType().name() : null;
        kdto.cameraRotationInterpolation = ck.getRotationInterpolation() != null ? ck.getRotationInterpolation().name() : null;
        kdto.cameraTimeEasing = ck.getTimeEasing() != null ? ck.getTimeEasing().name() : null;
        kdto.bezierInHandle = Vec3DTO.from(ck.getBezierInHandle());
        kdto.bezierOutHandle = Vec3DTO.from(ck.getBezierOutHandle());
        kdto.cameraHandleMode = ck.getHandleMode() != null ? ck.getHandleMode().name() : null;
        kdto.dofEnabled = ck.isDepthOfFieldEnabled();
        kdto.focusDistance = ck.getFocusDistance();
        kdto.aperture = ck.getAperture();
        return kdto;
    }

    private static CameraKeyframe fromCameraKeyframeDTO(AutomationKeyframeDTO kdto) {
        return fromCameraKeyframeDTO(kdto, null);
    }

    /**
     * @param seenIds when non-null, duplicate IDs in the same load scope get a fresh UUID
     *                (never silently replace the earlier object via {@code addAutomationKeyframe}).
     */
    private static CameraKeyframe fromCameraKeyframeDTO(AutomationKeyframeDTO kdto, Set<UUID> seenIds) {
        UUID id = allocateUniqueId(ParseUtils.uuidOrNull(kdto.id, "CameraKeyframe.id"), seenIds, kdto.name, "CameraKeyframe");
        CameraKeyframe ck = new CameraKeyframe(
                id,
                kdto.name != null ? kdto.name : "Camera Keyframe",
                kdto.time);
        if (kdto.position != null) ck.setPosition(new org.joml.Vector3f(kdto.position.x, kdto.position.y, kdto.position.z));
        if (kdto.rotation != null) ck.setRotation(new org.joml.Vector3f(kdto.rotation.x, kdto.rotation.y, kdto.rotation.z));
        if (kdto.fov != null) ck.setFov(kdto.fov);
        if (kdto.nearPlane != null) ck.setNearPlane(kdto.nearPlane);
        if (kdto.farPlane != null) ck.setFarPlane(kdto.farPlane);
        if (kdto.cameraKeyType != null) {
            ParseUtils.setEnumIfValid(kdto.cameraKeyType, CameraKeyframe.KeyType.class, "KeyType", ck::setKeyType);
        }
        if (kdto.cameraSegmentType != null) {
            ParseUtils.setEnumIfValid(kdto.cameraSegmentType, CameraKeyframe.SegmentPathType.class, "SegmentPathType", ck::setSegmentType);
        }
        if (kdto.cameraRotationInterpolation != null) {
            ParseUtils.setEnumIfValid(kdto.cameraRotationInterpolation, CameraKeyframe.RotationInterpolation.class, "RotationInterpolation", ck::setRotationInterpolation);
        }
        if (kdto.cameraTimeEasing != null) {
            ParseUtils.setEnumIfValid(kdto.cameraTimeEasing, CameraKeyframe.TimeEasing.class, "TimeEasing", ck::setTimeEasing);
        }
        if (kdto.bezierInHandle != null) ck.setBezierInHandle(new org.joml.Vector3f(kdto.bezierInHandle.x, kdto.bezierInHandle.y, kdto.bezierInHandle.z));
        if (kdto.bezierOutHandle != null) ck.setBezierOutHandle(new org.joml.Vector3f(kdto.bezierOutHandle.x, kdto.bezierOutHandle.y, kdto.bezierOutHandle.z));
        if (kdto.cameraHandleMode != null) {
            ParseUtils.setEnumIfValid(kdto.cameraHandleMode, CameraKeyframe.HandleMode.class, "HandleMode", ck::setHandleMode);
        }
        ck.setDepthOfFieldEnabled(kdto.dofEnabled);
        if (kdto.focusDistance != null) ck.setFocusDistance(kdto.focusDistance);
        if (kdto.aperture != null) ck.setAperture(kdto.aperture);
        return ck;
    }

    private static UUID allocateUniqueId(UUID preferred, Set<UUID> seenIds, String name, String kind) {
        if (seenIds == null) {
            return preferred;
        }
        UUID id = preferred;
        if (id == null || !seenIds.add(id)) {
            if (id != null) {
                LOGGER.warn("[TimelineModelPersistence] Duplicate {} UUID {} ('{}'); assigning a new identity",
                        kind, id, name);
            }
            do {
                id = UUID.randomUUID();
            } while (!seenIds.add(id));
        }
        return id;
    }

    private static @NotNull CranePathClip getCranePathClip(PathClipDTO pathClipDTO) {
        CranePathClip crane = 
            new CranePathClip(
                pathClipDTO.name != null ? pathClipDTO.name : "Crane Path",
                pathClipDTO.startTime,
                pathClipDTO.endTime
            );

        if (pathClipDTO.heightDelta != null) crane.setHeightDelta(pathClipDTO.heightDelta);
        if (pathClipDTO.alignStartToCurrentPosition != null) crane.setAlignStartToCurrentPosition(pathClipDTO.alignStartToCurrentPosition);
        return crane;
    }

    private static TrackType resolveTrackType(TrackDTO trackDTO) {
        if (trackDTO == null) {
            throw new IllegalArgumentException("轨道 DTO 不能为空");
        }
        if (trackDTO.typeName != null && !trackDTO.typeName.isBlank()) {
            try {
                return TrackType.valueOf(trackDTO.typeName);
            } catch (IllegalArgumentException e) {
                LOGGER.warn("[TimelineModelPersistence] 未知的轨道类型（转入部分恢复保护）: {}", trackDTO.typeName);
                throw new IllegalArgumentException("未知的轨道类型: " + trackDTO.typeName, e);
            }
        }
        // 仅当旧版本缺失 typeName（null 或 blank）时允许兼容推断
        if (looksLikeAudioTrack(trackDTO)) {
            return TrackType.AUDIO;
        }
        return TrackType.CONTAINER;
    }

    private static boolean looksLikeAudioTrack(TrackDTO trackDTO) {
        if (trackDTO == null) {
            return false;
        }
        if (trackDTO.automationKeyframes != null) {
            for (AutomationKeyframeDTO kdto : trackDTO.automationKeyframes) {
                if (kdto != null && "AudioEvent".equals(kdto.type)) {
                    return true;
                }
            }
        }
        if (trackDTO.clips != null) {
            for (ClipDTO clipDTO : trackDTO.clips) {
                if (clipDTO == null || clipDTO.clipKeyframes == null) {
                    continue;
                }
                for (ClipKeyframeDTO ckf : clipDTO.clipKeyframes) {
                    if (ckf != null && ckf.audioVolume != null) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static @NotNull AudioEvent getAudioEvent(AutomationKeyframeDTO kdto, Set<UUID> seenKeyframeIds) {
        String label = (kdto.audioLabel != null && !kdto.audioLabel.isBlank())
                ? kdto.audioLabel
                : (kdto.name != null ? kdto.name : "音频事件");
        String soundId = kdto.audioSoundId != null ? kdto.audioSoundId : "";
        UUID eventId = allocateUniqueId(
                ParseUtils.uuidOrNull(kdto.id, "AudioEvent.id"),
                seenKeyframeIds,
                label,
                "AudioEvent");
        AudioEvent ae = new AudioEvent(eventId, label, soundId, kdto.time);
        ae.setVolume(kdto.audioVolume);
        ae.setPitch(kdto.audioPitch);
        ae.setEnabled(kdto.audioEnabled);
        return ae;
    }

    private static @NotNull TimelineTrack getTimelineTrack(TrackDTO trackDTO, TrackType type) {
        TimelineTrack track;
        if (type == TrackType.AUDIO) {
            AudioTrack audioTrack = new AudioTrack(trackDTO.name);
            if (trackDTO.audioTrackVolume != null && Float.isFinite(trackDTO.audioTrackVolume)) {
                audioTrack.setTrackVolume(trackDTO.audioTrackVolume);
            }
            track = audioTrack;
        } else {
            track = new TimelineTrack(trackDTO.name, type);
        }
        if (trackDTO.id != null) {
            UUID parsedTrackId = ParseUtils.uuidOrNull(trackDTO.id, "TimelineTrack.id");
            if (parsedTrackId != null) {
                track.setId(parsedTrackId);
            }
        }
        if (type == TrackType.CAMERA) {
            if (trackDTO.cameraViewport != null) trackDTO.cameraViewport.applyTo(track.getCameraViewportProfile());
            track.setCameraCutTimes(trackDTO.cameraCutTimes);
            if (trackDTO.cameraDefaultInterpolation != null)
                ParseUtils.setEnumIfValid(trackDTO.cameraDefaultInterpolation, CameraKeyframe.SegmentPathType.class,
                        "CameraDefaultInterpolation", track::setCameraDefaultInterpolation);
        }
        track.setLocked(trackDTO.locked);
        track.setVisible(trackDTO.visible);
        track.setZOrder(trackDTO.zOrder);
        track.setMuted(trackDTO.muted);
        track.setSolo(trackDTO.solo);
        track.setBoundContainerName(trackDTO.boundContainerName);
        track.setBoundContainerId(trackDTO.boundContainerId);
        return track;
    }

    /**
     * 保存 TimelineModel 到文件（按世界）
     *
     * @return 是否成功写入当前存档目录
     */
    public static boolean saveToFile(TimelineModel model, TimelineViewportState viewportState) {
        return saveToFile(model, viewportState, getTimelineFile());
    }

    /** Explicit path entry for tests and world-bound callers that already resolved the target file. */
    public static boolean saveToFile(TimelineModel model, TimelineViewportState viewportState, Path timelineFile) {
        Path absoluteTarget = timelineFile == null ? null : timelineFile.toAbsolutePath().normalize();
        boolean authorizedRecoveredWrite = model != null
                && model.isRecoveredPartialLoad()
                && model.isRecoveredOverwriteAuthorized();
        try {
            if (absoluteTarget == null) {
                LOGGER.debug("[TimelineModelPersistence] 当前无活动存档目录，跳过保存");
                return false;
            }
            if (model != null && model.isRecoveredPartialLoad()) {
                if (!authorizedRecoveredWrite) {
                    LOGGER.warn("[TimelineModelPersistence] Refusing primary save while partial recovery is unconfirmed: {}", absoluteTarget);
                    return false;
                }
                Path bound = model.getRecoveredTimelineFile();
                if (bound != null && !bound.equals(absoluteTarget)) {
                    LOGGER.warn("[TimelineModelPersistence] Refusing recovered overwrite for unbound file {} (bound {})",
                            absoluteTarget, bound);
                    model.revokeRecoveredOverwriteAuthorization();
                    return false;
                }
            }

            // Authorized recovered overwrite may write the bound primary without clearing the guard
            // first (avoids an unprotected window). Guard is cleared only after a successful write.
            if (!authorizedRecoveredWrite) {
                SAVE_GUARD.requireWritable(absoluteTarget);
            }

            if (!Files.exists(absoluteTarget.getParent())) {
                Files.createDirectories(absoluteTarget.getParent());
            }

            TimelineDTO dto = toDTO(model, viewportState);
            String json = GSON.toJson(dto);
            WorldJsonFile.write(absoluteTarget, json);
            if (authorizedRecoveredWrite) {
                // Protection lifts only after a successful write to the bound recovered file.
                model.completeRecoveredOverwrite(absoluteTarget);
            } else {
                com.director.persistence.PersistenceSaveStatus.reportSuccess(
                        com.director.persistence.PersistenceSaveStatus.Domain.TIMELINE,
                        com.director.persistence.PersistenceSaveStatus.SOURCE_TIMELINE);
            }
            return true;
        } catch (IOException e) {
            if (authorizedRecoveredWrite) {
                model.revokeRecoveredOverwriteAuthorization();
            }
            LOGGER.error("[TimelineModelPersistence] 保存时间线数据失败: {}", e.getMessage(), e);
            com.director.persistence.PersistenceSaveStatus.reportFailure(
                    com.director.persistence.PersistenceSaveStatus.Domain.TIMELINE,
                    com.director.persistence.PersistenceSaveStatus.SOURCE_TIMELINE,
                    e.getMessage(), absoluteTarget);
            return false;
        } catch (RuntimeException e) {
            if (authorizedRecoveredWrite) {
                model.revokeRecoveredOverwriteAuthorization();
            }
            throw e;
        }
    }

    /** Clears the write block after a partial recovery has been acknowledged. */
    public static void clearSaveGuard(Path timelineFile) {
        if (timelineFile != null) {
            SAVE_GUARD.loaded(timelineFile);
        }
    }

    /** 查询指定时间线文件当前是否处于 SAVE_GUARD 写保护状态。 */
    public static boolean isSaveGuardBlocked(Path timelineFile) {
        return SAVE_GUARD.isBlocked(timelineFile);
    }

    /** 恢复指定时间线文件的 SAVE_GUARD 状态（供事务回滚或异常退出恢复使用）。 */
    public static void setSaveGuardBlocked(Path timelineFile, boolean blocked) {
        if (timelineFile == null) {
            return;
        }
        if (blocked) {
            SAVE_GUARD.loadFailed(timelineFile);
        } else {
            SAVE_GUARD.loaded(timelineFile);
        }
    }
    
    /**
     * 从文件加载 TimelineModel（按世界）。读取、解析或校验失败会向调用方抛出异常，
     * 不会返回 {@code null} 伪装成“没有存档”。
     */
    public static Instant loadFromFile(TimelineModel model, TimelineViewportState viewportState) {
        Path timelineFile = getTimelineFile();
        if (timelineFile == null) {
            LOGGER.debug("[TimelineModelPersistence] 当前无活动存档目录，跳过加载");
            return null;
        }
        return loadFromFile(model, viewportState, timelineFile);
    }

    /** 显式文件入口，供持久化回归测试在不依赖当前世界目录的情况下验证加载原子性。 */
    public static Instant loadFromFile(TimelineModel model, TimelineViewportState viewportState, Path timelineFile) {
        if (timelineFile != null && timelineFile.getParent() != null) {
            var txOutcome = com.director.persistence.ProjectLoadTransaction.recoverIncompleteTransaction(timelineFile.getParent());
            if (txOutcome == com.director.persistence.ProjectLoadTransaction.RecoveryOutcome.RECOVERY_FAILED) {
                SAVE_GUARD.loadFailed(timelineFile);
                throw new IllegalStateException("未完成的工程切换事务恢复失败，已保留备份并锁定主存档写入: "
                        + timelineFile.getParent().resolve(com.director.persistence.ProjectLoadTransaction.TX_DIR_NAME));
            }
        }
        if (timelineFile == null || !Files.exists(timelineFile)) {
            LOGGER.info("[TimelineModelPersistence] 时间线数据文件不存在，使用默认数据: {}", timelineFile);
            return null;
        }
        try {
            String json = WorldJsonFile.read(timelineFile);
            TimelineDTO dto = GSON.fromJson(json, TimelineDTO.class);

            // ⚠️ 历史问题修复：之前把 “目录修改时间” 放进 fingerprint，会导致关游戏/自动保存后指纹改变，误判并删档。
            // 现在仅做“软校验”：不匹配也不删除，最多记录警告并继续加载（因为文件本身已经按世界隔离）。
            if (dto != null && dto.worldFingerprint != null && !isFingerprintMatch(dto.worldFingerprint)) {
                LOGGER.warn("[TimelineModelPersistence] 世界指纹不匹配（将继续尝试加载，不删除文件）: {}", timelineFile);
            }

            // 提交前读取文件元数据，避免提交后因 stat 失败而把一次成功加载报告为失败。
            Instant lastModified = Files.getLastModifiedTime(timelineFile).toInstant();
            if (hasUnknownActorClips(dto)) {
                Path recoveryCopy = timelineFile.resolveSibling(timelineFile.getFileName()
                        + ".unsupported-clips-" + java.util.UUID.randomUUID() + ".json");
                WorldJsonFile.write(recoveryCopy, json);
                LOGGER.warn("[TimelineModelPersistence] 已保留包含未知演员片段的原始存档: {}", recoveryCopy);
            }
            int persistedSchema = dto != null ? dto.schemaVersion : 0;
            java.util.concurrent.atomic.AtomicBoolean partialRecovery = new java.util.concurrent.atomic.AtomicBoolean();
            restoreDTO(dto, model, viewportState, true, () -> {
                Path recoveryCopy = timelineFile.resolveSibling(timelineFile.getFileName()
                        + ".recovered-tracks-" + java.util.UUID.randomUUID() + ".json");
                try {
                    WorldJsonFile.write(recoveryCopy, json);
                } catch (IOException failure) {
                    throw new UncheckedIOException("Cannot preserve damaged timeline before recovery", failure);
                }
                partialRecovery.set(true);
                LOGGER.warn("[TimelineModelPersistence] 原始轨道存档已保留: {}", recoveryCopy);
            });
            if (partialRecovery.get()) {
                model.markRecoveredPartialLoad(timelineFile);
                // Keep SAVE_GUARD blocked so autosave / schema migration cannot overwrite the primary
                // until a confirmed overwrite write succeeds.
                SAVE_GUARD.loadFailed(timelineFile);
                LOGGER.warn("[TimelineModelPersistence] Partial recovery: primary timeline write blocked until overwrite is confirmed");
                com.director.persistence.PersistenceSaveStatus.reportFailure(
                        com.director.persistence.PersistenceSaveStatus.Domain.TIMELINE,
                        com.director.persistence.PersistenceSaveStatus.SOURCE_TIMELINE,
                        "Partial recovery: primary file write blocked until Save confirms overwrite",
                        timelineFile);
            } else {
                model.clearRecoveryContext();
                SAVE_GUARD.loaded(timelineFile);
                if (persistedSchema < CURRENT_SCHEMA_VERSION) {
                    if (!saveToFile(model, viewportState, timelineFile)) {
                        LOGGER.warn("[TimelineModelPersistence] schema 迁移后未能立即落盘: {}", timelineFile);
                    }
                }
            }
            LOGGER.info("[TimelineModelPersistence] 时间线数据已加载: {}", timelineFile);
            return lastModified;
        } catch (IOException e) {
            SAVE_GUARD.loadFailed(timelineFile);
            throw new UncheckedIOException("读取时间线数据失败: " + timelineFile, e);
        } catch (RuntimeException e) {
            SAVE_GUARD.loadFailed(timelineFile);
            throw e;
        }
    }
    
    /**
     * 检查是否存在保存的数据（当前世界）
     */
    public static boolean hasSavedData() {
        Path primary = getTimelineFile();
        return primary != null && Files.exists(primary);
    }

    /** Exposes the current world timeline path for recovery-guard acknowledgement. */
    public static Path getTimelineFileForGuard() {
        return getTimelineFile();
    }

    private static String getWorldFingerprint() {
        try {
            java.nio.file.Path path = com.director.util.WorldIdentifier.getWorldSavePath();
            if (path != null && Files.exists(path)) {
                // ✅ 仅使用绝对路径作为稳定指纹（目录 mtime 会频繁变化，不适合作为身份）
                return path.toAbsolutePath().toString();
            }
        } catch (Exception e) {
            LOGGER.warn("[TimelineModelPersistence] 获取世界指纹失败: {}", e.getMessage());
        }
        // 退化为 worldId，避免 null
        return WorldIdentifier.getCurrentWorldId();
    }

    private static boolean isFingerprintMatch(String saved) {
        String current = getWorldFingerprint();
        return current != null && current.equals(saved);
    }

    /**
     * 事务式重置当前世界的时间线存档文件，用于“新建动画”或存档重置。
     * 先保留旧文件快照，再原子写入全新空工程，仅成功后才解除对应路径的 SAVE_GUARD。
     *
     * @return 是否成功完成磁盘重置（无活动世界目录时返回 true）
     */
    public static boolean resetForCurrentWorld() {
        return resetProjectFile(getTimelineFile());
    }

    /**
     * 显式路径的事务式工程重置（用户明确授权的新建操作专用受控写入通道）。
     * <ul>
     *   <li>若旧文件存在，先保留 {@code .pre-reset.bak} 可恢复快照；备份失败直接中止，不改动原文件与 SAVE_GUARD。</li>
     *   <li>在暂存状态构造空工程并原子覆盖目标文件；写入失败保留原文件与原 SAVE_GUARD。</li>
     *   <li>仅在磁盘提交成功后，才清除目标路径的 SAVE_GUARD 并上报成功状态。</li>
     * </ul>
     */
    /** Test-only: when TRUE, {@link #resetProjectFile(Path)} returns false without mutating the main file. */
    private static final ThreadLocal<Boolean> FORCE_RESET_PROJECT_FILE_FAILURE = new ThreadLocal<>();

    public static void forceResetProjectFileFailureForTests(Boolean fail) {
        if (fail == null) FORCE_RESET_PROJECT_FILE_FAILURE.remove();
        else FORCE_RESET_PROJECT_FILE_FAILURE.set(fail);
    }

    public static boolean resetProjectFile(Path timelineFile) {
        if (timelineFile == null) {
            return true;
        }
        if (Boolean.TRUE.equals(FORCE_RESET_PROJECT_FILE_FAILURE.get())) {
            LOGGER.warn("[TimelineModelPersistence] 测试注入：拒绝事务式重置时间线主存档（原文件未改动）");
            return false;
        }
        Path absoluteTarget = timelineFile.toAbsolutePath().normalize();
        Path backupPath = absoluteTarget.resolveSibling(absoluteTarget.getFileName() + ".pre-reset.bak");
        return resetProjectFile(absoluteTarget, backupPath);
    }

    static boolean resetProjectFile(Path absoluteTarget, Path preResetBackupPath) {
        try {
            if (absoluteTarget.getParent() != null
                    && com.director.persistence.ProjectLoadTransaction.hasUnresolvedTransactionExcludingOwnReset(absoluteTarget.getParent())) {
                throw new IOException("存在未解决的工程切换恢复点，禁止重置主存档以保护恢复备份: "
                        + absoluteTarget.getParent().resolve(com.director.persistence.ProjectLoadTransaction.TX_DIR_NAME));
            }
            if (Files.exists(absoluteTarget)) {
                if (Files.isDirectory(absoluteTarget)) {
                    throw new IOException("Target timeline path is a directory: " + absoluteTarget);
                }
                byte[] existingBytes = Files.readAllBytes(absoluteTarget);
                com.director.persistence.AtomicFileWriter.write(
                        preResetBackupPath,
                        temporary -> Files.write(temporary, existingBytes));
            }

            TimelineModel emptyDraft = new TimelineModel(new TimelineViewportState(), false);
            emptyDraft.setSuppressPersistenceWrites(true);
            TimelineDTO dto = toDTO(emptyDraft, emptyDraft.getViewportState());
            String json = GSON.toJson(dto);
            WorldJsonFile.write(absoluteTarget, json);

            // 仅在新空工程磁盘提交成功后，才解除该目标路径的 SAVE_GUARD
            SAVE_GUARD.loaded(absoluteTarget);
            com.director.persistence.PersistenceSaveStatus.reportSuccess(
                    com.director.persistence.PersistenceSaveStatus.Domain.TIMELINE,
                    com.director.persistence.PersistenceSaveStatus.SOURCE_TIMELINE);
            LOGGER.info("[TimelineModelPersistence] 已事务式重置时间线存档: {}", absoluteTarget);
            return true;
        } catch (IOException e) {
            LOGGER.error("[TimelineModelPersistence] 事务式重置时间线存档失败（已保留旧工程与写保护）: {}",
                    e.getMessage(), e);
            com.director.persistence.PersistenceSaveStatus.reportFailure(
                    com.director.persistence.PersistenceSaveStatus.Domain.TIMELINE,
                    com.director.persistence.PersistenceSaveStatus.SOURCE_TIMELINE,
                    "Reset failed: " + e.getMessage(), absoluteTarget);
            return false;
        }
    }

    private static Map<String, Object> toStringObjectMap(Map<?, ?> raw) {
        Map<String, Object> result = new HashMap<>();
        for (Map.Entry<?, ?> entry : raw.entrySet()) {
            result.put(String.valueOf(entry.getKey()), entry.getValue());
        }
        return result;
    }

    /**
     * Phase 2.7.4.1-R2：针对 {@link AutomationKeyframeDTO} 的类型感知 Gson TypeAdapterFactory。
     *
     * <ul>
     *   <li>序列化（write）：根据 {@code type} 仅输出公共字段与当前类型专属字段（保留零值与 false 语义），
     *       不输出其他 4 种无关类型的默认 primitive 字段；未知 {@code type} 回退默认委托适配器，绝不静默丢弃。</li>
     *   <li>反序列化（read）：直接委托 Gson 默认适配器，100% 兼容旧格式化 JSON、历史完整字段紧凑 JSON 与新版紧凑 JSON。</li>
     *   <li>作用域严格限于 {@link TimelineModelPersistence#GSON}，不影响任何其他持久化域。</li>
     * </ul>
     */
    private static final class AutomationKeyframeDtoTypeAdapterFactory implements com.google.gson.TypeAdapterFactory {
        @Override
        @SuppressWarnings("unchecked")
        public <T> com.google.gson.TypeAdapter<T> create(Gson gson, com.google.gson.reflect.TypeToken<T> type) {
            if (type.getRawType() != AutomationKeyframeDTO.class) {
                return null;
            }
            com.google.gson.TypeAdapter<AutomationKeyframeDTO> delegate =
                    gson.getDelegateAdapter(this, (com.google.gson.reflect.TypeToken<AutomationKeyframeDTO>) type);
            com.google.gson.TypeAdapter<Vec3DTO> vec3Adapter = gson.getAdapter(Vec3DTO.class);
            return (com.google.gson.TypeAdapter<T>) new com.google.gson.TypeAdapter<AutomationKeyframeDTO>() {
                @Override
                public void write(com.google.gson.stream.JsonWriter out, AutomationKeyframeDTO v) throws IOException {
                    if (v == null) {
                        out.nullValue();
                        return;
                    }
                    if (v.type == null) {
                        delegate.write(out, v);
                        return;
                    }
                    switch (v.type) {
                        case "AudioEvent" -> {
                            out.beginObject();
                            writeCommon(out, v);
                            writeString(out, "audioLabel", v.audioLabel);
                            writeString(out, "audioSoundId", v.audioSoundId);
                            out.name("audioVolume").value(v.audioVolume);
                            out.name("audioPitch").value(v.audioPitch);
                            out.name("audioEnabled").value(v.audioEnabled);
                            out.endObject();
                        }
                        case "CameraKeyframe" -> {
                            out.beginObject();
                            writeCommon(out, v);
                            writeVec3(out, "position", v.position, vec3Adapter);
                            writeVec3(out, "rotation", v.rotation, vec3Adapter);
                            writeFloat(out, "fov", v.fov);
                            writeFloat(out, "nearPlane", v.nearPlane);
                            writeFloat(out, "farPlane", v.farPlane);
                            writeString(out, "cameraKeyType", v.cameraKeyType);
                            writeString(out, "cameraSegmentType", v.cameraSegmentType);
                            writeString(out, "cameraRotationInterpolation", v.cameraRotationInterpolation);
                            writeString(out, "cameraTimeEasing", v.cameraTimeEasing);
                            writeVec3(out, "bezierInHandle", v.bezierInHandle, vec3Adapter);
                            writeVec3(out, "bezierOutHandle", v.bezierOutHandle, vec3Adapter);
                            writeString(out, "cameraHandleMode", v.cameraHandleMode);
                            out.name("dofEnabled").value(v.dofEnabled);
                            writeFloat(out, "focusDistance", v.focusDistance);
                            writeFloat(out, "aperture", v.aperture);
                            out.endObject();
                        }
                        case "TimeKeyframe" -> {
                            out.beginObject();
                            writeCommon(out, v);
                            out.name("worldTimeTicks").value(v.worldTimeTicks);
                            out.name("useNaturalTime").value(v.useNaturalTime);
                            out.name("sunElevation").value(v.sunElevation);
                            out.name("sunAzimuth").value(v.sunAzimuth);
                            writeString(out, "timePathInterpolation", v.timePathInterpolation);
                            writeString(out, "timeAngleInterpolation", v.timeAngleInterpolation);
                            out.endObject();
                        }
                        case "WeatherKeyframe" -> {
                            out.beginObject();
                            writeCommon(out, v);
                            writeString(out, "weatherType", v.weatherType);
                            writeString(out, "weatherInterpolation", v.weatherInterpolation);
                            out.name("rainStrength").value(v.rainStrength);
                            out.name("snowStrength").value(v.snowStrength);
                            writeString(out, "rainType", v.rainType);
                            out.name("rainParticleDensity").value(v.rainParticleDensity);
                            out.name("puddleLevel").value(v.puddleLevel);
                            out.name("thunderStrength").value(v.thunderStrength);
                            out.name("lightningFrequency").value(v.lightningFrequency);
                            out.name("visualOnlyThunder").value(v.visualOnlyThunder);
                            out.name("windStrength").value(v.windStrength);
                            out.name("windDirectionDegrees").value(v.windDirectionDegrees);
                            out.name("stormDarkness").value(v.stormDarkness);
                            out.name("cloudDensity").value(v.cloudDensity);
                            out.name("cloudSpeed").value(v.cloudSpeed);
                            out.name("cloudBrightness").value(v.cloudBrightness);
                            out.name("fogDensity").value(v.fogDensity);
                            writeVec3(out, "fogColor", v.fogColor, vec3Adapter);
                            out.name("tempBias").value(v.tempBias);
                            out.name("humidityBias").value(v.humidityBias);
                            writeString(out, "specialWeatherType", v.specialWeatherType);
                            out.name("specialWeatherIntensity").value(v.specialWeatherIntensity);
                            if (v.ambientParticlePreset != null) {
                                writeString(out, "ambientParticlePreset", v.ambientParticlePreset);
                                if (v.ambientParticleDensity != null) out.name("ambientParticleDensity").value(v.ambientParticleDensity);
                                if (v.ambientParticleWindSpeed != null) out.name("ambientParticleWindSpeed").value(v.ambientParticleWindSpeed);
                                if (v.ambientParticleCustomBox != null) out.name("ambientParticleCustomBox").value(v.ambientParticleCustomBox);
                                writeVec3(out, "ambientBoxCenter", v.ambientBoxCenter, vec3Adapter);
                                writeVec3(out, "ambientBoxSize", v.ambientBoxSize, vec3Adapter);
                            }
                            out.endObject();
                        }
                        case "SeasonKeyframe" -> {
                            out.beginObject();
                            writeCommon(out, v);
                            writeString(out, "seasonType", v.seasonType);
                            out.name("seasonHumidity").value(v.seasonHumidity);
                            out.name("seasonHumiditySet").value(v.seasonHumiditySet);
                            out.name("snowlineHeight").value(v.snowlineHeight);
                            out.name("snowAmount").value(v.snowAmount);
                            out.name("snowThickness").value(v.snowThickness);
                            out.name("freezeStrength").value(v.freezeStrength);
                            writeVec3(out, "grassTint", v.grassTint, vec3Adapter);
                            writeVec3(out, "foliageTint", v.foliageTint, vec3Adapter);
                            writeVec3(out, "skyTint", v.skyTint, vec3Adapter);
                            writeVec3(out, "fogTint", v.fogTint, vec3Adapter);
                            writeVec3(out, "lightTint", v.lightTint, vec3Adapter);
                            writeString(out, "seasonInterpolation", v.seasonInterpolation);
                            out.endObject();
                        }
                        default -> delegate.write(out, v);
                    }
                }

                @Override
                public AutomationKeyframeDTO read(com.google.gson.stream.JsonReader in) throws IOException {
                    return delegate.read(in);
                }

                private void writeCommon(com.google.gson.stream.JsonWriter out, AutomationKeyframeDTO v) throws IOException {
                    out.name("type").value(v.type);
                    writeString(out, "id", v.id);
                    writeString(out, "name", v.name);
                    out.name("time").value(v.time);
                }

                private void writeString(com.google.gson.stream.JsonWriter out, String key, String value) throws IOException {
                    if (value != null) {
                        out.name(key).value(value);
                    }
                }

                private void writeFloat(com.google.gson.stream.JsonWriter out, String key, Float value) throws IOException {
                    if (value != null) {
                        out.name(key).value(value);
                    }
                }

                private void writeVec3(com.google.gson.stream.JsonWriter out, String key, Vec3DTO value,
                                       com.google.gson.TypeAdapter<Vec3DTO> adapter) throws IOException {
                    if (value != null) {
                        out.name(key);
                        adapter.write(out, value);
                    }
                }
            };
        }
    }
}
