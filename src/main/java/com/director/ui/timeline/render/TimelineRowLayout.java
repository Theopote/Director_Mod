package com.director.ui.timeline.render;

import java.util.Arrays;

/** Immutable display layout. Child rows belong to a track, not to the persisted track list. */
public final class TimelineRowLayout {
    private final float[] offsets;
    private final float[] headerHeights;
    private final float gap;
    private final boolean hasVisibleTracks;

    public TimelineRowLayout(float headerHeight, float gap, float childHeight, int... childCounts) {
        this(uniformHeights(headerHeight, childCounts.length), gap, childHeight, childCounts);
        if (!Float.isFinite(headerHeight) || headerHeight <= 0) throw new IllegalArgumentException("Invalid header height");
    }

    public TimelineRowLayout(float[] headerHeights, float gap, float childHeight, int... childCounts) {
        if (headerHeights.length != childCounts.length || !Float.isFinite(gap) || gap < 0
                || !Float.isFinite(childHeight) || childHeight <= 0) {
            throw new IllegalArgumentException("Invalid row dimensions");
        }
        this.headerHeights = headerHeights.clone();
        this.gap = gap;
        offsets = new float[childCounts.length + 1];
        boolean anyVisible = false;
        for (int i = 0; i < childCounts.length; i++) {
            if (childCounts[i] < 0) throw new IllegalArgumentException("Negative child count");
            float headerHeight = this.headerHeights[i];
            if (!Float.isFinite(headerHeight) || headerHeight < 0) throw new IllegalArgumentException("Invalid header height");
            if (headerHeight == 0f) {
                offsets[i + 1] = offsets[i];
            } else {
                anyVisible = true;
                offsets[i + 1] = offsets[i] + headerHeight + gap + childCounts[i] * childHeight;
            }
            if (!Float.isFinite(offsets[i + 1])) throw new IllegalArgumentException("Layout overflow");
        }
        this.hasVisibleTracks = anyVisible;
    }

    private static float[] uniformHeights(float height, int count) {
        float[] heights = new float[count];
        Arrays.fill(heights, height);
        return heights;
    }

    public float headerHeight(int index) { return headerHeights[index]; }
    public boolean isHidden(int index) { return headerHeights[index] <= 0f; }

    public int trackCount() { return offsets.length - 1; }
    public float trackTop(int index) { return offsets[index]; }
    public float totalHeight() { return !hasVisibleTracks ? 0 : Math.max(0f, offsets[trackCount()] - gap); }

    /** Includes child rows and gaps; callers doing clip/header hits must check header bounds. */
    public int ownerAt(float contentY) {
        if (!hasVisibleTracks || !Float.isFinite(contentY) || contentY < 0 || contentY >= totalHeight()) return -1;
        int index = Arrays.binarySearch(offsets, contentY);
        int owner = index >= 0 ? index : -index - 2;
        int count = trackCount();
        // Skip over zero-height hidden tracks sharing the same offset.
        while (owner >= 0 && owner < count && offsets[owner + 1] == offsets[owner]) {
            owner++;
        }
        return owner >= 0 && owner < count ? owner : -1;
    }

    public int headerAt(float contentY) {
        int owner = ownerAt(contentY);
        return owner >= 0 && contentY < offsets[owner] + headerHeight(owner) ? owner : -1;
    }

    public int[] visibleRange(float scrollY, float height) {
        if (!hasVisibleTracks || !Float.isFinite(scrollY) || !Float.isFinite(height) || height <= 0
                || trackCount() == 0 || scrollY >= totalHeight() || scrollY + height <= 0) {
            return new int[]{-1, -1};
        }
        int first = ownerAt(Math.max(0, scrollY));
        float lastY = Math.nextDown(Math.min(totalHeight(), scrollY + height));
        int last = ownerAt(lastY);
        if (first < 0 || last < 0) return new int[]{-1, -1};
        return new int[]{first, last};
    }
}
