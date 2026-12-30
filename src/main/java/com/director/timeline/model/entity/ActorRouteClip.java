package com.director.timeline.model.entity;

import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class ActorRouteClip extends EntityClip {
    public enum InterpolationMode {
        /** 折线：锚点之间直线连接 */
        LINEAR,
        /** 平滑：每段使用 smoothstep 缓入缓出 */
        SMOOTH,
        /** Catmull-Rom 样条：经过所有锚点的平滑曲线 */
        CATMULL_ROM
    }

    public enum LoopMode {
        ONCE,
        LOOP,
        PING_PONG
    }

    private java.util.UUID sourcePathId;
    public java.util.UUID getSourcePathId() { return sourcePathId; }
    public void setSourcePathId(java.util.UUID id) { sourcePathId = id; samplingChanged(); }
    private com.director.actor.path.ActorPathDefinition sourcePath() {
        return sourcePathId == null ? null : com.director.actor.path.ActorPathLibraryManager.getPath(sourcePathId);
    }
    private final List<Vector3f> waypoints = new ArrayList<>();
    private InterpolationMode interpolationMode = InterpolationMode.LINEAR;
    private boolean closed = false;
    private LoopMode loopMode = LoopMode.ONCE;
    private boolean smoothTravel;
    public boolean isSmoothTravel() { return smoothTravel; }
    public void setSmoothTravel(boolean value) { smoothTravel = value; samplingChanged(); }
    private float entryYaw,entryTurnSeconds;
    public float getEntryYaw() { return entryYaw; }
    public float getEntryTurnSeconds() { return entryTurnSeconds; }
    public void setEntryTurn(float yaw,float seconds) {
        if (!Float.isFinite(yaw) || !Float.isFinite(seconds) || seconds<0)
            throw new IllegalArgumentException("无效的路径起始朝向");
        entryYaw=yaw;
        entryTurnSeconds=seconds;
        samplingChanged();
    }

    private float endpointTurnDuration;
    public float getEndpointTurnDuration() { return endpointTurnDuration; }
    public void setEndpointTurnDuration(float value) {
        if(!Float.isFinite(value) || value<0 || value>2) throw new IllegalArgumentException("转身时长必须为 0–2 秒");
        endpointTurnDuration=value;
        samplingChanged();
    }
    public boolean hasEndpointTurns() { return loopMode==LoopMode.PING_PONG && endpointTurnDuration>0; }
    private float speed = 2.0f;
    private boolean alignRotationToRoute = true;
    private float jumpStart;
    private float jumpDuration = 0.5f;
    private float jumpHeight;
    private long terrainRevision;
    private String terrainWarning = "";

    public float getJumpStart() { return jumpStart; }
    public void setJumpStart(float value) { jumpStart = Float.isFinite(value) ? Math.max(0, value) : 0; samplingChanged(); }
    public float getJumpDuration() { return jumpDuration; }
    public void setJumpDuration(float value) { jumpDuration = Float.isFinite(value) ? Math.max(0.1f, Math.min(0.8f, value)) : 0.5f; samplingChanged(); }
    public float getJumpHeight() { return jumpHeight; }
    public void setJumpHeight(float value) { jumpHeight = Float.isFinite(value) ? Math.max(0, Math.min(1.25f, value)) : 0; samplingChanged(); }
    public long getTerrainRevision() { return terrainRevision; }
    public void refreshTerrain() { terrainRevision++; terrainWarning = ""; }
    public String getTerrainWarning() { return terrainWarning; }
    public void setTerrainWarning(String warning) { terrainWarning = warning == null ? "" : warning; }

    public ActorRouteClip(String name, float startTime, float endTime) {
        this(java.util.UUID.randomUUID(), name, startTime, endTime);
    }

    public ActorRouteClip(java.util.UUID id, String name, float startTime, float endTime) {
        super(id, name, startTime, endTime);
    }

    @Override
    public EntityClipType getClipType() {
        return EntityClipType.ACTOR_ROUTE;
    }

    @Override
    public TimelineClipVisualType getVisualType() {
        return TimelineClipVisualType.CURVE;
    }

    public List<Vector3f> getWaypoints() {
        var source = sourcePath();
        return source == null ? Collections.unmodifiableList(waypoints) : source.getWaypoints();
    }

    /** Local store only (ignores shared library binding). Used by legacy project path compat. */
    public List<Vector3f> getLocalWaypoints() {
        return Collections.unmodifiableList(waypoints);
    }

    public InterpolationMode getLocalInterpolationMode() {
        return interpolationMode;
    }

    public boolean isLocalClosed() {
        return closed;
    }

    public void setWaypoints(List<Vector3f> points) {
        List<Vector3f> copy = new ArrayList<>();
        if (points != null) for (Vector3f point : points) {
            if (point != null && point.isFinite()) copy.add(new Vector3f(point));
        }
        refreshTerrain();
        waypoints.clear();
        waypoints.addAll(copy);
        samplingChanged();
    }

    public void addWaypoint(float x, float y, float z) {
        if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)) return;
        refreshTerrain();
        waypoints.add(new Vector3f(x, y, z));
        samplingChanged();
    }

    public void setWaypoint(int index, float x, float y, float z) {
        if (!Float.isFinite(x) || !Float.isFinite(y) || !Float.isFinite(z)) return;
        if (index < 0 || index >= waypoints.size()) {
            return;
        }
        waypoints.get(index).set(x, y, z);
        refreshTerrain();
        samplingChanged();
    }

    public void removeWaypoint(int index) {
        if (index >= 0 && index < waypoints.size()) {
            waypoints.remove(index);
            refreshTerrain();
            samplingChanged();
        }
    }

    public InterpolationMode getInterpolationMode() {
        var source = sourcePath();
        return source == null ? interpolationMode : source.getInterpolationMode();
    }

    public void setInterpolationMode(InterpolationMode interpolationMode) {
        refreshTerrain();
        this.interpolationMode = interpolationMode != null ? interpolationMode : InterpolationMode.LINEAR;
        samplingChanged();
    }

    public boolean isClosed() {
        var source = sourcePath();
        boolean raw = source == null ? closed : source.isClosed();
        return raw && getWaypoints().size() >= 3;
    }

    public void setClosed(boolean closed) {
        if (this.closed != closed) {
            refreshTerrain();
            this.closed = closed;
            samplingChanged();
        }
    }

    public LoopMode getLoopMode() {
        return loopMode;
    }

    public void setLoopMode(LoopMode loopMode) {
        this.loopMode = loopMode != null ? loopMode : LoopMode.ONCE;
        samplingChanged();
    }

    public float getSpeed() {
        return speed;
    }

    public void setSpeed(float speed) {
        this.speed = Float.isFinite(speed) ? Math.max(0.05f, Math.min(20f, speed)) : 2f;
        samplingChanged();
    }

    public boolean isAlignRotationToRoute() {
        return alignRotationToRoute;
    }

    public void setAlignRotationToRoute(boolean alignRotationToRoute) {
        this.alignRotationToRoute = alignRotationToRoute;
        samplingChanged();
    }
}
