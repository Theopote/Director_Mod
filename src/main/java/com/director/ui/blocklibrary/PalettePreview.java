package com.director.ui.blocklibrary;

import com.director.core.voxel.StructureBlocks;
import com.director.core.voxel.VoxelStructure.State;
import com.director.ui.blocklibrary.BlockLibraryStore.Choice;
import com.director.ui.theme.UITheme;
import imgui.ImGui;
import net.minecraft.client.MinecraftClient;
import java.util.*;

/** Per-dialog color cache. No graphics resources are owned by the picker. */
final class PalettePreview {
    private final Map<State,Integer> cache = new LinkedHashMap<>();

    void clear() { cache.clear(); }

    static float[] boundaries(List<Choice> choices,boolean weighted) {
        int total = weighted ? choices.stream().mapToInt(Choice::weight).sum() : choices.size();
        float[] points = new float[choices.size()+1];
        int sum = 0;
        for (int i=0;i<choices.size();i++) {
            sum += weighted ? choices.get(i).weight() : 1;
            points[i+1] = (float)sum/total;
        }
        return points;
    }

    private int color(State state) {
        if (cache.size()>=512 && !cache.containsKey(state)) cache.remove(cache.keySet().iterator().next());
        int rgb = cache.computeIfAbsent(state,BlockTextureColor::preview);
        return rgb<0 ? 0xff666666 : ImGui.getColorU32((rgb>>16)/255f,(rgb>>8&255)/255f,(rgb&255)/255f,1);
    }

    void draw(List<Choice> choices,boolean weighted,boolean gradient,float width,
              BlockThumbnail thumbnails,int texture) {
        if (choices.isEmpty()) return;
        int n = choices.size();
        float height = UITheme.scaled(16f);
        float left = ImGui.getCursorScreenPosX(), top = ImGui.getCursorScreenPosY();
        ImGui.dummy(width,height);
        if (!ImGui.isItemVisible()) return;
        var draw = ImGui.getWindowDrawList();
        float[] points = boundaries(choices,weighted);
        int hovered = -1;
        float mouse = ImGui.getMousePosX();
        for (int i=0;i<n;i++) {
            float x0 = left + width*points[i], x1 = left + width*points[i+1];
            if (mouse>=x0 && mouse<x1) hovered=i;
            int rgb = color(choices.get(i).block());
            draw.addRectFilled(x0,top,x1,top+height,rgb);
        }
        if (gradient && n>1) {
            // Gradient stops are evenly spaced, independent of mixture weights.
            for (int i=0;i<n-1;i++) {
                int a = color(choices.get(i).block()), b = color(choices.get(i+1).block());
                draw.addRectFilledMultiColor(left+width*i/(n-1),top,left+width*(i+1)/(n-1),top+height*.65f,a,b,b,a);
            }
        }
        if (texture==0 || hovered<0 || !ImGui.isItemHovered()) return;
        var item = choices.get(hovered);
        ImGui.beginTooltip();
        try {
            if (texture!=0) {
                float size = UITheme.scaled(48f);
                var model = MinecraftClient.getInstance().getBlockRenderManager()
                        .getModel(StructureBlocks.resolveForSelection(item.block()));
                thumbnails.draw(model,texture,ImGui.getCursorScreenPosX(),ImGui.getCursorScreenPosY(),size);
                ImGui.dummy(size,size);
            }
            ImGui.textUnformatted((hovered+1)+" / "+n+"   "+item.block().id());
            if (weighted) ImGui.textUnformatted(String.format(Locale.ROOT,"%.1f%%",
                    (points[hovered+1]-points[hovered])*100));
            if (cache.getOrDefault(item.block(),-1)<0) ImGui.textDisabled(BlockPicker.tr("approxMissing"));
        } catch (IllegalArgumentException unavailable) {
            ImGui.textUnformatted(item.block().id());
        } finally { ImGui.endTooltip(); }
    }
}
