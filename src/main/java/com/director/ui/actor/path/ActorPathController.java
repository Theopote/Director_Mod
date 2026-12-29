package com.director.ui.actor.path;

import com.director.actor.path.ActorPathDefinition;
import com.director.actor.path.ActorPathLibraryManager;
import com.director.client.gizmo.GizmoInteractionController;
import com.director.client.gizmo.GizmoManager;
import com.director.client.gizmo.GizmoType;
import com.director.client.input.DirectorInputSystem;
import com.director.core.DirectorServices;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.entity.ActorRouteClip;
import com.director.timeline.model.entity.EntityTimelineClip;
import com.director.timeline.playback.entity.ActorRouteSampler;
import com.director.ui.actor.selection.ActorSelectionHub;
import imgui.ImGui;
import net.minecraft.client.MinecraftClient;
import net.minecraft.util.hit.BlockHitResult;
import net.minecraft.util.hit.HitResult;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;

public final class ActorPathController {
    private static final Logger LOGGER = LoggerFactory.getLogger(ActorPathController.class);
    private static final ActorPathController INSTANCE = new ActorPathController();

    private static final int MAX_PATH_POINTS = 2048;
    private static final double MIN_SAMPLE_DISTANCE_SQ = 0.25;
    private static final double ANCHOR_PICK_BASE_RADIUS = 0.35;
    private static final double ANCHOR_PICK_DISTANCE_SCALE = 0.006;
    private static final double ANCHOR_BOX_HALF_SIZE = 0.12;
    private static final double GIZMO_SYNC_EPSILON_SQ = 1.0e-8;
    private static final double GROUND_STROKE_MOVE_SQ = 0.04; // ~0.2 blocks → treat as drag not click
    private static final double INSERT_PREVIEW_PICK_RADIUS = 1.25;
    private static final double CLOSE_LOOP_SNAP_RADIUS_SQ = 0.64; // ~0.8 blocks from anchor 0 -> snap-close loop
    private static final long DOUBLE_CLICK_FINISH_MS = 350L;
    private static final com.director.actor.path.ActorCollisionDimensions GROUND_AUTHORING_DIMS =
            new com.director.actor.path.ActorCollisionDimensions(0.6, 1.8);

    /** Anchor: right-click places control points. Ground draw: left-drag paints on block tops. */
    public enum DrawMode { ANCHOR, GROUND_DRAW }

    private final List<Vec3d> pathPoints = new ArrayList<>();
    private final ActorPathGroundStroke groundStroke = new ActorPathGroundStroke();

    private boolean active = false;
    private boolean drawing = false;
    private boolean lastLeftMouseDown = false;
    private boolean lastRightMouseDown = false;
    private boolean lastDeleteDown = false;
    private DrawMode drawMode = DrawMode.ANCHOR;
    private boolean snapAnchorsToGround = true;

    private int selectedAnchorIndex = -1;
    private boolean wholePathSelected = false;
    private int hoveredAnchorIndex = -1;
    private ActorPathAnchorInsert.Site insertPreview;
    private boolean insertArmed;
    private Vec3d lastGizmoPosition = null;
    private ActorRouteClip.InterpolationMode interpolationMode = ActorRouteClip.InterpolationMode.CATMULL_ROM;
    private boolean closedPath = false;
    private boolean lastEnterDown = false;
    private long lastEmptyLeftClickMs = 0L;

    /** 正在编辑的库路径；null 表示正在绘制新路径 */
    private UUID editingLibraryPathId = null;
    private ActorRouteClip editingClip = null;
    private boolean anchorDragDirty;
    private boolean anchorDragActive;
    private List<Vec3d> dragBeforePoints;
    private UUID dragActorId;
    private TimelineModel dragModel;
    private com.director.ui.actor.edit.ActorGestureContext dragContext;
    private float dragTime;
    private int dragAnchorIndex;
    private boolean dragWholePath;
    private ActorPathEditing.Target editingTarget;
    private com.director.actor.path.ActorPathLibrary editingLibrary;
    private boolean lastEscapeDown;
    private String lastError = "";
    public String getLastError() { return lastError; }
    public boolean isLibraryEditing() { return editingLibraryPathId != null; }
    public boolean isRouteEditing() { return editingClip != null; }
    public boolean isReadOnly() { return isEditingLocked(); }
    public boolean canRemoveSelectedAnchor() {
        return selectedAnchorIndex >= 0 && selectedAnchorIndex < pathPoints.size()
                && (editingTarget == null || pathPoints.size() > 2) && !isEditingLocked();
    }

    public boolean canInsertAnchor() {
        return pathPoints.size() >= 2 && pathPoints.size() < MAX_PATH_POINTS && !isEditingLocked();
    }

    public int getHoveredAnchorIndex() {
        return hoveredAnchorIndex;
    }

    public ActorPathAnchorInsert.Site getInsertPreview() {
        return insertPreview;
    }

    private int geometryRevision;
    private int lengthCacheRevision = -1;
    private float lengthCacheBlocks;

    private void bumpGeometry() {
        geometryRevision++;
    }

    public float getCurveLengthBlocks() {
        if (pathPoints.size() < 2) return 0f;
        if (lengthCacheRevision == geometryRevision) return lengthCacheBlocks;
        lengthCacheBlocks = ActorRouteSampler.computeCurveLength(getWaypointVectors(), interpolationMode, isClosedPath());
        lengthCacheRevision = geometryRevision;
        return lengthCacheBlocks;
    }

    public boolean isClosedPath() {
        return closedPath && pathPoints.size() >= 3;
    }

    public boolean canToggleClosedPath() {
        return pathPoints.size() >= 3 && !isEditingLocked();
    }

    public void setClosedPath(boolean closed) {
        boolean next = closed && pathPoints.size() >= 3;
        if (next == this.closedPath || isEditingLocked()) return;
        cancelAnchorDrag();
        this.closedPath = next;
        bumpGeometry();
        if (!syncDraftToStorage()) {
            reloadEditingSource();
        }
    }

    public boolean isWholePathSelected() {
        return wholePathSelected && !pathPoints.isEmpty();
    }

    /** 整体选中当前路径，在包围盒中心显示平移 Gizmo 以整体移动所有航点。 */
    public void selectWholePath() {
        if (pathPoints.isEmpty()) {
            clearAnchorSelection();
            return;
        }
        cancelAnchorDrag();
        selectedAnchorIndex = -1;
        wholePathSelected = true;
        showGizmoForWholePath();
    }

    /** 整体平移所有航点（由 Gizmo 拖拽驱动，松手时合并为单条 Undo/Redo 命令）。 */
    public boolean translateAllAnchors(Vec3d delta) {
        if (delta == null || !Double.isFinite(delta.x) || !Double.isFinite(delta.y) || !Double.isFinite(delta.z)
                || pathPoints.isEmpty() || isEditingLocked()) {
            return false;
        }
        if (GizmoManager.get().isDraggingHandle() && !isAnchorDragCurrent()) return false;
        if (delta.lengthSquared() < 1.0e-12) return true;
        for (int i = 0; i < pathPoints.size(); i++) {
            pathPoints.set(i, pathPoints.get(i).add(delta));
        }
        bumpGeometry();
        drawing = !pathPoints.isEmpty();
        if (anchorDragActive) {
            anchorDragDirty = true;
            return true;
        }
        return syncDraftToStorage();
    }

    public String editingPathDisplayName() {
        if (editingLibraryPathId != null) {
            var path = ActorPathLibraryManager.getPath(editingLibraryPathId);
            if (path != null) return path.getName();
        }
        if (editingClip != null) return editingClip.getName();
        return ActorPathEditAvailability.text("gui.director.actor.path.draft_name", "Path draft");
    }

    private SuspendedDraft suspendedDraft;
    private java.nio.file.Path draftFile;
    private String savedDraftJson;
    private final java.util.Map<java.nio.file.Path, StoredDraft> memoryDrafts = new java.util.LinkedHashMap<>(16, .75f, true) {
        @Override protected boolean removeEldestEntry(java.util.Map.Entry<java.nio.file.Path, StoredDraft> entry) {
            if (size() <= 16) return false;
            LOGGER.warn("[ActorPath] 草稿内存缓存已满，释放最久未使用的未落盘草稿 {}", entry.getKey());
            return true;
        }
    };
    private boolean draftFailureNotified;

    private void reportDraftFailure() {
        lastError = com.director.i18n.DirectorI18n.translate("gui.director.actor.path.draft_save_failed");
        if (draftFailureNotified) return;
        draftFailureNotified = true;
        var client = MinecraftClient.getInstance();
        if (client != null && client.player != null) {
            client.player.sendMessage(net.minecraft.text.Text.literal(lastError), false);
        }
    }
    private static final class StoredDraft {
        final List<Vector3f> points;
        final ActorRouteClip.InterpolationMode interpolation;
        boolean closed;
        StoredDraft(List<Vector3f> points, ActorRouteClip.InterpolationMode interpolation) {
            this.points = points;
            this.interpolation = interpolation;
        }
        List<Vector3f> points() { return points; }
        ActorRouteClip.InterpolationMode interpolation() { return interpolation; }
        boolean closed() { return closed; }
        StoredDraft withClosed(boolean value) { this.closed = value; return this; }
    }

    private void saveLocalDraft() {
        if (draftFile == null) {
            if (editingTarget == null && !pathPoints.isEmpty()) reportDraftFailure();
            return;
        }
        try {
            // Existing paths persist through their editing target; this file holds new, unsaved paths only.
            if (editingTarget != null || pathPoints.isEmpty()) {
                java.nio.file.Files.deleteIfExists(draftFile);
                savedDraftJson = null;
                memoryDrafts.remove(draftFile);
                return;
            }
            StoredDraft draft = new StoredDraft(getWaypointVectors(), interpolationMode).withClosed(isClosedPath());
            validateDraftPoints(draft.points(), draft.interpolation());
            String json = new com.google.gson.Gson().toJson(draft);
            memoryDrafts.put(draftFile, draft);
            if (!json.equals(savedDraftJson)) {
                com.director.persistence.WorldJsonFile.write(draftFile, json);
                savedDraftJson = json;
                draftFailureNotified = false;
            }
            memoryDrafts.remove(draftFile); // Only failed writes need the bounded in-memory fallback.
        } catch (java.io.IOException | RuntimeException failure) {
            LOGGER.warn("[ActorPath] 无法保存路径草稿", failure);
            reportDraftFailure();
        }
    }

    private boolean loadLocalDraft() {
        boolean fromDisk = false;
        try {
            var worldPath = com.director.util.WorldIdentifier.getWorldSavePath();
            draftFile = worldPath == null ? null : worldPath.resolve("director/actor-path-draft.json");
            savedDraftJson = null;
            if (draftFile == null) return false;
            StoredDraft draft = memoryDrafts.get(draftFile);
            String json = null;
            if (draft == null) {
                if (!java.nio.file.Files.exists(draftFile)) return false;
                fromDisk = true;
                json = com.director.persistence.WorldJsonFile.read(draftFile);
                draft = new com.google.gson.Gson().fromJson(json, StoredDraft.class);
            }
            if (draft == null) throw new IllegalArgumentException("Missing path draft");
            validateDraftPoints(draft.points(), draft.interpolation());
            for (Vector3f point : draft.points()) pathPoints.add(new Vec3d(point.x, point.y, point.z));
            interpolationMode = draft.interpolation();
            closedPath = draft.closed() && pathPoints.size() >= 3;
            drawing = !pathPoints.isEmpty();
            savedDraftJson = json;
            return drawing;
        } catch (java.io.IOException | RuntimeException failure) {
            LOGGER.warn("[ActorPath] 无法恢复路径草稿", failure);
            if (!fromDisk && draftFile != null && memoryDrafts.remove(draftFile) != null) {
                boolean recovered = loadLocalDraft();
                if (!recovered) reportDraftFailure();
                return recovered;
            }
            reportDraftFailure();
            if (fromDisk && draftFile != null) {
                try {
                    if (java.nio.file.Files.exists(draftFile)) {
                        java.nio.file.Files.move(draftFile, draftFile.resolveSibling(
                                draftFile.getFileName() + ".damaged-" + java.util.UUID.randomUUID()));
                    }
                } catch (java.io.IOException backupFailure) {
                    LOGGER.warn("[ActorPath] 无法保留损坏草稿", backupFailure);
                    draftFile = null;
                }
            }
            return false;
        }
    }

    static void validateDraftPoints(List<Vector3f> points, ActorRouteClip.InterpolationMode interpolation) {
        if (points == null || points.size() > 8192 || interpolation == null
                || points.stream().anyMatch(point -> point == null || !point.isFinite())) {
            throw new IllegalArgumentException("Invalid path draft");
        }
    }

    private net.minecraft.client.world.ClientWorld activeDraftWorld;

    private record SuspendedDraft(java.lang.ref.WeakReference<net.minecraft.client.world.ClientWorld> world,
                                  List<Vec3d> points, ActorRouteClip.InterpolationMode interpolation, boolean closed) {}

    private ActorPathController() {
    }

    public static ActorPathController getInstance() {
        return INSTANCE;
    }

    public void activate() {
        active = true;
        resetTransientInputState();
        beginNewDraft();
        MinecraftClient client = MinecraftClient.getInstance();
        activeDraftWorld = client == null ? null : client.world;
        if (suspendedDraft != null && client != null && client.world != null
                && suspendedDraft.world().get() == client.world) {
            pathPoints.addAll(suspendedDraft.points());
            interpolationMode = suspendedDraft.interpolation();
            closedPath = suspendedDraft.closed() && pathPoints.size() >= 3;
            drawing = true;
        } else if (!loadLocalDraft()) {
            tryLoadSelectedRouteClip();
        }
        suspendedDraft = null;
        if (draftFile == null && !draftFailureNotified) {
            var worldPath = com.director.util.WorldIdentifier.getWorldSavePath();
            draftFile = worldPath == null ? null : worldPath.resolve("director/actor-path-draft.json");
        }
        if (!draftFailureNotified) lastError = "";
        LOGGER.info("[ActorPath] Activated");
    }

    public void deactivate() {
        cancelAnchorDrag();
        saveLocalDraft();
        if (active && editingTarget == null && !pathPoints.isEmpty() && activeDraftWorld != null) {
            suspendedDraft = new SuspendedDraft(new java.lang.ref.WeakReference<>(activeDraftWorld),
                    List.copyOf(pathPoints), interpolationMode, isClosedPath());
        }
        active = false;
        activeDraftWorld = null;
        clearGizmo();
        resetState();
        LOGGER.info("[ActorPath] Deactivated");
    }

    public boolean isActive() {
        return active;
    }

    public List<Vec3d> getAnchorPositions() {
        return Collections.unmodifiableList(pathPoints);
    }

    public List<Vector3f> getWaypointVectors() {
        List<Vector3f> vectors = new ArrayList<>(pathPoints.size());
        for (Vec3d point : pathPoints) {
            vectors.add(new Vector3f((float) point.x, (float) point.y, (float) point.z));
        }
        return vectors;
    }

    public int getSelectedAnchorIndex() {
        return selectedAnchorIndex;
    }

    public UUID getEditingLibraryPathId() {
        return editingLibraryPathId;
    }

    public Vec3d getAnchorPosition(int index) {
        if (index < 0 || index >= pathPoints.size()) {
            return null;
        }
        return pathPoints.get(index);
    }

    public boolean setAnchorPosition(int index, Vec3d position) {
        if (index < 0 || index >= pathPoints.size() || position == null
                || !Float.isFinite((float) position.x) || !Float.isFinite((float) position.y)
                || !Float.isFinite((float) position.z) || isEditingLocked()) return false;
        if (GizmoManager.get().isDraggingHandle() && !isAnchorDragCurrent()) return false;
        if (position.equals(pathPoints.get(index))) return true;
        pathPoints.set(index, position);
        bumpGeometry();
        drawing = !pathPoints.isEmpty();
        if (anchorDragActive) { anchorDragDirty = true; return true; }
        return syncDraftToStorage();
    }

    boolean beginAnchorDrag() {
        if (com.director.export.video.VideoExportManager.getInstance().rejectDragDuringExport()) return false;
        boolean whole = isWholePathSelected();
        boolean single = selectedAnchorIndex >= 0 && selectedAnchorIndex < pathPoints.size();
        if (!active || isEditingLocked() || (!whole && !single)) return false;
        dragModel = DirectorServices.get().containerTimeline().getTimelineModel();
        if (dragModel == null) return false;
        dragBeforePoints = List.copyOf(pathPoints);
        dragActorId = ActorSelectionHub.getSelectedActorId();
        dragContext=new com.director.ui.actor.edit.ActorGestureContext(dragModel);
        dragTime = dragModel.getCurrentTime();
        dragAnchorIndex = selectedAnchorIndex;
        dragWholePath = whole;
        editingLibrary = ActorPathLibraryManager.getInstance();
        anchorDragActive = true; anchorDragDirty = false;
        return true;
    }

    boolean isAnchorDragCurrent() {
        var gm = GizmoManager.get();
        return anchorDragActive && dragContext!=null && dragContext.isCurrent(DirectorServices.get().containerTimeline().getTimelineModel()) && active && !isEditingLocked() && dragModel != null
                && dragModel == DirectorServices.get().containerTimeline().getTimelineModel()
                && dragTime == dragModel.getCurrentTime()
                && java.util.Objects.equals(dragActorId, ActorSelectionHub.getSelectedActorId())
                && dragAnchorIndex == selectedAnchorIndex
                && dragWholePath == wholePathSelected
                && editingLibrary == ActorPathLibraryManager.getInstance()
                && gm.isActive() && gm.getController() != null
                && gm.getContext() != null && gm.getContext().getMode() == com.director.client.gizmo.GizmoMode.TRANSLATE
                && gm.getController().getTransformApplier() instanceof ActorPathWaypointTransformApplier;
    }

    void finishAnchorDrag() {
        if (!anchorDragActive) return;
        if (!isAnchorDragCurrent()) { cancelAnchorDrag(); return; }
        boolean changed = anchorDragDirty && !dragBeforePoints.equals(pathPoints);
        anchorDragActive = false; anchorDragDirty = false;
        if (changed) syncDraftToStorage();
        dragBeforePoints = null;
    }

    void cancelAnchorDrag() {
        if (anchorDragActive && dragBeforePoints != null) {
            pathPoints.clear(); pathPoints.addAll(dragBeforePoints);
            bumpGeometry();
        }
        anchorDragActive = false; anchorDragDirty = false; dragBeforePoints = null;
        lastGizmoPosition = null;
    }

    public ActorRouteClip.InterpolationMode getInterpolationMode() {
        return interpolationMode;
    }

    public void setInterpolationMode(ActorRouteClip.InterpolationMode mode) {
        if (mode == interpolationMode) return;
        if (mode == null || isEditingLocked()) {
            return;
        }
        cancelAnchorDrag();
        interpolationMode = mode;
        bumpGeometry();
        syncDraftToStorage();
    }

    public int getAnchorCount() {
        return pathPoints.size();
    }

    public boolean isDrawing() {
        return drawing;
    }

    public DrawMode getDrawMode() {
        return drawMode;
    }

    public void setDrawMode(DrawMode mode) {
        if (mode == null || mode == drawMode) return;
        cancelAnchorDrag();
        cancelGroundStroke();
        insertArmed = false;
        insertPreview = null;
        drawMode = mode;
        if (drawMode == DrawMode.GROUND_DRAW) {
            clearGizmo();
            selectedAnchorIndex = -1;
            hoveredAnchorIndex = -1;
            // Ground strokes read cleaner as polyline feet tracks.
            if (editingTarget == null && pathPoints.isEmpty())
                interpolationMode = ActorRouteClip.InterpolationMode.LINEAR;
        }
    }

    public boolean isSnapAnchorsToGround() {
        return snapAnchorsToGround;
    }

    public void setSnapAnchorsToGround(boolean value) {
        snapAnchorsToGround = value;
    }

    public void loadPathForEditing(UUID pathId) {
        if (!active || pathId == null) {
            return;
        }
        ActorPathDefinition path = ActorPathLibraryManager.getPath(pathId);
        if (path == null) {
            return;
        }
        if (path.isLocked()) {
            LOGGER.warn("[ActorPath] Path '{}' is locked, cannot edit", path.getName());
            return;
        }
        cancelAnchorDrag();
        var model = DirectorServices.get().containerTimeline().getTimelineModel();
        if (model == null) return;
        try { editingTarget = ActorPathEditing.library(model, ActorPathLibraryManager.getInstance(), path, librarySaver()); }
        catch (IllegalArgumentException unavailable) { LOGGER.warn("[ActorPath] {}", unavailable.getMessage()); return; }
        editingLibrary = ActorPathLibraryManager.getInstance();
        editingLibraryPathId = pathId;
        editingClip = null;
        lastError = "";
        interpolationMode = path.getInterpolationMode();
        closedPath = path.isClosed();
        wholePathSelected = false;
        pathPoints.clear();
        for (Vector3f point : path.getWaypoints()) {
            pathPoints.add(new Vec3d(point.x, point.y, point.z));
        }
        bumpGeometry();
        drawing = pathPoints.size() >= 2;
        if (!pathPoints.isEmpty()) {
            selectedAnchorIndex = -1;
            wholePathSelected = true;
            showGizmoForWholePath();
        } else {
            clearGizmo();
        }
        LOGGER.info("[ActorPath] Loaded library path '{}' for editing", path.getName());
    }

    /**
     * Bind an independent route clip (or its shared library path) for editing without {@link #activate()}
     * wiping the current path-tool session.
     * @return true when the controller's edit target matches the requested clip/path
     */
    public boolean loadRouteClipForEditing(ActorRouteClip routeClip) {
        if (!active || routeClip == null) return false;
        if (routeClip.getSourcePathId() != null) {
            loadPathForEditing(routeClip.getSourcePathId());
            return routeClip.getSourcePathId().equals(editingLibraryPathId);
        }
        var model = DirectorServices.get().containerTimeline().getTimelineModel();
        if (model == null || routeClip.getTimelineClip() == null) return false;
        var owner = routeClip.getTimelineClip().getParentTrack();
        cancelAnchorDrag();
        try {
            editingTarget = ActorPathEditing.route(model, owner, routeClip);
        } catch (IllegalArgumentException unavailable) {
            lastError = unavailable.getMessage() == null ? "" : unavailable.getMessage();
            return false;
        }
        editingLibrary = null;
        editingLibraryPathId = null;
        editingClip = routeClip;
        lastError = "";
        interpolationMode = routeClip.getInterpolationMode();
        closedPath = routeClip.isClosed();
        wholePathSelected = false;
        pathPoints.clear();
        for (Vector3f point : routeClip.getWaypoints()) {
            pathPoints.add(new Vec3d(point.x, point.y, point.z));
        }
        bumpGeometry();
        drawing = pathPoints.size() >= 2;
        if (!pathPoints.isEmpty()) {
            selectedAnchorIndex = -1;
            wholePathSelected = true;
            showGizmoForWholePath();
        } else {
            clearGizmo();
        }
        return editingClip == routeClip && editingLibraryPathId == null;
    }

    public void onPathRemovedFromLibrary(UUID pathId) {
        if (pathId != null && pathId.equals(editingLibraryPathId)) {
            beginNewDraft();
        }
    }

    public void update() {
        if (!active) {
            return;
        }

        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || client.world == null || client.getWindow() == null) {
            cancelAnchorDrag();
            return;
        }
        if (activeDraftWorld != client.world) {
            // saveLocalDraft retains failed writes by world path, so returning to this world can recover them.
            saveLocalDraft();
            resetState();
            activeDraftWorld = client.world;
            draftFile = null;
            loadLocalDraft();
        }
        boolean escapeDown = isKeyPressed(client, GLFW.GLFW_KEY_ESCAPE)
                && !DirectorServices.get().imgui().isPrimaryWindowTextInputActive();
        boolean escapePressed = escapeDown && !lastEscapeDown; lastEscapeDown = escapeDown;
        if (escapePressed) {
            if (groundStroke.isActive()) {
                cancelGroundStroke();
            } else if (insertArmed) {
                insertArmed = false;
                insertPreview = null;
            } else if (anchorDragActive) {
                cancelAnchorDrag();
            } else if (editingTarget != null || pathPoints.isEmpty()) {
                beginNewDraft();
            } else {
                clearAnchorSelection();
            }
            return;
        }
        boolean enterDown = (isKeyPressed(client, GLFW.GLFW_KEY_ENTER) || isKeyPressed(client, GLFW.GLFW_KEY_KP_ENTER))
                && !DirectorServices.get().imgui().isPrimaryWindowTextInputActive();
        boolean enterPressed = enterDown && !lastEnterDown;
        lastEnterDown = enterDown;
        if (enterPressed && drawing && editingTarget == null && pathPoints.size() >= 2 && !isEditingLocked()) {
            finalizePath();
            return;
        }

        boolean draggingNow = GizmoManager.get().isDraggingHandle();
        if (anchorDragActive && (!draggingNow || !isAnchorDragCurrent())) cancelAnchorDrag();
        // Play/scrub invalidates Target.isCurrent — suspend instead of wiping the draft.
        if (editingTarget != null && !isTargetCurrent() && !isPlaybackSuspended()) reloadEditingSource();

        processDeleteShortcut();

        if (DirectorServices.get().imgui().isPointerOverDirectorUi() && !draggingNow) {
            if (groundStroke.isActive()) cancelGroundStroke();
            hoveredAnchorIndex = -1;
            if (!insertArmed) insertPreview = null;
            lastLeftMouseDown = isLeftMouseDown(client);
            lastRightMouseDown = isRightMouseDown(client);
            return;
        }

        if (drawMode == DrawMode.ANCHOR && (selectedAnchorIndex >= 0 || wholePathSelected) && !draggingNow) {
            syncGizmoToSelectedAnchor();
        }

        if (draggingNow) {
            boolean leftDown = isLeftMouseDown(client);
            boolean rightDown = isRightMouseDown(client);
            lastLeftMouseDown = leftDown;
            lastRightMouseDown = rightDown;
            return;
        }

        boolean leftDown = isLeftMouseDown(client);
        boolean rightDown = isRightMouseDown(client);

        if (drawMode == DrawMode.GROUND_DRAW) {
            updateGroundDraw(client, leftDown, rightDown);
        } else {
            updateAnchorHoverAndInsertPreview();
            if (rightDown && !lastRightMouseDown) {
                handleRightClick();
            }
            if (leftDown && !lastLeftMouseDown && !GizmoManager.get().isHot()) {
                handleLeftClick();
            }
        }

        lastLeftMouseDown = leftDown;
        lastRightMouseDown = rightDown;
        saveLocalDraft();
    }

    /** Bake the currently edited library path onto ground as a new library entry. */
    public UUID projectEditingPathToGround() {
        cancelAnchorDrag();
        cancelGroundStroke();
        if (isEditingLocked()) {
            lastError = ActorPathEditAvailability.text("gui.director.actor.path.pause",
                    "Pause playback before editing paths.");
            return null;
        }
        var model = DirectorServices.get().containerTimeline().getTimelineModel();
        if (model == null || editingLibraryPathId == null) {
            lastError = ActorPathEditAvailability.text("gui.director.actor.path.need_project_path",
                    "Select a library path to project.");
            return null;
        }
        try {
            if (!syncDraftToStorage() && editingTarget != null) return null;
            var source = ActorPathLibraryManager.getPath(editingLibraryPathId);
            if (source == null) throw new IllegalArgumentException("路径已不存在");
            var result = ActorPathEditing.projectToGround(model, ActorPathLibraryManager.getInstance(),
                    source, requireClientTerrain(), librarySaver());
            lastError = result.truncated()
                    ? ActorPathEditAvailability.text("gui.director.actor.path.ground_truncated",
                    "Projected until blocked terrain; original path unchanged.")
                    + (result.warning().isEmpty() ? "" : " " + result.warning())
                    : "";
            loadPathForEditing(result.path().getId());
            return result.path().getId();
        } catch (IllegalArgumentException | IllegalStateException failure) {
            lastError = failure.getMessage();
            LOGGER.warn("[ActorPath] {}", failure.getMessage());
            return null;
        }
    }

    public void finalizePath() {
        completeCurrentPath();
    }

    /** 切换或新建工程时清理路径工具草稿、编辑目标及路径库面板选中态，防止跨项目残留。 */
    public void resetForProjectSwitch() {
        cancelAnchorDrag();
        cancelGroundStroke();
        beginNewDraft();
        ActorPathLibraryPanel.clearSelectionState();
        lastError = "";
    }

    public void removeSelectedAnchor() {
        handleDeleteSelectedAnchor();
    }

    public void applyPathToSelectedActor() {
        applyPathToActor(ActorSelectionHub.getSelectedActorId());
    }

    public void applyPathToActor(UUID targetActorId) {
        cancelAnchorDrag();
        cancelGroundStroke();
        if (isEditingLocked() || pathPoints.size() < 2) {
            lastError = ActorPathEditAvailability.text("gui.director.actor.path.need_anchors",
                    "Prepare at least two anchors and an editable target.");
            return;
        }
        var model = DirectorServices.get().containerTimeline().getTimelineModel();
        if (model == null) return;
        UUID actorId = targetActorId != null ? targetActorId : ActorSelectionHub.getSelectedActorId();
        if (actorId == null) {
            lastError = ActorPathEditAvailability.text("gui.director.actor.path.need_actor",
                    "Select an actor before applying a path.");
            return;
        }
        // Snapshot only for diagnostics; failure paths must not mutate timeline selection.
        try {
            var track = com.director.ui.actor.pose.ActorAnimationAssetEditing.resolveActorTrack(model, actorId);
            // Editing an existing instance route on this actor: commit geometry only.
            if (editingClip != null && editingClip.getTimelineClip() != null
                    && editingClip.getTimelineClip().getParentTrack() == track) {
                if (!syncDraftToStorage()) return;
                lastError = "";
                model.selectItem(editingClip.getTimelineClip(), false);
                com.director.ui.timeline.render.TimelineRenderer.requestActorRowExpand(track);
                return;
            }
            var sourcePath = editingLibraryPathId == null ? null : ActorPathLibraryManager.getPath(editingLibraryPathId);
            if (editingLibraryPathId != null && sourcePath == null) {
                throw new IllegalStateException("The selected library path no longer exists.");
            }
            if (editingLibraryPathId != null && !syncDraftToStorage() && editingTarget != null) return;
            // New unsaved draft: auto-save to the path library first so the bound route is linked & reusable.
            if (editingLibraryPathId == null && editingClip == null) {
                sourcePath = ActorPathEditing.saveNew(model, ActorPathLibraryManager.getInstance(),
                        getWaypointVectors(), interpolationMode, isClosedPath(), librarySaver());
                editingLibraryPathId = sourcePath.getId();
                editingTarget = ActorPathEditing.library(model, ActorPathLibraryManager.getInstance(),
                        sourcePath, librarySaver());
            }
            String name = sourcePath != null ? sourcePath.getName()
                    : editingClip != null ? editingClip.getName() : "Actor route";
            var wrapper = ActorPathEditing.attach(model, track, getWaypointVectors(), interpolationMode, name, editingLibraryPathId, isClosedPath());
            lastError = "";
            model.selectItem(wrapper, false);
            if (DirectorServices.isInitialized()) {
                DirectorServices.get().uiSelection().selectClip(wrapper.getEntityClip());
            }
            beginNewDraft();
            tryLoadSelectedRouteClip();
        } catch (IllegalArgumentException | IllegalStateException failure) {
            lastError = failure.getMessage();
            LOGGER.warn("[ActorPath] {}", failure.getMessage());
            // Do not clear or rebuild selection on failure (preserves multi-select).
        }
    }

    /** Arm insert-from-hover; next left-click on the path inserts instead of selecting. */
    public void armInsertAnchor() {
        if (!canInsertAnchor()) return;
        insertArmed = true;
        updateAnchorHoverAndInsertPreview();
        if (insertPreview == null) {
            insertPreview = ActorPathAnchorInsert.midpointAfter(
                    getWaypointVectors(), selectedAnchorIndex, interpolationMode);
        }
    }

    /** Insert at the current preview, or the midpoint after the selected anchor. */
    public boolean insertSelectedOrPreviewAnchor() {
        if (!canInsertAnchor()) return false;
        ActorPathAnchorInsert.Site site = insertPreview;
        if (site == null) {
            site = ActorPathAnchorInsert.midpointAfter(
                    getWaypointVectors(), selectedAnchorIndex, interpolationMode);
        }
        return insertAnchor(site);
    }

    public boolean insertAnchor(ActorPathAnchorInsert.Site site) {
        cancelAnchorDrag();
        if (!canInsertAnchor() || site == null || site.position() == null || !site.position().isFinite()) return false;
        int index = site.insertIndex();
        // Strict interior insert — never append via this API (index == size).
        if (index < 1 || index >= pathPoints.size()) return false;
        if (pathPoints.size() >= MAX_PATH_POINTS) return false;
        Vec3d pos = new Vec3d(site.position().x, site.position().y, site.position().z);
        List<Vec3d> beforePoints = List.copyOf(pathPoints);
        int beforeSelected = selectedAnchorIndex;
        pathPoints.add(index, pos);
        bumpGeometry();
        drawing = true;
        selectedAnchorIndex = index;
        insertArmed = false;
        insertPreview = null;
        if (!syncDraftToStorage()) {
            pathPoints.clear();
            pathPoints.addAll(beforePoints);
            bumpGeometry();
            selectedAnchorIndex = beforeSelected;
            drawing = pathPoints.size() >= 2;
            if (active && selectedAnchorIndex >= 0
                    && MinecraftClient.getInstance() != null && MinecraftClient.getInstance().world != null) {
                showGizmoForAnchor(selectedAnchorIndex);
            } else if (selectedAnchorIndex < 0) {
                clearGizmo();
            }
            return false;
        }
        if (active && MinecraftClient.getInstance() != null && MinecraftClient.getInstance().world != null) {
            showGizmoForAnchor(selectedAnchorIndex);
        }
        return true;
    }

    /** 显式开始绘制一条全新的路径草稿（与「取消编辑」区分，供路径面板及工具栏的「新建路径」按钮调用）。 */
    public void startNewPath() {
        cancelAnchorDrag();
        cancelGroundStroke();
        beginNewDraft();
        lastError = "";
    }

    public void cancelPathEdit() {
        cancelAnchorDrag();
        cancelGroundStroke();
        beginNewDraft();
        lastError = "";
    }

    private void handleRightClick() {
        // 规则：
        // - 空白草稿 / 正在绘制新草稿 -> 右键向新草稿加点；
        // - 已有路径处于「整体选中」态（刚在面板或线段点选，仅用于查看/整体移动）-> 右键直接开启新路径草稿，绝不误接在旧路径末尾；
        // - 已有路径处于「单锚点选中」态（用户主动点中了某个锚点）-> 右键接着该路径继续追加锚点。
        if (!drawing || pathPoints.isEmpty() || (editingTarget != null && isWholePathSelected())) {
            beginNewDraft();
        }
        handleAddPoint();
    }

    private void handleLeftClick() {
        DirectorInputSystem.ImGuiRay ray = DirectorInputSystem.computeImGuiRay();
        if (ray == null) {
            return;
        }

        if (insertArmed && insertPreview != null) {
            insertAnchor(insertPreview);
            return;
        }

        // New drafts: anchor > path segment (whole-path move) > empty space (single click deselects; double-click finishes).
        if (drawing && editingTarget == null) {
            int draftPick = pickNearestAnchor(ray.origin(), ray.direction());
            if (draftPick >= 0) {
                lastEmptyLeftClickMs = 0L;
                wholePathSelected = false;
                selectedAnchorIndex = draftPick;
                showGizmoForAnchor(draftPick);
            } else if (pathPoints.size() >= 2 && isRayHittingCurrentPath(ray.origin(), ray.direction())) {
                lastEmptyLeftClickMs = 0L;
                selectWholePath();
            } else {
                long now = System.currentTimeMillis();
                if (pathPoints.size() >= 2 && lastEmptyLeftClickMs > 0L && (now - lastEmptyLeftClickMs) <= DOUBLE_CLICK_FINISH_MS) {
                    lastEmptyLeftClickMs = 0L;
                    finalizePath();
                    return;
                }
                lastEmptyLeftClickMs = now;
                clearAnchorSelection();
            }
            return;
        }

        // Editing existing path: anchor > current path segment (whole-path move) > other library path (whole-path select) > empty space deselect.
        int picked = pickNearestAnchor(ray.origin(), ray.direction());
        if (picked >= 0) {
            wholePathSelected = false;
            selectedAnchorIndex = picked;
            showGizmoForAnchor(picked);
            return;
        }
        if (pathPoints.size() >= 2 && isRayHittingCurrentPath(ray.origin(), ray.direction())) {
            selectWholePath();
            return;
        }
        UUID pickedPath = pickLibraryPath(ray.origin(), ray.direction());
        if (pickedPath != null && !pickedPath.equals(editingLibraryPathId)) {
            loadPathForEditing(pickedPath);
            if (pickedPath.equals(editingLibraryPathId)) {
                selectWholePath();
            }
            return;
        }

        // Existing library/route target: changes are already committed via syncDraftToStorage;
        // clicking empty space simply clears anchor/whole-path Gizmo selection instead of re-loading anchor 0.
        clearAnchorSelection();
    }

    private void handleAddPoint() {
        if (isEditingLocked()) return;
        cancelAnchorDrag();
        BlockHitResult hit = resolvePlacementHit();
        if (hit == null) {
            return;
        }

        if (pathPoints.size() >= MAX_PATH_POINTS) {
            LOGGER.warn("[ActorPath] Path point limit reached: {}", MAX_PATH_POINTS);
            return;
        }

        Vec3d pos = maybeSnapToGround(hit.getPos());
        // 磁吸闭合：画满 3 个点后右键点击起点锚点附近自动闭合路径并保存
        if (pathPoints.size() >= 3 && !isClosedPath()
                && pos.squaredDistanceTo(pathPoints.getFirst()) <= CLOSE_LOOP_SNAP_RADIUS_SQ) {
            closedPath = true;
            bumpGeometry();
            if (editingTarget == null) {
                finalizePath();
            } else {
                syncDraftToStorage();
            }
            return;
        }
        if (!pathPoints.isEmpty()) {
            Vec3d last = pathPoints.getLast();
            if (last.squaredDistanceTo(pos) < MIN_SAMPLE_DISTANCE_SQ) {
                return;
            }
        }

        pathPoints.add(pos);
        bumpGeometry();
        drawing = true;
        wholePathSelected = false;
        selectedAnchorIndex = pathPoints.size() - 1;
        showGizmoForAnchor(selectedAnchorIndex);
        syncDraftToStorage();
    }

    private void updateGroundDraw(MinecraftClient client, boolean leftDown, boolean rightDown) {
        if (rightDown && !lastRightMouseDown) {
            // 贴地绘制：拖拽中按右键取消当前这一笔；空闲态按右键直接完成并保存当前草稿！
            if (groundStroke.isActive()) {
                cancelGroundStroke();
            } else if (editingTarget == null && pathPoints.size() >= 2 && !isEditingLocked()) {
                finalizePath();
            }
            return;
        }
        if (isEditingLocked()) {
            if (groundStroke.isActive()) cancelGroundStroke();
            return;
        }
        if (leftDown && !lastLeftMouseDown && !GizmoManager.get().isHot()) {
            groundStroke.press(pathPoints, sampleGroundUnderCursor());
        } else if (leftDown && groundStroke.isActive()) {
            if (groundStroke.move(pathPoints, sampleGroundUnderCursor(),
                    GROUND_STROKE_MOVE_SQ, MIN_SAMPLE_DISTANCE_SQ, MAX_PATH_POINTS)) {
                bumpGeometry();
                drawing = pathPoints.size() >= 2 || !pathPoints.isEmpty();
                selectedAnchorIndex = pathPoints.isEmpty() ? -1 : pathPoints.size() - 1;
                clearGizmo();
            }
        } else if (!leftDown && groundStroke.isActive()) {
            var release = groundStroke.release(pathPoints);
            if (release == ActorPathGroundStroke.Release.SELECT) {
                DirectorInputSystem.ImGuiRay ray = DirectorInputSystem.computeImGuiRay();
                if (ray != null) {
                    int picked = pickNearestAnchor(ray.origin(), ray.direction());
                    if (picked >= 0) selectedAnchorIndex = picked;
                    else clearAnchorSelection();
                }
            } else if (release == ActorPathGroundStroke.Release.COMMIT) {
                drawing = pathPoints.size() >= 2;
                selectedAnchorIndex = pathPoints.isEmpty() ? -1 : pathPoints.size() - 1;
                if (pathPoints.size() >= 2) syncDraftToStorage();
            }
        }
    }

    private void cancelGroundStroke() {
        boolean wasActive = groundStroke.isActive();
        groundStroke.cancel(pathPoints);
        if (!wasActive) return;
        bumpGeometry();
        drawing = pathPoints.size() >= 2;
        if (selectedAnchorIndex >= pathPoints.size()) {
            selectedAnchorIndex = pathPoints.isEmpty() ? -1 : pathPoints.size() - 1;
        }
        if (selectedAnchorIndex < 0) clearGizmo();
    }

    private void updateAnchorHoverAndInsertPreview() {
        DirectorInputSystem.ImGuiRay ray = DirectorInputSystem.computeImGuiRay();
        if (ray == null) {
            hoveredAnchorIndex = -1;
            if (!insertArmed) insertPreview = null;
            return;
        }
        hoveredAnchorIndex = pickNearestAnchor(ray.origin(), ray.direction());
        Vec3d hint = closestPointOnRayToPath(ray);
        if (insertArmed || hint != null) {
            ActorPathAnchorInsert.Site site = hint == null ? null
                    : ActorPathAnchorInsert.nearestPreferringCurve(getWaypointVectors(), interpolationMode, hint);
            if (site != null && hint != null
                    && hint.squaredDistanceTo(site.position().x, site.position().y, site.position().z)
                    <= INSERT_PREVIEW_PICK_RADIUS * INSERT_PREVIEW_PICK_RADIUS) {
                insertPreview = site;
            } else if (!insertArmed) {
                insertPreview = null;
            }
        }
    }

    private Vec3d closestPointOnRayToPath(DirectorInputSystem.ImGuiRay ray) {
        if (pathPoints.size() < 2) return null;
        List<Vec3d> curve = ActorRouteSampler.sampleCurvePositions(getWaypointVectors(), interpolationMode);
        Vec3d best = null;
        double bestDist = INSERT_PREVIEW_PICK_RADIUS;
        for (Vec3d point : curve) {
            double t = point.subtract(ray.origin()).dotProduct(ray.direction());
            if (t < 0) continue;
            Vec3d onRay = ray.origin().add(ray.direction().multiply(t));
            double d = onRay.distanceTo(point);
            if (d < bestDist) {
                bestDist = d;
                best = point;
            }
        }
        return best;
    }

    private Vec3d sampleGroundUnderCursor() {
        BlockHitResult hit = resolvePlacementHit();
        if (hit == null || hit.getType() != HitResult.Type.BLOCK) return null;
        Vec3d hitPos = hit.getPos();
        try {
            var terrain = requireClientTerrain();
            return ActorPathGroundProjection.snapFeetY(terrain, hitPos.x, hitPos.y + 0.25, hitPos.z)
                    .stream()
                    .mapToObj(y -> new Vec3d(hitPos.x, y, hitPos.z))
                    .findFirst()
                    .orElse(null);
        } catch (IllegalStateException unavailable) {
            // Fallback: block-hit top without clearance query.
            return hitPos;
        }
    }

    private Vec3d maybeSnapToGround(Vec3d pos) {
        if (!snapAnchorsToGround || pos == null) return pos;
        try {
            return ActorPathGroundProjection.snapPoint(requireClientTerrain(), pos);
        } catch (IllegalStateException ignored) {
            return pos;
        }
    }

    public static com.director.actor.path.GroundRoute.Terrain requireClientTerrain() {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || client.world == null)
            throw new IllegalStateException(ActorPathEditAvailability.text(
                    "gui.director.actor.path.tool_inactive",
                    "Path tool needs a loaded world."));
        return new com.director.actor.path.ActorGroundTerrain(client.world, GROUND_AUTHORING_DIMS);
    }

    private UUID completeCurrentPath() {
        cancelAnchorDrag();
        if (pathPoints.size() < 2) { if (editingTarget == null) beginNewDraft(); return null; }
        if (isEditingLocked()) return null;
        var model = DirectorServices.get().containerTimeline().getTimelineModel();
        if (model == null) return null;
        try {
            UUID id;
            if (editingLibraryPathId != null) {
                if (!syncDraftToStorage()) return null;
                id = editingLibraryPathId;
            } else {
                var created = ActorPathEditing.saveNew(model, ActorPathLibraryManager.getInstance(),
                        getWaypointVectors(), interpolationMode, isClosedPath(), librarySaver());
                id = created.getId();
            }
            // 完成保存后直接回到空白新草稿态，方便用户无缝接着绘制下一条路径（不再强行锁死在旧路径编辑态）
            beginNewDraft();
            return id;
        } catch (IllegalArgumentException | IllegalStateException failure) {
            lastError = failure.getMessage();
            LOGGER.warn("[ActorPath] {}", failure.getMessage()); return null;
        }
    }

    private void beginNewDraft() {
        UUID previousLibId = editingLibraryPathId;
        cancelAnchorDrag();
        cancelGroundStroke();
        pathPoints.clear(); drawing = false; selectedAnchorIndex = -1; wholePathSelected = false; hoveredAnchorIndex = -1;
        closedPath = false; lastEmptyLeftClickMs = 0L;
        insertArmed = false; insertPreview = null;
        editingLibraryPathId = null; editingClip = null; editingTarget = null; editingLibrary = null;
        bumpGeometry();
        clearGizmo();
        if (previousLibId != null) {
            ActorPathLibraryPanel.clearSelectedPathIfMatches(previousLibId);
        }
    }

    private void processDeleteShortcut() {
        if (selectedAnchorIndex < 0) {
            lastDeleteDown = false;
            return;
        }
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || client.getWindow() == null) {
            return;
        }
        boolean deleteDown = isKeyPressed(client, GLFW.GLFW_KEY_DELETE)
                || isKeyPressed(client, GLFW.GLFW_KEY_BACKSPACE);
        if (deleteDown && !lastDeleteDown) {
            var imgui = DirectorServices.get().imgui();
            boolean primaryItemActive = imgui.isPrimaryWindowInputActive() && ImGui.isAnyItemActive();
            if (!(imgui.isPrimaryWindowTextInputActive() || primaryItemActive)) {
                handleDeleteSelectedAnchor();
            }
        }
        lastDeleteDown = deleteDown;
    }

    private void handleDeleteSelectedAnchor() {
        cancelAnchorDrag();
        if (editingTarget != null && pathPoints.size() <= 2) return;
        if (isEditingLocked()) {
            return;
        }
        if (selectedAnchorIndex < 0 || selectedAnchorIndex >= pathPoints.size()) {
            return;
        }
        pathPoints.remove(selectedAnchorIndex);
        if (pathPoints.size() < 3) {
            closedPath = false;
        }
        bumpGeometry();
        if (pathPoints.isEmpty()) {
            drawing = false;
            clearAnchorSelection();
        } else {
            drawing = true;
            selectedAnchorIndex = Math.min(selectedAnchorIndex, pathPoints.size() - 1);
            showGizmoForAnchor(selectedAnchorIndex);
        }
        if (!syncDraftToStorage()) {
            // Bound edits: reload source rather than leave a divergent draft.
            reloadEditingSource();
        }
    }

    private boolean syncDraftToStorage() {
        if (isEditingLocked()) { reloadEditingSource(); return false; }
        if (editingTarget == null) return true; // Unsaved paths remain local drafts.
        try {
            if (!isTargetCurrent() || !editingTarget.commit(getWaypointVectors(), interpolationMode, isClosedPath())) {
                reloadEditingSource(); return false;
            }
            captureEditingTarget();
            lastError = "";
            return true;
        } catch (IllegalArgumentException | IllegalStateException failure) {
            lastError = failure.getMessage();
            LOGGER.warn("[ActorPath] {}", failure.getMessage());
            reloadEditingSource(); return false;
        }
    }

    private boolean isTargetCurrent() {
        if (editingTarget == null) return true;
        if (editingTarget.model() != DirectorServices.get().containerTimeline().getTimelineModel() || !editingTarget.isCurrent()) return false;
        if (editingLibraryPathId != null) return editingTarget.library() == ActorPathLibraryManager.getInstance();
        try {
            return editingTarget.owner() == com.director.ui.actor.pose.ActorAnimationAssetEditing.resolveActorTrack(
                    editingTarget.model(), ActorSelectionHub.getSelectedActorId());
        } catch (IllegalArgumentException unavailable) { return false; }
    }

    private void captureEditingTarget() {
        var model = DirectorServices.get().containerTimeline().getTimelineModel();
        if (editingLibraryPathId != null) {
            editingTarget = ActorPathEditing.library(model, ActorPathLibraryManager.getInstance(),
                    ActorPathLibraryManager.getPath(editingLibraryPathId), librarySaver());
        } else if (editingClip != null) {
            editingTarget = ActorPathEditing.route(model, editingClip.getTimelineClip().getParentTrack(), editingClip);
        }
    }

    private void reloadEditingSource() {
        cancelAnchorDrag();
        var previous = editingTarget;
        if (previous == null) return;
        var model = DirectorServices.get().containerTimeline().getTimelineModel();
        if (model != previous.model() || editingLibraryPathId != null && previous.library() != ActorPathLibraryManager.getInstance()) {
            beginNewDraft(); return;
        }
        try {
            if (editingClip != null && previous.owner() != com.director.ui.actor.pose.ActorAnimationAssetEditing.resolveActorTrack(model, ActorSelectionHub.getSelectedActorId())) {
                beginNewDraft(); return;
            }
            captureEditingTarget();
            var points = editingClip != null ? editingClip.getWaypoints() : Objects.requireNonNull(ActorPathLibraryManager.getPath(editingLibraryPathId)).getWaypoints();
            interpolationMode = editingClip != null ? editingClip.getInterpolationMode() : Objects.requireNonNull(ActorPathLibraryManager.getPath(editingLibraryPathId)).getInterpolationMode();
            closedPath = editingClip != null ? editingClip.isClosed() : Objects.requireNonNull(ActorPathLibraryManager.getPath(editingLibraryPathId)).isClosed();
            pathPoints.clear();
            for (var point : points) pathPoints.add(new Vec3d(point.x, point.y, point.z));
            bumpGeometry();
            selectedAnchorIndex = Math.min(selectedAnchorIndex, pathPoints.size() - 1);
            drawing = pathPoints.size() >= 2; lastGizmoPosition = null;
        } catch (IllegalArgumentException | NullPointerException unavailable) { beginNewDraft(); }
    }

    static Runnable librarySaver() {
        var library = ActorPathLibraryManager.getInstance();
        return () -> {
            if (library != ActorPathLibraryManager.getInstance()) throw new IllegalArgumentException("路径库已切换，请重新选择");
            if (!ActorPathLibraryManager.saveImmediately()) throw new IllegalStateException("路径库保存失败");
        };
    }

    private void tryLoadSelectedRouteClip() {
        TimelineModel model = DirectorServices.get().containerTimeline().getTimelineModel();
        if (model == null) {
            return;
        }

        UUID actorId = ActorSelectionHub.getSelectedActorId();
        for (Object item : model.getSelectedItems()) {
            if (!(item instanceof EntityTimelineClip timelineClip)) {
                continue;
            }
            if (!(timelineClip.getEntityClip() instanceof ActorRouteClip routeClip)) {
                continue;
            }
            if (actorId != null) {
                TimelineTrack track = timelineClip.getParentTrack();
                if (track == null || track.getActorTrackPayload() == null || track.getActorTrackPayload().getActorRef() == null
                        || !actorId.equals(track.getActorTrackPayload().getActorRef().getActorId()) || !track.getClips().contains(timelineClip)) {
                    continue;
                }
            }

            if (routeClip.getSourcePathId() != null) { loadPathForEditing(routeClip.getSourcePathId()); return; }
            try { editingTarget = ActorPathEditing.route(model, timelineClip.getParentTrack(), routeClip); }
            catch (IllegalArgumentException unavailable) { return; }
            editingClip = routeClip;
            editingLibraryPathId = null;
            interpolationMode = routeClip.getInterpolationMode();
            closedPath = routeClip.isClosed();
            wholePathSelected = false;
            pathPoints.clear();
            for (Vector3f point : routeClip.getWaypoints()) {
                pathPoints.add(new Vec3d(point.x, point.y, point.z));
            }
            drawing = pathPoints.size() >= 2;
            if (!pathPoints.isEmpty()) {
                selectedAnchorIndex = 0;
                showGizmoForAnchor(0);
            }
            LOGGER.info("[ActorPath] Loaded existing route clip with {} anchors", pathPoints.size());
            return;
        }
    }

    private boolean isRayHittingCurrentPath(Vec3d origin, Vec3d direction) {
        if (pathPoints.size() < 2) return false;
        var curve = ActorRouteSampler.sampleCurvePositions(getWaypointVectors(), interpolationMode, isClosedPath());
        for (int i = 1; i < curve.size(); i++) {
            var a = curve.get(i - 1);
            var b = curve.get(i);
            double length = a.distanceTo(b);
            int steps = Math.max(1, Math.min(2048, (int) Math.ceil(length / .15)));
            for (int n = 0; n <= steps; n++) {
                var point = a.lerp(b, (double) n / steps);
                double t = point.subtract(origin).dotProduct(direction);
                if (t < 0) continue;
                double distance = origin.add(direction.multiply(t)).distanceTo(point);
                double radius = .25 + Math.min(.6, t * .006);
                if (distance <= radius) return true;
            }
        }
        return false;
    }

    /** Result of a world ray-pick against visible unlocked actor library paths. */
    public record PathPickHit(UUID pathId, double distanceSq) {}

    /** Picks the closest visible unlocked actor path along {@code (origin, direction)} (used by SceneObjectPickController). */
    public PathPickHit pickLibraryPathForUniversalTool(Vec3d origin, Vec3d direction) {
        if (origin == null || direction == null) return null;
        UUID best = null;
        double nearestT = Double.POSITIVE_INFINITY;
        for (var path : ActorPathLibraryManager.getAllPaths()) {
            if (!path.isVisible() || path.isLocked()) continue;
            var curve = com.director.timeline.playback.entity.ActorRouteSampler.sampleCurvePositions(
                    path.getWaypoints(), path.getInterpolationMode(), path.isClosed());
            for (int i = 1; i < curve.size(); i++) {
                var a = curve.get(i - 1);
                var b = curve.get(i);
                double length = a.distanceTo(b);
                int steps = Math.max(1, Math.min(2048, (int) Math.ceil(length / .15)));
                for (int n = 0; n <= steps; n++) {
                    var point = a.lerp(b, (double) n / steps);
                    double t = point.subtract(origin).dotProduct(direction);
                    if (t < 0) continue;
                    double distance = origin.add(direction.multiply(t)).distanceTo(point);
                    double radius = .2 + Math.min(.6, t * .006);
                    if (distance <= radius && t < nearestT) {
                        nearestT = t;
                        best = path.getId();
                    }
                }
            }
        }
        return best != null ? new PathPickHit(best, nearestT * nearestT) : null;
    }

    /** Activates Actor Path tool and opens the picked library path for waypoint/curve editing. */
    public void openLibraryPathForUniversalTool(UUID pathId) {
        if (pathId == null) return;
        var tools = com.director.ui.tools.ToolRegistry.get();
        tools.initializeIfNeeded();
        if (tools.activate(com.director.ui.tools.ToolRegistry.ACTOR_PATH_TOOL_ID)) {
            loadPathForEditing(pathId);
        }
    }

    private UUID pickLibraryPath(Vec3d origin, Vec3d direction) {
        UUID best = null; double nearest = Double.POSITIVE_INFINITY;
        for (var path : ActorPathLibraryManager.getAllPaths()) {
            if (!path.isVisible() || path.isLocked()) continue;
            var curve = com.director.timeline.playback.entity.ActorRouteSampler.sampleCurvePositions(
                    path.getWaypoints(), path.getInterpolationMode(), path.isClosed());
            for (int i = 1; i < curve.size(); i++) {
                var a = curve.get(i - 1); var b = curve.get(i); double length = a.distanceTo(b);
                int steps = Math.max(1, Math.min(2048, (int)Math.ceil(length / .15)));
                for (int n = 0; n <= steps; n++) {
                    var point = a.lerp(b, (double)n / steps); double t = point.subtract(origin).dotProduct(direction);
                    if (t < 0) continue;
                    double distance = origin.add(direction.multiply(t)).distanceTo(point);
                    double radius = .2 + Math.min(.6, t * .006);
                    if (distance <= radius && t < nearest) { nearest = t; best = path.getId(); }
                }
            }
        }
        return best;
    }

    private int pickNearestAnchor(Vec3d rayOrigin, Vec3d rayDir) {
        if (pathPoints.isEmpty()) {
            return -1;
        }

        int bestIndex = -1;
        double bestDistance = Double.POSITIVE_INFINITY;
        for (int i = 0; i < pathPoints.size(); i++) {
            Vec3d point = pathPoints.get(i);
            double t = point.subtract(rayOrigin).dotProduct(rayDir);
            if (t < 0) {
                continue;
            }
            Vec3d closest = rayOrigin.add(rayDir.multiply(t));
            double distance = closest.distanceTo(point);
            double threshold = ANCHOR_PICK_BASE_RADIUS
                    + Math.min(0.75, rayOrigin.distanceTo(point) * ANCHOR_PICK_DISTANCE_SCALE);
            if (distance <= threshold && distance < bestDistance) {
                bestDistance = distance;
                bestIndex = i;
            }
        }
        return bestIndex;
    }

    private Vec3d pathBoundingCenter() {
        if (pathPoints.isEmpty()) return null;
        double minX = Double.POSITIVE_INFINITY, minY = Double.POSITIVE_INFINITY, minZ = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY, maxZ = Double.NEGATIVE_INFINITY;
        for (Vec3d p : pathPoints) {
            if (p.x < minX) minX = p.x;
            if (p.y < minY) minY = p.y;
            if (p.z < minZ) minZ = p.z;
            if (p.x > maxX) maxX = p.x;
            if (p.y > maxY) maxY = p.y;
            if (p.z > maxZ) maxZ = p.z;
        }
        return new Vec3d((minX + maxX) * 0.5, (minY + maxY) * 0.5, (minZ + maxZ) * 0.5);
    }

    private void showGizmoForWholePath() {
        Vec3d pos = pathBoundingCenter();
        if (pos == null) return;
        Box box = anchorBox(pos);
        GizmoManager.get().activate(GizmoType.TRANSFORM, box, pos);
        if (GizmoManager.get().getContext() != null)
            GizmoManager.get().getContext().setMode(com.director.client.gizmo.GizmoMode.TRANSLATE);
        lastGizmoPosition = pos;
        GizmoInteractionController controller = GizmoManager.get().getController();
        if (controller != null) {
            controller.setRotationHandles(Collections.emptyList());
            controller.setTransformApplier(new ActorPathWaypointTransformApplier(this));
        }
    }

    private void showGizmoForAnchor(int index) {
        Vec3d pos = getAnchorPosition(index);
        if (pos == null) {
            return;
        }
        Box box = anchorBox(pos);
        GizmoManager.get().activate(GizmoType.TRANSFORM, box, pos);
        if (GizmoManager.get().getContext() != null)
            GizmoManager.get().getContext().setMode(com.director.client.gizmo.GizmoMode.TRANSLATE);
        lastGizmoPosition = pos;
        GizmoInteractionController controller = GizmoManager.get().getController();
        if (controller != null) {
            controller.setRotationHandles(Collections.emptyList());
            controller.setTransformApplier(new ActorPathWaypointTransformApplier(this));
        }
    }

    private void syncGizmoToSelectedAnchor() {
        Vec3d pos = wholePathSelected ? pathBoundingCenter()
                : (selectedAnchorIndex >= 0 ? getAnchorPosition(selectedAnchorIndex) : null);
        if (pos == null) {
            return;
        }
        if (!GizmoManager.get().isActive()) {
            if (wholePathSelected) showGizmoForWholePath();
            else showGizmoForAnchor(selectedAnchorIndex);
            return;
        }
        if (GizmoManager.get().getContext() != null)
            GizmoManager.get().getContext().setMode(com.director.client.gizmo.GizmoMode.TRANSLATE);
        if (lastGizmoPosition == null || lastGizmoPosition.squaredDistanceTo(pos) > GIZMO_SYNC_EPSILON_SQ) {
            GizmoManager.get().setTargetBox(anchorBox(pos));
            GizmoManager.get().setPivot(pos);
            lastGizmoPosition = pos;
        }
        GizmoInteractionController controller = GizmoManager.get().getController();
        if (controller != null && !(controller.getTransformApplier() instanceof ActorPathWaypointTransformApplier)) {
            controller.setRotationHandles(Collections.emptyList());
            controller.setTransformApplier(new ActorPathWaypointTransformApplier(this));
        }
    }

    private void clearAnchorSelection() {
        selectedAnchorIndex = -1;
        wholePathSelected = false;
        lastGizmoPosition = null;
        if (GizmoManager.get().isActive()
                && GizmoManager.get().getController() != null
                && GizmoManager.get().getController().getTransformApplier() instanceof ActorPathWaypointTransformApplier) {
            GizmoManager.get().deactivate();
        }
    }

    private void clearGizmo() {
        selectedAnchorIndex = -1;
        wholePathSelected = false;
        lastGizmoPosition = null;
        if (GizmoManager.get().isActive() && GizmoManager.get().getController() != null
                && GizmoManager.get().getController().getTransformApplier() instanceof ActorPathWaypointTransformApplier) {
            GizmoManager.get().deactivate();
        }
    }

    private void resetState() {
        groundStroke.cancel(null); // discard stroke without restoring into a cleared list
        pathPoints.clear();
        drawing = false;
        selectedAnchorIndex = -1;
        wholePathSelected = false;
        hoveredAnchorIndex = -1;
        insertArmed = false;
        insertPreview = null;
        editingLibraryPathId = null;
        editingClip = null;
        editingTarget = null; editingLibrary = null;
        interpolationMode = ActorRouteClip.InterpolationMode.CATMULL_ROM;
        closedPath = false;
        drawMode = DrawMode.ANCHOR;
        bumpGeometry();
        resetTransientInputState();
        clearGizmo();
    }

    private void resetTransientInputState() {
        lastLeftMouseDown = false;
        lastRightMouseDown = false;
        lastDeleteDown = false;
        lastEscapeDown = false;
        lastEnterDown = false;
        lastEmptyLeftClickMs = 0L;
        if (groundStroke.isActive()) groundStroke.cancel(pathPoints);
        hoveredAnchorIndex = -1;
        insertArmed = false;
        insertPreview = null;
    }

    private static Box anchorBox(Vec3d pos) {
        return new Box(
                pos.x - ANCHOR_BOX_HALF_SIZE, pos.y - ANCHOR_BOX_HALF_SIZE, pos.z - ANCHOR_BOX_HALF_SIZE,
                pos.x + ANCHOR_BOX_HALF_SIZE, pos.y + ANCHOR_BOX_HALF_SIZE, pos.z + ANCHOR_BOX_HALF_SIZE
        );
    }

    private BlockHitResult resolvePlacementHit() {
        // Actor tools suppress block hover rendering, so its last hit can be stale.
        BlockHitResult hit = DirectorInputSystem.raycastFromImGui();
        if (hit != null && hit.getType() == HitResult.Type.BLOCK) {
            return hit;
        }
        return null;
    }

    private static boolean isLeftMouseDown(MinecraftClient client) {
        return GLFW.glfwGetMouseButton(client.getWindow().getHandle(), GLFW.GLFW_MOUSE_BUTTON_LEFT) == GLFW.GLFW_PRESS;
    }

    private static boolean isRightMouseDown(MinecraftClient client) {
        return GLFW.glfwGetMouseButton(client.getWindow().getHandle(), GLFW.GLFW_MOUSE_BUTTON_RIGHT) == GLFW.GLFW_PRESS;
    }

    private static boolean isKeyPressed(MinecraftClient client, int key) {
        return GLFW.glfwGetKey(client.getWindow().getHandle(), key) == GLFW.GLFW_PRESS;
    }

    private boolean isEditingLocked() {
        if (!DirectorServices.isInitialized()) return false;
        var model = DirectorServices.get().containerTimeline().getTimelineModel();
        // Unbound drafts may be edited without a timeline; bound targets require a current model.
        if (model == null) return editingTarget != null;
        return model.isPlaying() || model.isScrubbing()
                || editingTarget != null && !isTargetCurrent();
    }

    private boolean isPlaybackSuspended() {
        var model = DirectorServices.get().containerTimeline().getTimelineModel();
        return model != null && (model.isPlaying() || model.isScrubbing());
    }

    /** Route clip currently loaded into the path tool, if any. */
    public ActorRouteClip getEditingClip() {
        return editingClip;
    }
}
