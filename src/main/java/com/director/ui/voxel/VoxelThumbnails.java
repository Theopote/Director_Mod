package com.director.ui.voxel;

import com.director.core.voxel.VoxelGraphic;
import imgui.ImGui;
import imgui.flag.ImGuiCol;
import java.util.*;

/** Small front silhouettes. Compress occupied runs once per visible asset. */
public final class VoxelThumbnails {
    private record Preview(VoxelGraphic source, List<int[]> runs) {}
    private final Map<UUID,Preview> cache = new LinkedHashMap<>(64,.75f,true) {
        protected boolean removeEldestEntry(Map.Entry<UUID,Preview> e) { return size()>96; }
    };

    public void clear() { cache.clear(); }

    private Preview bake(VoxelGraphic g) {
        var mask=g.cells();
        var pixels=new BitSet(48*32);
        double ratio=Math.min(48d/g.width(),32d/g.height());
        for (int i=mask.nextSetBit(0);i>=0;i=mask.nextSetBit(i+1)) {
            double x=24+(i%g.width()-g.width()*.5)*ratio;
            double y=16+(i/g.width()-g.height()*.5)*ratio;
            int left=Math.max(0,(int)x), top=Math.max(0,(int)y);
            int right=Math.min(48,Math.max(left+1,(int)(x+ratio)));
            int bottom=Math.min(32,Math.max(top+1,(int)(y+ratio)));
            for (int row=top;row<bottom;row++) pixels.set(row*48+left,row*48+right);
        }
        var runs=new ArrayList<int[]>();
        for (int i=pixels.nextSetBit(0);i>=0;) {
            int end=Math.min((i/48+1)*48,pixels.nextClearBit(i));
            runs.add(new int[]{i%48,i/48,end-i});
            i=pixels.nextSetBit(end);
        }
        return new Preview(g,runs);
    }

    public void draw(UUID id,VoxelGraphic g) {
        float x=ImGui.getCursorScreenPosX(), y=ImGui.getCursorScreenPosY();
        ImGui.dummy(52,36);
        if (!ImGui.isItemVisible()) return;
        var p=cache.get(id);
        if (p==null || p.source()!=g) { p=bake(g); cache.put(id,p); }
        var draw=ImGui.getWindowDrawList();
        draw.addRectFilled(x,y,x+52,y+36,ImGui.getColorU32(ImGuiCol.FrameBg),3);
        int color=ImGui.getColorU32(ImGuiCol.Text);
        for (var r:p.runs()) draw.addRectFilled(x+2+r[0],y+2+r[1],x+2+r[0]+r[2],y+3+r[1],color);
    }
}
