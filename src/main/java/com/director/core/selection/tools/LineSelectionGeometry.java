/*
 * Adapted from Beatblock_Mod's BlockSelectionLine.
 * Copyright (c) 2026 BeatBlock Team
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */
package com.director.core.selection.tools;

import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;

import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.NoSuchElementException;
import java.util.Set;

final class LineSelectionGeometry {
    private static final double STEP = 0.25;

    private LineSelectionGeometry() {}

    static Set<BlockPos> centerLine(BlockPos start, BlockPos end) {
        Vec3d center = Vec3d.ofCenter(start);
        Vec3d delta = Vec3d.ofCenter(end).subtract(center);
        double length = delta.length();
        int steps = (int) Math.ceil(length / STEP);
        Set<BlockPos> blocks = new LinkedHashSet<>();
        blocks.add(start);
        for (int step = 1; step < steps; step++) {
            blocks.add(BlockPos.ofFloored(center.add(delta.multiply(step * STEP / length))));
        }
        blocks.add(end);
        return blocks;
    }

    static Iterator<BlockPos> sweepCandidates(BlockPos start, BlockPos end, int radius) {
        int dx = Math.abs(end.getX() - start.getX());
        int dy = Math.abs(end.getY() - start.getY());
        int dz = Math.abs(end.getZ() - start.getZ());
        // Permute the dominant axis to X so slices stay narrow even on long diagonals.
        int axis = dx >= dy && dx >= dz ? 0 : dy >= dz ? 1 : 2;
        BlockPos a = swapAxis(start, axis);
        BlockPos b = swapAxis(end, axis);
        int run = b.getX() - a.getX();
        int lastX = Math.max(a.getX(), b.getX()) + radius;
        // The nearest point can shift by at most one radius on the dominant axis.
        int padding = radius * 2;
        int width = padding * 2 + 1;
        return new Iterator<>() {
            private int x = Math.min(a.getX(), b.getX()) - radius;
            private int row;
            private int column;
            private int minY;
            private int minZ;

            @Override
            public boolean hasNext() {
                return x <= lastX;
            }

            @Override
            public BlockPos next() {
                if (!hasNext()) throw new NoSuchElementException();
                if (row == 0 && column == 0) {
                    double t = run == 0 ? 0 : Math.clamp((double) (x - a.getX()) / run, 0.0, 1.0);
                    minY = (int) Math.floor(a.getY() + t * (b.getY() - a.getY())) - padding;
                    minZ = (int) Math.floor(a.getZ() + t * (b.getZ() - a.getZ())) - padding;
                }
                BlockPos result = swapAxis(new BlockPos(x, minY + row, minZ + column), axis);
                if (++column == width) {
                    column = 0;
                    if (++row == width) {
                        row = 0;
                        x++;
                    }
                }
                return result;
            }
        };
    }

    static boolean withinRadius(BlockPos pos, BlockPos start, Vec3d delta, int radius) {
        double x = pos.getX() - start.getX();
        double y = pos.getY() - start.getY();
        double z = pos.getZ() - start.getZ();
        double lengthSquared = delta.lengthSquared();
        double t = lengthSquared == 0 ? 0 : Math.clamp((x * delta.x + y * delta.y + z * delta.z) / lengthSquared, 0, 1);
        x -= t * delta.x;
        y -= t * delta.y;
        z -= t * delta.z;
        return x * x + y * y + z * z <= radius * radius + 1e-10;
    }

    private static BlockPos swapAxis(BlockPos pos, int axis) {
        return switch (axis) {
            case 1 -> new BlockPos(pos.getY(), pos.getX(), pos.getZ());
            case 2 -> new BlockPos(pos.getZ(), pos.getY(), pos.getX());
            default -> pos;
        };
    }
}
