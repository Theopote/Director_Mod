package com.director.client.renderer;

import com.director.core.voxel.VoxelClip;
import com.director.core.voxel.VoxelStructure;
import java.util.WeakHashMap;

/** Render-thread only. A hidden clip never reports a stale submission count. */
public final class VoxelRenderStats {
    private static final WeakHashMap<VoxelClip,VoxelRenderStats> samples = new WeakHashMap<>();
    private static long pass;
    private final VoxelStructure structure;
    private long lastPass, hits, lookups;
    private int submitted;
    private boolean dynamic;

    private VoxelRenderStats(VoxelStructure structure) { this.structure = structure; }

    static void clear() { samples.clear(); }
    static void nextPass() { pass++; }

    static VoxelRenderStats begin(VoxelClip clip, boolean dynamic) {
        var stats = samples.get(clip);
        if (stats==null || stats.structure!=clip.graphic().structure()) {
            stats = new VoxelRenderStats(clip.graphic().structure());
            samples.put(clip,stats);
        }
        stats.lastPass = pass;
        stats.submitted = 0;
        stats.dynamic = dynamic;
        return stats;
    }

    static void lookup(VoxelClip clip, boolean hit) {
        var stats = samples.get(clip);
        stats.lookups++;
        if (hit) stats.hits++;
    }

    void submit(int count) { submitted += count; }

    public static VoxelRenderStats current(VoxelClip clip) {
        var stats = samples.get(clip);
        return stats!=null && stats.lastPass==pass && stats.structure==clip.graphic().structure() ? stats : null;
    }

    public int submitted() { return submitted; }
    public boolean dynamic() { return dynamic; }
    public long lookups() { return lookups; }
    public long hits() { return hits; }
    public int percent() { return lookups==0 ? 0 : (int)Math.round(100d*hits/lookups); }
}
