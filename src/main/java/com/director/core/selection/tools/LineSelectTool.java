package com.director.core.selection.tools;

import com.director.client.renderer.ToolPreviewManager;
import com.director.core.DirectorServices;
import com.director.core.selection.SelectionManager;
import com.director.core.selection.SelectionOperation;
import com.director.core.selection.SelectionOperationSupport;
import com.director.core.selection.SelectionSet;
import com.director.core.selection.SelectionState;
import com.director.core.selection.SelectionTool;
import com.director.core.selection.block_filters.BlockFilter;
import com.director.ui.theme.Icons;
import net.minecraft.client.MinecraftClient;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

public final class LineSelectTool implements SelectionTool, SelectionOperationSupport {
    public static final String ID = "line";
    public static final int MAX_RADIUS = 32;
    private static final int MAX_CANDIDATES = com.director.core.selection.SelectionLimits.maxBlocks();
    private static final int MAX_LENGTH = 4_096;
    private static final int BATCH_SIZE = 16_384;
    private static final long BATCH_BUDGET_NANOS = 2_000_000L;

    private SelectionOperation operation = SelectionOperation.NEW;
    private int radius;
    private World gestureWorld;
    private BlockPos start;
    private BlockPos hover;
    private LineScan scan;

    @Override
    public String getId() {
        return ID;
    }

    @Override
    public String getIcon() {
        return Icons.LINEAR;
    }

    @Override
    public SelectionOperation getOperation() {
        return operation;
    }

    @Override
    public void setOperation(SelectionOperation operation) {
        this.operation = Objects.requireNonNull(operation);
    }

    public int getRadius() {
        return radius;
    }

    public void setRadius(int radius) {
        this.radius = Math.clamp(radius, 0, MAX_RADIUS);
        if (start != null) updatePreview(hover == null ? start : hover);
    }

    @Override
    public void onClick(World world, BlockPos pos, boolean shift) {
        if (world == null || pos == null) return;
        if (gestureWorld != world) resetGesture();
        if (start == null) {
            resetGesture();
            gestureWorld = world;
            start = pos.toImmutable();
            updatePreview(start);
            return;
        }

        BlockPos end = pos.toImmutable();
        if (start.getSquaredDistance(end) > (double) MAX_LENGTH * MAX_LENGTH) {
            showLimit("too_long", MAX_LENGTH);
            return;
        }
        SelectionManager manager = DirectorServices.get().selection();
        scan = new LineScan(start, end, radius, shift ? SelectionOperation.ADD : operation,
            manager.getEffectiveFilterPipeline()::test);
        updatePreview(end);
        start = null;
        hover = null;
        tick(world);
    }

    @Override
    public void onHover(World world, BlockPos pos) {
        if (start == null || gestureWorld != world || Objects.equals(hover, pos)) return;
        hover = pos == null ? null : pos.toImmutable();
        updatePreview(hover == null ? start : hover);
    }

    private void updatePreview(BlockPos end) {
        ToolPreviewManager preview = ToolPreviewManager.getInstance();
        if (start.getSquaredDistance(end) > (double) MAX_LENGTH * MAX_LENGTH) end = start;
        preview.setLineSelectionPreview(start, end,
            radius == 0 ? LineSelectionGeometry.centerLine(start, end) : Set.of());
        if (radius == 0) {
            preview.clearPreview();
        } else {
            preview.setPreviewBox(new Box(
                Math.min(start.getX(), end.getX()), Math.min(start.getY(), end.getY()), Math.min(start.getZ(), end.getZ()),
                Math.max(start.getX(), end.getX()) + 1, Math.max(start.getY(), end.getY()) + 1,
                Math.max(start.getZ(), end.getZ()) + 1).expand(radius));
        }
    }

    @Override
    public void tick(World world) {
        if (gestureWorld == null) return;
        if (gestureWorld != world) {
            resetGesture();
            return;
        }
        if (scan == null) return;
        long deadline = System.nanoTime() + BATCH_BUDGET_NANOS;
        int visited = 0;
        while (scan.candidates.hasNext() && visited < BATCH_SIZE && System.nanoTime() < deadline) {
            BlockPos candidate = scan.candidates.next();
            visited++;
            if (scan.radius > 0 && !LineSelectionGeometry.withinRadius(candidate, scan.start, scan.delta, scan.radius)) {
                continue;
            }
            if (++scan.matchedGeometry > MAX_CANDIDATES) {
                resetGesture();
                showLimit("too_large", MAX_CANDIDATES);
                return;
            }
            if (scan.filter.test(world, candidate, world.getBlockState(candidate))) {
                scan.matches.add(candidate);
            }
        }
        if (!scan.candidates.hasNext()) {
            LineScan complete = scan;
            resetGesture();
            applySelection(complete.operation, complete.matches);
        }
    }

    private void applySelection(SelectionOperation mode, Set<BlockPos> blocks) {
        SelectionManager manager = DirectorServices.get().selection();
        SelectionSet selection = manager.getSelectionSet();
        switch (mode) {
            case NEW -> {
                manager.clearSelection();
                manager.addAllToSelection(blocks);
            }
            case ADD -> manager.addAllToSelection(blocks);
            case SUBTRACT -> selection.removeIf(blocks::contains);
            case INTERSECT -> selection.removeIf(pos -> !blocks.contains(pos));
        }
    }

    @Override
    public SelectionState getCurrentSelection() {
        return SelectionState.of(DirectorServices.get().selection().getSelectionSet().asUnmodifiableSet(), ID);
    }

    @Override
    public void onRightClick(World world, BlockPos pos) {
        if (gestureWorld != null) resetGesture();
        else clearSelection();
    }

    @Override
    public void clearSelection() {
        resetGesture();
        DirectorServices.get().selection().clearSelection();
    }

    @Override
    public void onDeactivate(World world) {
        resetGesture();
    }

    private void resetGesture() {
        gestureWorld = null;
        start = null;
        hover = null;
        scan = null;
        ToolPreviewManager preview = ToolPreviewManager.getInstance();
        preview.clearLineSelectionPreview();
        preview.clearPreview();
    }

    private static void showLimit(String key, int limit) {
        var player = MinecraftClient.getInstance().player;
        if (player != null) player.sendMessage(Text.translatable("gui.director.tool.line." + key, limit), true);
    }

    private static final class LineScan {
        private final BlockPos start;
        private final Vec3d delta;
        private final int radius;
        private final SelectionOperation operation;
        private final BlockFilter filter;
        private final Iterator<BlockPos> candidates;
        private final Set<BlockPos> matches = new LinkedHashSet<>();
        private int matchedGeometry;

        private LineScan(BlockPos start, BlockPos end, int radius, SelectionOperation operation, BlockFilter filter) {
            this.start = start;
            this.delta = Vec3d.of(end.subtract(start));
            this.radius = radius;
            this.operation = operation;
            this.filter = filter;
            this.candidates = radius == 0 ? LineSelectionGeometry.centerLine(start, end).iterator()
                : LineSelectionGeometry.sweepCandidates(start, end, radius);
        }
    }
}
