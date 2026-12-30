package com.director.ui.properties.tool;

import com.director.client.renderer.ContainerBoundsRenderer;
import com.director.core.container.commands.DeleteWorldBlocksCommand;
import com.director.core.container.commands.ReplaceSelectionCommand;
import com.director.core.container.commands.ReplacementDistribution;
import com.director.core.selection.SelectionSet;
import com.director.core.voxel.VoxelStructure.State;
import com.director.i18n.DirectorI18n;
import com.director.ui.blocklibrary.BlockPicker;
import com.director.ui.timeline.commands.TimelineCommand;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import imgui.ImGui;
import imgui.flag.ImGuiWindowFlags;
import imgui.type.ImInt;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderContext;
import net.minecraft.client.MinecraftClient;
import java.util.*;

import static com.director.ui.blocklibrary.BlockPicker.tr;

public final class SelectionReplacementPanel {
    private final BlockPicker from = new BlockPicker(), to = new BlockPicker();
    private List<State> sources = List.of(), targets = List.of();
    private List<Integer> weights;
    private final ImInt percent = new ImInt(100), seed = new ImInt(0);
    private final ImInt pattern=new ImInt(0), noiseScale=new ImInt(8);
    private boolean all, mapping, exact, accepted, reverse;
    private String error;
    private final Map<String,Integer> counts = new TreeMap<>();
    private static ReplaceSelectionCommand plan;
    private static boolean visible, outlines;
    private static boolean textures=true;

    public static void clearPreview() {
        plan=null;
        visible=false;
    }

    public static void endPanelPass() {
        if (!visible) plan=null;
        visible=false;
    }

    public static void renderPreview(WorldRenderContext ctx) {
        var client=MinecraftClient.getInstance();
        if (plan==null || !(client.currentScreen instanceof com.director.ui.DirectorScreen)
                || ctx.matrices()==null || ctx.consumers()==null || !plan.current()) return;
        if (textures) com.director.client.renderer.VoxelRenderer.renderReplacement(ctx,plan.targets());
        if (!outlines && textures) return;
        var camera=client.gameRenderer.getCamera().getPos();
        var lines=ctx.consumers().getBuffer(net.minecraft.client.render.RenderLayer.getLines());
        var matrix=ctx.matrices().peek().getPositionMatrix();
        for (var pos:plan.targets().keySet())
            ContainerBoundsRenderer.drawBoxEdges(lines,matrix,new net.minecraft.util.math.Box(pos)
                    .offset(-camera.x,-camera.y,-camera.z).expand(.012),1f,.55f,.1f,1f);
    }

    void draw(SelectionSet selection) {
        if (!ImGui.collapsingHeader(tr("replaceSelection"))) return;
        ImGui.textWrapped(tr("replaceLimits"));
        if (ImGui.checkbox(tr("mapOrder"),mapping)) {
            mapping=!mapping;
            all=false;
        }
        if (!mapping && ImGui.checkbox(tr("replaceAllSafe"),all)) all=!all;
        if (!all) {
            if (ImGui.checkbox(tr("exact"),exact)) exact=!exact;
            ImGui.textUnformatted(tr("replaceFrom")+" ("+sources.size()+")");
            ImGui.pushID("replaceSource");
            try { sources=from.draw(sources,false); }
            finally { ImGui.popID(); }
        }
        ImGui.textUnformatted(tr("replaceTo")+" ("+targets.size()+")");
        ImGui.pushID("replaceTarget");
        try {
            targets=mapping ? to.drawMapping(targets,weights) : to.draw(targets,true,weights);
            if (to.confirmed()) weights=to.weights();
        } finally { ImGui.popID(); }
        boolean mismatch=mapping && sources.size()!=targets.size();
        if (mismatch) ImGui.textWrapped(tr("mapMismatch"));
        else if (mapping && ImGui.treeNode(tr("mapOrder")+"###pairs")) {
            for (int i=0;i<sources.size();i++)
                ImGui.textUnformatted(sources.get(i).id()+" -> "+targets.get(i).id());
            ImGui.treePop();
        }
        boolean spatial=!mapping && targets.size()>1;
        if (spatial) ImGui.combo(tr("replacePattern"),pattern,tr("replacePatterns").split(","));
        var distribution=spatial ? ReplacementDistribution.values()[pattern.get()] : ReplacementDistribution.RANDOM;
        if (distribution!=ReplacementDistribution.RANDOM) {
            if (ImGui.checkbox(tr("replaceReverse"),reverse)) reverse=!reverse;
            if (distribution==ReplacementDistribution.NOISE) {
                ImGui.inputInt(tr("replaceScale"),noiseScale);
                noiseScale.set(Math.clamp(noiseScale.get(),1,ReplacementDistribution.MAX_SCALE));
            }
            ImGui.textWrapped(tr("replacePatternHint"));
        }
        ImGui.inputInt(tr("replacePercent"),percent);
        percent.set(Math.clamp(percent.get(),1,100));
        ImGui.inputInt(tr("replaceSeed"),seed);
        String title=tr("previewReplace")+"###replaceWorld";
        ImGui.beginDisabled(selection.isEmpty() || selection.size()>ReplaceSelectionCommand.LIMIT
                || targets.isEmpty() || (!all && sources.isEmpty()) || mismatch
                || com.director.export.video.VideoExportManager.getInstance().isExporting());
        if (ImGui.button(tr("previewReplace"))) {
            error=null;
            accepted=false;
            try {
                plan=new ReplaceSelectionCommand(selection,all ? List.of() : sources,targets,
                        mapping ? null : weights,mapping,exact,percent.get(),seed.get(),distribution,reverse,noiseScale.get());
                counts.clear();
                plan.targets().values().forEach(s->counts.merge(s.toString(),1,Integer::sum));
                ImGui.openPopup(title);
            } catch (RuntimeException failure) {
                plan=null;
                error=DirectorI18n.translate(DeleteWorldBlocksCommand.errorKey(failure));
            }
        }
        ImGui.endDisabled();
        if (error!=null) ImGui.textWrapped(error);
        if (!ImGui.beginPopupModal(title,ImGuiWindowFlags.AlwaysAutoResize)) return;
        try {
            if (plan==null || !plan.current()) {
                error=tr("replaceStale");
                ImGui.closeCurrentPopup();
                return;
            }
            visible=true;
            if (ImGui.checkbox(tr("replaceTextures"),textures)) textures=!textures;
            ImGui.sameLine();
            ImGui.beginDisabled(!textures);
            if (ImGui.checkbox(tr("replaceEdges"),outlines || !textures)) outlines=!outlines;
            ImGui.endDisabled();
            ImGui.textUnformatted(tr("replaceCounts")+"   "+selection.size()+" / "+plan.eligible()
                    +" / "+plan.sampled()+" / "+plan.targets().size());
            ImGui.beginChild("##replaceCounts",420,140,true,ImGuiWindowFlags.HorizontalScrollbar);
            try {
                if (counts.isEmpty()) ImGui.textUnformatted(tr("replaceNone"));
                counts.forEach((state,n)->ImGui.textUnformatted(n+" x "+state));
            } finally { ImGui.endChild(); }
            if (ImGui.checkbox(tr("replaceWarning"),accepted)) accepted=!accepted;
            ImGui.beginDisabled(!accepted || counts.isEmpty());
            boolean confirm=ImGui.button(tr("confirm"));
            ImGui.endDisabled();
            ImGui.sameLine();
            if (ImGui.button(tr("cancel")) || confirm) {
                if (confirm && TimelineCommandBridge.execute(plan)!=TimelineCommand.Result.APPLIED)
                    error=tr("replaceStale");
                visible=false;
                plan=null;
                ImGui.closeCurrentPopup();
            }
        } finally { ImGui.endPopup(); }
    }
}
