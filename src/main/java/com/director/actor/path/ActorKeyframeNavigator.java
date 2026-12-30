package com.director.actor.path;

import it.unimi.dsi.fastutil.longs.Long2DoubleOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import net.minecraft.block.BlockState;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.util.shape.VoxelShape;
import net.minecraft.world.World;
import org.joml.Vector3f;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.PriorityQueue;

/**
 * Bounded deterministic 3D A* ground navigator with high-cost wall-climb fallback.
 *
 * <p>Designed for baking deterministic actor movement paths between two POSITION keyframes:
 * <ul>
 *   <li>Walks flat ground, 1-block steps/stairs, and drops up to 3 blocks while routing around
 *       walls &ge;2 blocks tall.</li>
 *   <li>When no walkable ground path exists (e.g., walled enclosure or sheer cliff), automatically
 *       falls back to climbing adjacent solid wall faces at a high movement cost ({@value #CLIMB_COST}x
 *       normal walk), flagging {@link NavigationResult#usedClimb()}.</li>
 *   <li>Strictly bounded in both search volume and node expansions so baking never stalls the
 *       render thread and produces 100% deterministic waypoints for playback, scrubbing, and export.</li>
 * </ul>
 */
public final class ActorKeyframeNavigator {

    public static final int DEFAULT_HORIZONTAL_PAD = 16;
    public static final int DEFAULT_VERTICAL_PAD = 16;
    public static final int DEFAULT_MAX_EXPANSIONS = 12_000;
    public static final int MAX_DROP_DOWN = 3;

    private static final double WALK_COST = 1.0;
    private static final double DIAG_COST = 1.4142135623730951;
    private static final double STEP_UP_COST = 1.35;
    private static final double DROP_STEP_PENALTY = 0.35;
    /** High cost ensures A* always detours around walls when a ground route exists, climbing only as fallback. */
    private static final double CLIMB_COST = 8.0;
    private static final double LEDGE_EXIT_COST = 2.0;

    private static final int[] CARDINAL_DX = { 1, -1, 0, 0 };
    private static final int[] CARDINAL_DZ = { 0, 0, 1, -1 };
    private static final int[] DIAG_DX = { 1, 1, -1, -1 };
    private static final int[] DIAG_DZ = { 1, -1, 1, -1 };

    private ActorKeyframeNavigator() {}

    /** Pure, testable block-collision grid abstraction. */
    public interface TerrainGrid {
        boolean isSolid(int x, int y, int z);

        default double topSurfaceY(int x, int y, int z) {
            return y + 1.0;
        }

        default int minY() { return -64; }
        default int maxY() { return 320; }

        static TerrainGrid fromWorld(World world) {
            if (world == null) return null;
            return new TerrainGrid() {
                private final BlockPos.Mutable pos = new BlockPos.Mutable();

                @Override
                public boolean isSolid(int x, int y, int z) {
                    pos.set(x, y, z);
                    BlockState state = world.getBlockState(pos);
                    VoxelShape shape = state.getCollisionShape(world, pos);
                    return !shape.isEmpty() && shape.getMax(Direction.Axis.Y) > 0.05;
                }

                @Override
                public double topSurfaceY(int x, int y, int z) {
                    pos.set(x, y, z);
                    BlockState state = world.getBlockState(pos);
                    VoxelShape shape = state.getCollisionShape(world, pos);
                    if (shape.isEmpty()) return y;
                    double maxY = shape.getMax(Direction.Axis.Y);
                    return Double.isFinite(maxY) ? y + maxY : y + 1.0;
                }

                @Override public int minY() { return world.getBottomY(); }
                @Override public int maxY() { return world.getTopYInclusive(); }
            };
        }
    }

    public record NavigationResult(boolean found, boolean usedClimb, List<Vector3f> waypoints, String message) {
        public static NavigationResult failure(String msg) {
            return new NavigationResult(false, false, List.of(), msg);
        }
    }

    private record OpenNode(long key, double f, double g) implements Comparable<OpenNode> {
        @Override
        public int compareTo(OpenNode o) {
            int cmp = Double.compare(this.f, o.f);
            return cmp != 0 ? cmp : Double.compare(this.g, o.g);
        }
    }

    public static NavigationResult solve(Vector3f start, Vector3f goal, TerrainGrid grid) {
        return solve(start, goal, grid, DEFAULT_HORIZONTAL_PAD, DEFAULT_VERTICAL_PAD, DEFAULT_MAX_EXPANSIONS);
    }

    public static NavigationResult solve(Vector3f start, Vector3f goal, TerrainGrid grid,
                                         int horizontalPad, int verticalPad, int maxExpansions) {
        if (start == null || goal == null || !start.isFinite() || !goal.isFinite()) {
            return NavigationResult.failure("起点或终点坐标无效");
        }
        if (grid == null) {
            return NavigationResult.failure("当前世界不可用，无法寻路");
        }
        if (start.distanceSquared(goal) < 1e-4f) {
            return new NavigationResult(true, false, List.of(new Vector3f(start), new Vector3f(goal)), "起终点重合");
        }

        int sx = (int) Math.floor(start.x);
        int sy = snapFeetY(sx, (int) Math.floor(start.y + 0.05), (int) Math.floor(start.z), grid);
        int sz = (int) Math.floor(start.z);

        int gx = (int) Math.floor(goal.x);
        int gy = snapFeetY(gx, (int) Math.floor(goal.y + 0.05), (int) Math.floor(goal.z), grid);
        int gz = (int) Math.floor(goal.z);

        int minX = Math.min(sx, gx) - Math.max(4, horizontalPad);
        int maxX = Math.max(sx, gx) + Math.max(4, horizontalPad);
        int minZ = Math.min(sz, gz) - Math.max(4, horizontalPad);
        int maxZ = Math.max(sz, gz) + Math.max(4, horizontalPad);
        int minY = Math.max(grid.minY() + 1, Math.min(sy, gy) - Math.max(4, verticalPad));
        int maxY = Math.min(grid.maxY() - 2, Math.max(sy, gy) + Math.max(4, verticalPad));

        long startKey = BlockPos.asLong(sx, sy, sz);
        long goalKey = BlockPos.asLong(gx, gy, gz);
        if (startKey == goalKey) {
            return new NavigationResult(true, false, List.of(new Vector3f(start), new Vector3f(goal)), "同格直达");
        }

        PriorityQueue<OpenNode> open = new PriorityQueue<>();
        Long2DoubleOpenHashMap gScore = new Long2DoubleOpenHashMap();
        gScore.defaultReturnValue(Double.POSITIVE_INFINITY);
        Long2LongOpenHashMap cameFrom = new Long2LongOpenHashMap();
        cameFrom.defaultReturnValue(Long.MIN_VALUE);

        gScore.put(startKey, 0.0);
        open.add(new OpenNode(startKey, heuristic(sx, sy, sz, gx, gy, gz), 0.0));

        int expansions = 0;
        boolean found = false;

        while (!open.isEmpty() && expansions < maxExpansions) {
            OpenNode curr = open.poll();
            if (curr.g > gScore.get(curr.key) + 1e-9) {
                continue;
            }
            if (curr.key == goalKey) {
                found = true;
                break;
            }
            expansions++;

            int cx = BlockPos.unpackLongX(curr.key);
            int cy = BlockPos.unpackLongY(curr.key);
            int cz = BlockPos.unpackLongZ(curr.key);
            boolean standingOnGround = grid.isSolid(cx, cy - 1, cz);

            // 1. Cardinal walk / 1-block step-up / drop-down (1..MAX_DROP_DOWN)
            for (int d = 0; d < 4; d++) {
                int nx = cx + CARDINAL_DX[d];
                int nz = cz + CARDINAL_DZ[d];
                if (nx < minX || nx > maxX || nz < minZ || nz > maxZ) continue;

                // 1a. Flat walk or ledge exit after wall climb
                if (hasHeadroom(nx, cy, nz, grid) && grid.isSolid(nx, cy - 1, nz)) {
                    double stepCost = standingOnGround ? WALK_COST : LEDGE_EXIT_COST;
                    relax(curr.key, BlockPos.asLong(nx, cy, nz), curr.g + stepCost, gx, gy, gz, gScore, cameFrom, open);
                    continue;
                }

                // 1b. Step up 1 block (stairs / slabs / 1-block ledge)
                if (standingOnGround && cy + 1 <= maxY
                        && !grid.isSolid(cx, cy + 2, cz)
                        && hasHeadroom(nx, cy + 1, nz, grid)
                        && grid.isSolid(nx, cy, nz)) {
                    relax(curr.key, BlockPos.asLong(nx, cy + 1, nz), curr.g + STEP_UP_COST, gx, gy, gz, gScore, cameFrom, open);
                    continue;
                }

                // 1c. Step down 1..MAX_DROP_DOWN blocks (must have headroom at current y to step out)
                if (standingOnGround && hasHeadroom(nx, cy, nz, grid)) {
                    for (int drop = 1; drop <= MAX_DROP_DOWN; drop++) {
                        int ny = cy - drop;
                        if (ny < minY) break;
                        if (grid.isSolid(nx, ny, nz)) break;
                        if (grid.isSolid(nx, ny - 1, nz)) {
                            relax(curr.key, BlockPos.asLong(nx, ny, nz),
                                    curr.g + WALK_COST + DROP_STEP_PENALTY * drop,
                                    gx, gy, gz, gScore, cameFrom, open);
                            break;
                        }
                    }
                }
            }

            // 2. Diagonal flat walk (requires both adjacent cardinal cells clear to prevent corner clipping)
            if (standingOnGround) {
                for (int d = 0; d < 4; d++) {
                    int nx = cx + DIAG_DX[d];
                    int nz = cz + DIAG_DZ[d];
                    if (nx < minX || nx > maxX || nz < minZ || nz > maxZ) continue;
                    if (hasHeadroom(nx, cy, nz, grid)
                            && grid.isSolid(nx, cy - 1, nz)
                            && hasHeadroom(cx + DIAG_DX[d], cy, cz, grid)
                            && hasHeadroom(cx, cy, cz + DIAG_DZ[d], grid)) {
                        relax(curr.key, BlockPos.asLong(nx, cy, nz), curr.g + DIAG_COST, gx, gy, gz, gScore, cameFrom, open);
                    }
                }
            }

            // 3. High-cost wall climb (up / down) when adjacent to a solid wall face
            if (cy + 1 <= maxY && hasHeadroom(cx, cy + 1, cz, grid) && hasAdjacentWall(cx, cy + 1, cz, grid)) {
                relax(curr.key, BlockPos.asLong(cx, cy + 1, cz), curr.g + CLIMB_COST, gx, gy, gz, gScore, cameFrom, open);
            }
            if (cy - 1 >= minY && hasHeadroom(cx, cy - 1, cz, grid) && hasAdjacentWall(cx, cy - 1, cz, grid)) {
                relax(curr.key, BlockPos.asLong(cx, cy - 1, cz), curr.g + CLIMB_COST, gx, gy, gz, gScore, cameFrom, open);
            }
        }

        if (!found) {
            return NavigationResult.failure("范围内未找到可达路径（已搜索 " + expansions + " 格）");
        }

        // Reconstruct grid path
        List<Long> rawKeys = new ArrayList<>();
        long k = goalKey;
        while (k != Long.MIN_VALUE) {
            rawKeys.add(k);
            if (k == startKey) break;
            k = cameFrom.get(k);
        }
        Collections.reverse(rawKeys);

        boolean usedClimb = false;
        List<Vector3f> dense = new ArrayList<>(rawKeys.size());
        for (int i = 0; i < rawKeys.size(); i++) {
            long cell = rawKeys.get(i);
            int x = BlockPos.unpackLongX(cell);
            int y = BlockPos.unpackLongY(cell);
            int z = BlockPos.unpackLongZ(cell);
            if (i > 0) {
                long prevCell = rawKeys.get(i - 1);
                int px = BlockPos.unpackLongX(prevCell);
                int py = BlockPos.unpackLongY(prevCell);
                int pz = BlockPos.unpackLongZ(prevCell);
                if (x == px && z == pz && y != py) {
                    usedClimb = true;
                }
            }
            if (i == 0) {
                dense.add(new Vector3f(start));
            } else if (i == rawKeys.size() - 1) {
                dense.add(new Vector3f(goal));
            } else {
                double wy = grid.isSolid(x, y - 1, z) ? grid.topSurfaceY(x, y - 1, z) : y;
                dense.add(new Vector3f(x + 0.5f, (float) wy, z + 0.5f));
            }
        }

        List<Vector3f> simplified = simplifyCollinear(dense);
        String msg = usedClimb
                ? String.format("已烘焙 %d 个航点（含爬墙翻越）", simplified.size())
                : String.format("已烘焙 %d 个航点（地面绕障）", simplified.size());
        return new NavigationResult(true, usedClimb, List.copyOf(simplified), msg);
    }

    private static void relax(long fromKey, long toKey, double tentativeG,
                              int gx, int gy, int gz,
                              Long2DoubleOpenHashMap gScore,
                              Long2LongOpenHashMap cameFrom,
                              PriorityQueue<OpenNode> open) {
        if (tentativeG + 1e-9 < gScore.get(toKey)) {
            gScore.put(toKey, tentativeG);
            cameFrom.put(toKey, fromKey);
            int tx = BlockPos.unpackLongX(toKey);
            int ty = BlockPos.unpackLongY(toKey);
            int tz = BlockPos.unpackLongZ(toKey);
            open.add(new OpenNode(toKey, tentativeG + heuristic(tx, ty, tz, gx, gy, gz), tentativeG));
        }
    }

    private static double heuristic(int x, int y, int z, int gx, int gy, int gz) {
        int dx = Math.abs(x - gx);
        int dy = Math.abs(y - gy);
        int dz = Math.abs(z - gz);
        int minXZ = Math.min(dx, dz);
        int maxXZ = Math.max(dx, dz);
        return (maxXZ - minXZ) * WALK_COST + minXZ * DIAG_COST + dy * 1.1;
    }

    private static boolean hasHeadroom(int x, int y, int z, TerrainGrid grid) {
        return !grid.isSolid(x, y, z) && !grid.isSolid(x, y + 1, z);
    }

    private static boolean hasAdjacentWall(int x, int y, int z, TerrainGrid grid) {
        for (int d = 0; d < 4; d++) {
            int nx = x + CARDINAL_DX[d];
            int nz = z + CARDINAL_DZ[d];
            if (grid.isSolid(nx, y, nz) || grid.isSolid(nx, y - 1, nz)) {
                return true;
            }
        }
        return false;
    }

    private static int snapFeetY(int x, int y, int z, TerrainGrid grid) {
        if (hasHeadroom(x, y, z, grid) && grid.isSolid(x, y - 1, z)) {
            return y;
        }
        for (int dy = 1; dy <= 3; dy++) {
            if (hasHeadroom(x, y - dy, z, grid) && grid.isSolid(x, y - dy - 1, z)) return y - dy;
            if (hasHeadroom(x, y + dy, z, grid) && grid.isSolid(x, y + dy - 1, z)) return y + dy;
        }
        return y;
    }

    private static List<Vector3f> simplifyCollinear(List<Vector3f> points) {
        if (points.size() <= 2) return points;
        List<Vector3f> out = new ArrayList<>(points.size());
        out.add(points.get(0));
        for (int i = 1; i < points.size() - 1; i++) {
            Vector3f a = out.get(out.size() - 1);
            Vector3f b = points.get(i);
            Vector3f c = points.get(i + 1);
            float abx = b.x - a.x, aby = b.y - a.y, abz = b.z - a.z;
            float bcx = c.x - b.x, bcy = c.y - b.y, bcz = c.z - b.z;
            float abLen = (float) Math.sqrt(abx * abx + aby * aby + abz * abz);
            float bcLen = (float) Math.sqrt(bcx * bcx + bcy * bcy + bcz * bcz);
            if (abLen < 1e-4f || bcLen < 1e-4f) continue;
            float dot = (abx * bcx + aby * bcy + abz * bcz) / (abLen * bcLen);
            if (dot < 0.9995f) {
                out.add(b);
            }
        }
        out.add(points.get(points.size() - 1));
        return out;
    }

    /**
     * Samples a baked waypoint polyline at normalized arc-length fraction {@code t in [0..1]}.
     *
     * @return {@code true} if the active sub-segment is primarily vertical (wall climb)
     */
    public static boolean samplePolyline(List<Vector3f> waypoints, float t, Vector3f outPos) {
        int n = waypoints.size();
        if (n == 0) return false;
        if (n == 1 || t <= 0f) {
            outPos.set(waypoints.get(0));
            return false;
        }
        if (t >= 1f) {
            outPos.set(waypoints.get(n - 1));
            return false;
        }
        double totalLen = polylineLength(waypoints);
        if (totalLen <= 1e-6) {
            outPos.set(waypoints.get(0));
            return false;
        }
        double targetDist = t * totalLen;
        double acc = 0.0;
        for (int i = 0; i < n - 1; i++) {
            Vector3f a = waypoints.get(i);
            Vector3f b = waypoints.get(i + 1);
            double dx = b.x - a.x, dy = b.y - a.y, dz = b.z - a.z;
            double segLen = Math.sqrt(dx * dx + dy * dy + dz * dz);
            if (segLen <= 1e-6) continue;
            if (acc + segLen >= targetDist || i == n - 2) {
                float u = (float) Math.max(0.0, Math.min(1.0, (targetDist - acc) / segLen));
                outPos.set(
                        (float) (a.x + dx * u),
                        (float) (a.y + dy * u),
                        (float) (a.z + dz * u));
                double horiz = Math.sqrt(dx * dx + dz * dz);
                return Math.abs(dy) > 0.15 && Math.abs(dy) > horiz * 1.25;
            }
            acc += segLen;
        }
        outPos.set(waypoints.get(n - 1));
        return false;
    }

    public static double polylineLength(List<Vector3f> waypoints) {
        if (waypoints == null || waypoints.size() < 2) return 0.0;
        double total = 0.0;
        for (int i = 0; i < waypoints.size() - 1; i++) {
            total += waypoints.get(i).distance(waypoints.get(i + 1));
        }
        return total;
    }
}
