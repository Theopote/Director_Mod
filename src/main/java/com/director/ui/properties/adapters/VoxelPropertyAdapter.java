package com.director.ui.properties.adapters;

import com.director.core.DirectorServices;
import com.director.core.voxel.VoxelClip;
import com.director.core.voxel.VoxelGrid;
import com.director.core.voxel.VoxelPaint;
import com.director.core.voxel.VoxelGeometry;
import com.director.core.voxel.VoxelStructure;
import com.director.core.voxel.VoxelPlacement;
import com.director.client.renderer.VoxelRenderStats;
import com.director.core.voxel.Typography;
import com.director.core.voxel.VoxelEffects;
import com.director.core.voxel.VoxelPreset;
import com.director.timeline.model.TimelineModel;
import com.director.ui.timeline.commands.TimelineCommand;
import com.director.core.voxel.VoxelImage;
import com.director.core.voxel.VoxelLayers;
import com.director.core.voxel.VoxelPattern;
import com.director.core.voxel.VoxelFlow;
import com.director.client.gizmo.GizmoMode;
import com.director.client.gizmo.VoxelGizmo;
import com.director.core.voxel.VoxelGraphic;
import com.director.ui.properties.IPropertyAdapter;
import com.director.ui.timeline.commands.StateChangeCommand;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import imgui.ImGui;
import imgui.type.ImInt;
import imgui.type.ImString;

import com.director.ui.properties.Card;
import com.director.ui.theme.UITheme;
import imgui.flag.ImGuiCol;

public final class VoxelPropertyAdapter implements IPropertyAdapter<VoxelClip> {
    static String tr(String key) {
        return com.director.i18n.DirectorI18n.translate("gui.director.voxel." + key);
    }

    private static final GizmoMode[] MODES = {GizmoMode.TRANSLATE, GizmoMode.ROTATE, GizmoMode.SCALE};
    private final ImInt family = new ImInt(), face = new ImInt(), gap = new ImInt(), tracking = new ImInt();
    private final ImInt align = new ImInt(), outline = new ImInt(), back = new ImInt(), side = new ImInt(), edge = new ImInt();
    private boolean hollow, separate;
    private String[] fonts;
    private VoxelGraphic preview;
    private final ImInt imageWidth = new ImInt(), imageHeight = new ImInt(), threshold = new ImInt(), mode = new ImInt();
    private boolean proportional, dither;
    private int[] sourcePixels, usage;
    private int palette;
    private final ImInt anchor = new ImInt();
    private float[] pivotXYZ;
    private VoxelGraphic.Pivot customPivot() {
        return anchor.get()==VoxelGraphic.Anchor.CUSTOM.ordinal()
                ? new VoxelGraphic.Pivot(pivotXYZ[0],pivotXYZ[1],pivotXYZ[2]) : null;
    }
    private final ImInt wall = new ImInt(1);
    private boolean shell, graphicLive;
    private final com.director.ui.blocklibrary.BlockPicker picker = new com.director.ui.blocklibrary.BlockPicker();
    private java.util.List<VoxelStructure.State> blocks = java.util.List.of();

    private java.util.List<VoxelImage.Swatch> imageColors = java.util.List.of();
    private java.util.List<Integer> ratios;
    private final ImInt layerSlot = new ImInt(), gradient = new ImInt();
    private final java.util.EnumMap<VoxelLayers.Slot,VoxelLayers.Mix> mixes =
            new java.util.EnumMap<>(VoxelLayers.Slot.class);

    private final ImInt patternSeed=new ImInt(), patternScale=new ImInt(8);
    private boolean reversePattern;

    private VoxelPattern pattern() {
        return gradient.get()==0 ? null : new VoxelPattern(VoxelLayers.Axis.values()[gradient.get()],
                reversePattern,patternSeed.get(),patternScale.get());
    }

    private boolean patternControls(boolean image) {
        var before=pattern();
        var options=new java.util.ArrayList<>(java.util.Arrays.asList(tr("gradients").split(",")));
        boolean skipZ=image && (mode.get()!=VoxelImage.Mode.RELIEF.ordinal() || depth.get()<2);
        if (skipZ) options.remove(3);
        else if (image) options.set(3,tr("patternRelief"));
        var index=new ImInt(skipZ && gradient.get()>3 ? gradient.get()-1 : gradient.get());
        if (ImGui.combo(tr("gradient"),index,options.toArray(String[]::new)))
            gradient.set(skipZ && index.get()>=3 ? index.get()+1 : index.get());
        if (gradient.get()!=0) {
            if (ImGui.checkbox(tr("patternReverse"),reversePattern)) reversePattern=!reversePattern;
            ImGui.inputInt(tr("patternSeed"),patternSeed);
            if (gradient.get()==VoxelLayers.Axis.NOISE.ordinal()) {
                VoxelNumericFields.integer("patternScale",patternScale,1,128,8);
                patternScale.set(Math.clamp(patternScale.get(),1,128));
            }
            ImGui.textWrapped(tr(image ? "patternImage" : "gradientHint"));
        }
        return !java.util.Objects.equals(before,pattern());
    }

    private boolean blockControls() {
        ImGui.combo(tr("layerSlot"),layerSlot,tr("layerSlots").split(","));
        var slot = layerSlot.get()==0 ? null : VoxelLayers.Slot.values()[layerSlot.get()-1];
        var mix = slot==null ? null : mixes.get(slot);
        var chosen = slot==null ? blocks : mix==null ? java.util.List.<VoxelStructure.State>of() : mix.blocks();
        var weights = slot==null ? ratios : mix==null ? null : mix.weights();
        var selected = gradient.get()==0 ? picker.draw(chosen,true,weights) : picker.drawGradient(chosen,weights);
        if (picker.confirmed()) {
            if (slot==null) {
                blocks = selected;
                ratios = picker.weights();
            } else if (selected.isEmpty()) mixes.remove(slot);
            else mixes.put(slot,new VoxelLayers.Mix(selected,picker.weights()));
            cachedShape = null;
        }
        if (slot!=null && selected.isEmpty()) ImGui.textWrapped(tr("inheritLayer"));
        if (!selected.isEmpty()) ImGui.textWrapped(selected.getFirst().id());
        boolean distributionChanged;
        if (canDistribute()) distributionChanged=patternControls(false);
        else {
            distributionChanged=gradient.get()!=0;
            gradient.set(0);
            ImGui.textWrapped(tr("distributionHint"));
        }
        if (distributionChanged) cachedShape=null;
        if (original.structure()==null && (slot!=null || !mixes.isEmpty())) ImGui.textWrapped(tr("layerHint"));
        if (original.structure()!=null && !mixes.isEmpty()) ImGui.textWrapped(tr("geometryLayerHint"));
        return picker.confirmed() || distributionChanged;
    }

    private boolean canDistribute() {
        return blocks.size()>1 || mixes.values().stream().anyMatch(m -> m.blocks().size()>1);
    }

    private VoxelGraphic applyLayers(VoxelGraphic graphic) {
        if (graphic.image()!=null || graphic.structure()!=null && graphic.structure().geometry()==null) return graphic;
        var axis = canDistribute() ? VoxelLayers.Axis.values()[gradient.get()] : VoxelLayers.Axis.NONE;
        var layers = mixes.isEmpty() && axis==VoxelLayers.Axis.NONE ? null : new VoxelLayers(mixes,axis,axis!=VoxelLayers.Axis.NONE && reversePattern,
                axis==VoxelLayers.Axis.NONE ? 0 : patternSeed.get(),axis==VoxelLayers.Axis.NOISE ? patternScale.get() : 8);
        var chosen = blocks.isEmpty() ? null : blocks;
        if (!java.util.Objects.equals(chosen,graphic.palette()) || !java.util.Objects.equals(ratios,graphic.weights()))
            graphic = graphic.withLayers(null).withPalette(chosen,ratios);
        return graphic.withLayers(layers);
    }
    private VoxelGeometry cachedShape;
    private VoxelGraphic.Material cachedMaterial;
    private VoxelClip cachedDraft;
    private final ImInt shapeWidth=new ImInt(), shapeDepth=new ImInt(), shapeHeight=new ImInt();
    private final ImInt radius=new ImInt(), tube=new ImInt(), turns=new ImInt();
    private final ImString text = new ImString(512);
    private final ImInt height = new ImInt(), depth = new ImInt(), material = new ImInt();
    private final float[][] position = new float[2][3], angleSize = new float[2][4], tilt = new float[2][2];
    private final VoxelPresetPanel presetPanel = new VoxelPresetPanel();
    private final VoxelPlacementDialog placement = new VoxelPlacementDialog();
    private VoxelClip owner;
    private VoxelEffects savedEffects, copiedEffects;
    private boolean animationError;
    private static final VoxelPreset[] PRESETS = VoxelPreset.values();
    private final ImInt paintMode = new ImInt(), paintTarget = new ImInt();
    private final float[] paintDuration = {1};
    private final float[] paintSpeed = {1}, paintDelay = {0}, sweepWidth = {15};
    private final ImInt paintPlays = new ImInt(), paintEasing = new ImInt();
    private double paintOffset;
    private final ImInt paintAxis = new ImInt();
    private final java.util.List<ImInt> sequence = new java.util.ArrayList<>();

    private final ImInt paintLayer = new ImInt();
    private final VoxelPaint[] paintTracks = new VoxelPaint[1+VoxelLayers.Slot.values().length];
    private final com.director.ui.blocklibrary.BlockPicker paintPicker = new com.director.ui.blocklibrary.BlockPicker();
    private java.util.List<VoxelStructure.State> paintBlocks = java.util.List.of();

    private void paintLayerControls() {
        int previous = paintLayer.get();
        var names = tr("paintLayers").split(",");
        for (int i=0;i<names.length;i++)
            if (i==previous ? paintMode.get()!=0 : paintTracks[i]!=null) names[i] += " *";
        if (ImGui.combo(tr("paintLayer"),paintLayer,names)) {
            try {
                paintTracks[previous] = draftPaint();
                loadPaint(paintTracks[paintLayer.get()]);
            } catch (IllegalArgumentException invalid) {
                paintLayer.set(previous);
                animationError = true;
            }
        }
        if (paintLayer.get()!=0) ImGui.textWrapped(tr("paintLayerHint"));
    }

    private void paintTimingControls() {
        var kind = VoxelPaint.Mode.values()[paintMode.get()-1];
        VoxelNumericFields.number("paintDuration",paintDuration,.01f,.01f,600f,1);
        VoxelNumericFields.number("paintSpeed",paintSpeed,.05f,.05f,16f,1);
        if (kind==VoxelPaint.Mode.SWEEP)
            VoxelNumericFields.number("sweepWidth",sweepWidth,1f,1f,100f,15);
        boolean customTiming=paintDelay[0]!=0 || paintEasing.get()!=0
                || paintPlays.get()!=(kind.oneWay()?1:0);
        if (ImGui.treeNode(tr("timingDetails")+(customTiming?" *":"")+"###paintTiming")) {
            try {
                VoxelNumericFields.number("paintDelay",paintDelay,.01f,0f,600f,0);
                if (VoxelNumericFields.integer("paintPlays",paintPlays,0,999,kind.oneWay()?1:0))
                    paintPlays.set(Math.clamp(paintPlays.get(),0,999));
                ImGui.combo(tr("paintEasing"),paintEasing,tr("paintCurves").split(","));
                ImGui.textWrapped(tr(kind.oneWay() ? "paintHold" : "paintRestore"));
            } finally { ImGui.treePop(); }
        }
    }

    private void paintPresets() {
        if (!ImGui.beginCombo(tr("paintPreset"),tr("paintPresetChoose"))) return;
        try {
            String[] names = tr("paintPresetNames").split(",");
            for (var preset : com.director.core.voxel.VoxelPaintPreset.values())
                if (ImGui.selectable(names[preset.ordinal()])) loadPaint(preset.paint());
        } finally { ImGui.endCombo(); }
    }

    private void paintControls() {
        var kind = VoxelPaint.Mode.values()[paintMode.get()-1];
        String[] colors = tr("colors").split(",");
        if (kind==VoxelPaint.Mode.WAVE || kind==VoxelPaint.Mode.RAINBOW || kind==VoxelPaint.Mode.SWEEP)
            ImGui.combo(tr("paintAxis"),paintAxis,tr("paintAxes").split(","));
        if (kind!=VoxelPaint.Mode.RAINBOW) {
            ImGui.pushID("animationBlocks");
            try {
                paintBlocks = paintPicker.drawAnimation(paintBlocks,kind==VoxelPaint.Mode.WAVE || kind==VoxelPaint.Mode.SEQUENCE);
            } finally { ImGui.popID(); }
            if (!paintBlocks.isEmpty()) {
                boolean ordered = kind==VoxelPaint.Mode.WAVE || kind==VoxelPaint.Mode.SEQUENCE;
                ImGui.textWrapped(tr(ordered ? "paintOrdered" : "paintFirst")+" "+paintBlocks.getFirst().id());
                return;
            }
        }
        if (kind==VoxelPaint.Mode.WAVE || kind==VoxelPaint.Mode.SEQUENCE) {
            for (int i=0;i<sequence.size();i++) {
                ImGui.pushID(i);
                ImGui.combo(tr("paintStep")+" "+(i+1),sequence.get(i),colors);
                ImGui.popID();
            }
            ImGui.beginDisabled(sequence.size()>=16);
            if (ImGui.button(tr("paintAdd"))) sequence.add(new ImInt());
            ImGui.endDisabled();
            sameLineIfFits("paintRemove");
            ImGui.beginDisabled(sequence.size()<=2);
            if (ImGui.button(tr("paintRemove"))) sequence.removeLast();
            ImGui.endDisabled();
        } else if (kind!=VoxelPaint.Mode.RAINBOW) {
            ImGui.combo(tr("paintTarget"),paintTarget,colors);
        }
    }

    private VoxelPaint draftPaint() {
        if (paintMode.get()==0) return null;
        var kind = VoxelPaint.Mode.values()[paintMode.get()-1];
        var blocks = VoxelGraphic.Material.values();
        boolean custom = kind==VoxelPaint.Mode.SEQUENCE || kind==VoxelPaint.Mode.WAVE;
        boolean directed = kind==VoxelPaint.Mode.WAVE || kind==VoxelPaint.Mode.RAINBOW || kind==VoxelPaint.Mode.SWEEP;
        return new VoxelPaint(kind,blocks[paintTarget.get()],paintDuration[0],paintOffset,
                custom ? sequence.stream().map(i -> blocks[i.get()]).toList() : null,
                directed ? VoxelPaint.Axis.values()[paintAxis.get()] : null,
                kind==VoxelPaint.Mode.RAINBOW || paintBlocks.isEmpty() ? null : paintBlocks,
                new VoxelPaint.Timing(paintSpeed[0],paintDelay[0],paintPlays.get(),sweepWidth[0],
                        VoxelPaint.Easing.values()[paintEasing.get()]));
    }
    private final ImInt morphMode = new ImInt();
    private final float[] morphDuration = {1};
    private final ImInt seed = new ImInt();
    private final PhaseFields entrance = new PhaseFields(), exit = new PhaseFields();

    private static final class PhaseFields {
        private final ImInt kind = new ImInt();
        private final float[] duration = {1}, distance = {12};
        private boolean reverse;

        void reset(VoxelEffects.Phase phase) {
            kind.set(phase.kind().ordinal());
            duration[0] = phase.seconds();
            distance[0] = phase.distance();
            reverse = phase.reverse();
        }

        void draw(String label, boolean columns) {
            ImGui.pushID(label);
            String[] names = tr("effects").split(",");
            if (columns) names[1] = tr("columns");
            ImGui.combo(tr(label),kind,names);
            if (kind.get()!=0) {
                VoxelNumericFields.number("seconds",duration,.01f,.01f,600f,1);
                if (kind.get()>=VoxelEffects.Kind.FLY.ordinal()) VoxelNumericFields.number("distance",distance,.1f,0f,256f,12);
                if (ImGui.checkbox(tr("reverse"),reverse)) reverse = !reverse;
            }
            ImGui.popID();
        }

        VoxelEffects.Phase value() {
            return kind.get()==0 ? VoxelEffects.OFF :
                    new VoxelEffects.Phase(VoxelEffects.Kind.values()[kind.get()], duration[0], distance[0], reverse);
        }
    }

    private boolean flowEnabled, flowBackwards, flowConfigured;
    private final float[] flowSeconds={4};
    private double flowOffset;

    private float initialRate=1;
    private final java.util.ArrayList<VoxelFlow.Key> flowKeys=new java.util.ArrayList<>();
    private final float[] flowRate={1}, flowRamp={0};
    private final ImInt flowEasing=new ImInt();
    private final com.director.ui.timeline.render.FlowRateChart flowChart=new com.director.ui.timeline.render.FlowRateChart();
    private boolean restartKey;
    private double editingTime=Double.NaN;

    private void flowKeyControls(TimelineModel model,VoxelClip clip) {
        if (!ImGui.treeNode(tr("flowKeys")+" ("+flowKeys.size()+")###flowKeys")) return;
        try {
            float cursor=model.getCurrentTime();
            double local=(double)cursor-clip.getStartTime();
            boolean inside=cursor>=clip.getStartTime() && cursor<clip.getEndTime();
            int at=0;
            while (at<flowKeys.size() && (float)(clip.getStartTime()+flowKeys.get(at).time())<cursor) at++;
            boolean found=at<flowKeys.size() && (float)(clip.getStartTime()+flowKeys.get(at).time())==cursor;
            if (editingTime!=local) {
                editingTime=local;
                flowRate[0]=found ? flowKeys.get(at).rate() : at==0 ? initialRate : flowKeys.get(at-1).rate();
                flowEasing.set(found ? flowKeys.get(at).easing().ordinal() : 0);
                restartKey=found && flowKeys.get(at).restart();
                flowRamp[0]=found ? (float)flowKeys.get(at).ramp() : 0;
            }
            ImGui.textWrapped(tr("flowKeyHint"));
            ImGui.beginDisabled(!inside || model.isPlaying() || model.isScrubbing());
            VoxelNumericFields.number("flowRate",flowRate,.05f,-16,16,1);
            flowRate[0]=Math.clamp(flowRate[0],-16,16);
            if (ImGui.button(tr("flowHold"))) flowRate[0]=0;
            sameLineIfFits("flowResume");
            if (ImGui.button(tr("flowResume"))) flowRate[0]=1;
            sameLineIfFits("flowFlip");
            if (ImGui.button(tr("flowFlip"))) flowRate[0]=flowRate[0]==0 ? -1 : -flowRate[0];
            VoxelNumericFields.number("flowRamp",flowRamp,.05f,0,600,0);
            flowRamp[0]=Math.clamp(flowRamp[0],0,600);
            if (flowRamp[0]>0) ImGui.combo(tr("flowEasing"),flowEasing,tr("paintCurves").split(","));
            if (ImGui.checkbox(tr("flowKeyReset"),restartKey)) restartKey=!restartKey;
            ImGui.beginDisabled(!Float.isFinite(flowRate[0]) || !Float.isFinite(flowRamp[0]) || !found && flowKeys.size()>=VoxelFlow.LIMIT);
            if (ImGui.button(tr(found ? "flowUpdate" : "flowInsert"))) {
                var curve=VoxelPaint.Easing.values()[flowEasing.get()];
                if (found) {
                    var old=flowKeys.get(at);
                    flowKeys.set(at,old.edited(old.time(),flowRate[0],restartKey,
                            (float)old.ramp()==flowRamp[0] ? old.ramp() : flowRamp[0],curve));
                } else flowKeys.add(at,new VoxelFlow.Key(local,flowRate[0],restartKey,flowRamp[0],curve,0));
            }
            ImGui.endDisabled();
            if (found && ImGui.button(tr("flowRemove"))) {
                flowKeys.remove(at);
                editingTime=Double.NaN;
            }
            ImGui.endDisabled();
            if (!flowKeys.isEmpty() && clip.getStartTime()+flowKeys.getLast().time()>=clip.getEndTime()
                    && ImGui.button(tr("flowTrim"))) {
                flowKeys.removeIf(k -> clip.getStartTime()+k.time()>=clip.getEndTime());
                editingTime=Double.NaN;
            }
            if (!flowKeys.isEmpty()) {
                ImGui.textWrapped(tr("flowMoveHint"));
                ImGui.beginChild("##flowKeyList",0,Math.min(6,flowKeys.size())*ImGui.getFrameHeightWithSpacing()+12,true);
                try {
                    for (int i=0;i<flowKeys.size();i++) {
                        var key=flowKeys.get(i);
                        float time=(float)(clip.getStartTime()+key.time());
                        String label=String.format(java.util.Locale.ROOT,"%.3f s  %+.2fx  %s##flow%d",
                                time,key.rate(),key.restart() ? tr("flowKeyReset") : "",i);
                        ImGui.pushID(i);
                        ImGui.beginDisabled(found || !inside || model.isPlaying());
                        boolean move=ImGui.smallButton(tr("flowMove"));
                        ImGui.sameLine();
                        ImGui.beginDisabled(flowKeys.size()>=VoxelFlow.LIMIT);
                        boolean copy=ImGui.smallButton(tr("flowCopy"));
                        ImGui.endDisabled();
                        ImGui.endDisabled();
                        ImGui.popID();
                        if (move || copy) {
                            var updated=VoxelFlow.relocate(flowKeys,i,local,copy);
                            flowKeys.clear();
                            flowKeys.addAll(updated);
                            editingTime=Double.NaN;
                            break;
                        }
                        ImGui.sameLine();
                        if (ImGui.selectable(label,time==cursor)) {
                            model.setPlaying(false);
                            model.setCurrentTime(time);
                        }
                    }
                } finally { ImGui.endChild(); }
            }
        } finally { ImGui.treePop(); }
    }

    private void flowControls(TimelineModel model,VoxelClip clip,VoxelGraphic graphic) {
        boolean available=VoxelFlow.available(graphic);
        ImGui.beginDisabled(!available && !flowEnabled);
        if (ImGui.checkbox(tr("flow"),flowEnabled)) {
            flowEnabled=!flowEnabled;
            flowConfigured=true;
        }
        ImGui.endDisabled();
        if (!flowEnabled && flowConfigured) ImGui.textWrapped(tr("flowMuted"));
        if (!available) ImGui.textWrapped(tr("flowNeedsPattern"));
        else if (flowEnabled) {
            VoxelNumericFields.number("flowSeconds",flowSeconds,.05f,.05f,600f,4);
            if (ImGui.checkbox(tr("flowBackwards"),flowBackwards)) flowBackwards=!flowBackwards;
            if ((flowOffset>0 || initialRate!=1) && ImGui.button(tr("flowRestart"))) {
                flowOffset=0;
                initialRate=1;
                editingTime=Double.NaN;
            }
            if (flowSeconds[0]>=.05f && flowSeconds[0]<=600) {
                var changed=flowChart.inspector(model,clip,
                        new VoxelFlow(flowSeconds[0],flowBackwards,flowOffset,initialRate,flowKeys));
                if (changed!=null) {
                    flowKeys.clear();
                    flowKeys.addAll(changed);
                    editingTime=Double.NaN;
                }
            }
            flowKeyControls(model,clip);
            ImGui.textWrapped(tr("flowHint"));
        }
    }

    private void resetEffects(VoxelEffects effects) {
        animationDraft(effects);
        VoxelAnimationPreview.clear();
        savedEffects = effects;
    }

    private void animationDraft(VoxelEffects effects) {
        animationError = false;
        var flow=effects.flow();
        flowChart.cancel();
        flowConfigured=flow!=null;
        flowEnabled=flow!=null && !flow.muted();
        flowSeconds[0]=flow==null ? 4 : flow.seconds();
        flowBackwards=flow!=null && flow.backwards();
        flowOffset=flow==null ? 0 : flow.offset();
        initialRate=flow==null ? 1 : flow.initialRate();
        flowKeys.clear();
        if (flow!=null) flowKeys.addAll(flow.keys());
        editingTime=Double.NaN;
        paintTracks[0] = effects.paint();
        for (var slot : VoxelLayers.Slot.values()) paintTracks[slot.ordinal()+1] = effects.layerPaints().get(slot);
        loadPaint(paintTracks[paintLayer.get()]);
        seed.set(effects.seed());
        morphMode.set(effects.morph().ordinal());
        morphDuration[0] = effects.seconds();
        entrance.reset(effects.entrance());
        exit.reset(effects.exit());
    }
    private void loadPaint(VoxelPaint paint) {
        paintBlocks = paint==null || paint.blocks()==null ? java.util.List.of() : paint.blocks();
        paintMode.set(paint==null ? 0 : paint.mode().ordinal()+1);
        paintTarget.set(paint==null ? VoxelGraphic.Material.GOLD_BLOCK.ordinal() : paint.target().ordinal());
        paintDuration[0] = paint==null ? 1 : paint.seconds();
        paintOffset = paint==null ? 0 : paint.offset();
        var timing = paint==null ? VoxelPaint.Timing.defaults(VoxelPaint.Mode.RISE) : paint.timing();
        paintSpeed[0] = timing.speed();
        paintDelay[0] = timing.delay();
        paintPlays.set(timing.plays());
        paintEasing.set(timing.easing().ordinal());
        sweepWidth[0] = timing.widthPercent();
        paintAxis.set(paint==null || paint.axis()==null ? 0 : paint.axis().ordinal());
        sequence.clear();
        for (var block : paint==null || paint.sequence()==null ? VoxelPaint.SPECTRUM : paint.sequence())
            sequence.add(new ImInt(block.ordinal()));
    }
    private VoxelGraphic original;
    private boolean error;
    private static final Typography DEFAULT_LAYOUT=Typography.defaults(12);
    private final TextRefresh textRefresh=new TextRefresh();

    static final class TextRefresh {
        private boolean pending;
        private long lastEdit;

        boolean due(long now,boolean changed,boolean manual) {
            if (changed) {
                lastEdit=now;
                pending=true;
            }
            if (!manual && (!pending || now-lastEdit<180_000_000L)) return false;
            pending=false;
            return true;
        }
        void reset() { pending=false; }
    }
    private String glyphError;
    private void invalid(IllegalArgumentException ex) {
        error = true;
        glyphError = ex instanceof Typography.MissingGlyph glyph
                ? tr("missingGlyph")+" "+Character.toString(glyph.codePoint)+String.format(" (U+%04X)",glyph.codePoint)
                : null;
    }
    private boolean animate, endPoseInitialized, transformError;

    @Override public String getAdapterName() { return tr("title"); }
    @Override public Class<VoxelClip> getTargetType() { return VoxelClip.class; }
    @Override public int getPriority() { return 150; }

    public boolean hasPendingAnimation(VoxelClip clip) {
        if (owner!=clip || savedEffects!=clip.effects()) return false;
        try { return !savedEffects.equals(draftEffects()); }
        catch (IllegalArgumentException invalid) { return true; }
    }

    private VoxelEffects draftEffects() {
        paintTracks[paintLayer.get()] = draftPaint();
        var layers = new java.util.EnumMap<VoxelLayers.Slot,VoxelPaint>(VoxelLayers.Slot.class);
        for (var slot : VoxelLayers.Slot.values()) {
            var track = paintTracks[slot.ordinal()+1];
            if (track!=null) layers.put(slot,track);
        }
        return new VoxelEffects(entrance.value(),exit.value(),seed.get(),
                VoxelEffects.Morph.values()[morphMode.get()],morphDuration[0],
                paintTracks[0],layers,flowConfigured ? new VoxelFlow(flowSeconds[0],flowBackwards,flowOffset,initialRate,flowKeys,!flowEnabled) : null);
    }

    static StateChangeCommand animationChange(TimelineModel model, VoxelClip clip, VoxelEffects next, String label) {
        var previous = clip.effects();
        if (previous.equals(next)) return null;
        return new StateChangeCommand(model,label,() -> clip.setEffects(previous),() -> clip.setEffects(next));
    }

    private void chooseAnimation(TimelineModel model, VoxelClip clip, VoxelEffects next, String action) {
        if (VoxelAnimationPreview.forClip(clip)!=null) animationDraft(next);
        else commitAnimation(model,clip,next,action);
    }

    private void commitAnimation(TimelineModel model, VoxelClip clip, VoxelEffects next, String action) {
        var command = animationChange(model,clip,next,tr(action));
        if (command==null || TimelineCommandBridge.execute(command)==TimelineCommand.Result.APPLIED)
            resetEffects(clip.effects());
    }

    private void animationTools(TimelineModel model, VoxelClip clip) {
        VoxelEffects draft = null;
        try { draft = draftEffects(); animationError = false; }
        catch (IllegalArgumentException invalid) { animationError = true; }
        String preview = tr("presetCustom");
        for (var preset : PRESETS)
            if (draft!=null && preset.matches(draft)) preview = tr(preset.key);
        ImGui.beginDisabled(draft==null);
        if (ImGui.beginCombo(tr("presets"),preview)) {
            for (var preset : PRESETS) {
                if (ImGui.selectable(tr(preset.key))) {
                    chooseAnimation(model,clip,preset.apply(draft),preset.key);
                }
            }
            ImGui.endCombo();
        }
        if (ImGui.button(tr("copyAnimation"))) copiedEffects = draft;
        ImGui.endDisabled();
        sameLineIfFits("pasteAnimation");
        ImGui.beginDisabled(copiedEffects==null);
        if (ImGui.button(tr("pasteAnimation"))) chooseAnimation(model,clip,copiedEffects,"pasteAnimation");
        ImGui.endDisabled();
        if (copiedEffects!=null) {
            String[] names = tr("effects").split(",");
            ImGui.textWrapped(tr("animationClipboard")+" "+names[copiedEffects.entrance().kind().ordinal()]
                    +" / "+names[copiedEffects.exit().kind().ordinal()]);
        }
        ImGui.textWrapped(tr(VoxelAnimationPreview.forClip(clip)==null ? "presetHint" : "draftHint"));
        var saved = presetPanel.draw(draft);
        if (saved!=null) chooseAnimation(model,clip,saved,"applySavedPreset");
    }

    private void previewControls(TimelineModel model,VoxelClip clip,boolean showModes) {
        var active = VoxelAnimationPreview.forClip(clip);
        boolean available = VoxelAnimationPreview.available(model,clip)
                && !com.director.export.video.VideoExportManager.getInstance().isExporting()
                && com.director.core.DirectorServices.get().uiSelection().getSelectionPayload()==clip;
        VoxelEffects draft = null;
        try { draft = draftEffects(); animationError = false; }
        catch (IllegalArgumentException invalid) { animationError = true; }
        var mode = active==null ? null : active.mode();
        if (showModes) {
            ImGui.beginDisabled(!available || draft==null);
            if (ImGui.button(tr("liveAnimation"))) mode = VoxelAnimationPreview.Mode.LIVE;
            sameLineIfFits("loopPaint");
            ImGui.beginDisabled(draft==null || !draft.hasPaint(clip.graphic()));
            if (ImGui.button(tr("loopPaint"))) mode = VoxelAnimationPreview.Mode.PAINT;
            ImGui.endDisabled();
            ImGui.beginDisabled(draft==null || draft.entrance().duration()==0);
            if (ImGui.button(tr("loopEntrance"))) mode = VoxelAnimationPreview.Mode.ENTRANCE;
            ImGui.endDisabled();
            sameLineIfFits("loopExit");
            ImGui.beginDisabled(draft==null || draft.exit().duration()==0);
            if (ImGui.button(tr("loopExit"))) mode = VoxelAnimationPreview.Mode.EXIT;
            ImGui.endDisabled();
            ImGui.endDisabled();
            if (!available) ImGui.textWrapped(tr("previewUnavailable"));
        }
        if (mode==null) return;
        if (!available) {
            VoxelAnimationPreview.clear();
            return;
        }
        graphicLive = false;
        if (draft!=null) {
            if (mode==VoxelAnimationPreview.Mode.PAINT && !draft.hasPaint(clip.graphic())
                    || mode==VoxelAnimationPreview.Mode.ENTRANCE && draft.entrance().duration()==0
                    || mode==VoxelAnimationPreview.Mode.EXIT && draft.exit().duration()==0)
                mode = VoxelAnimationPreview.Mode.LIVE;
            VoxelAnimationPreview.update(clip,draft,mode,System.nanoTime());
        } else if (active!=null) {
            // Keep the last valid sample during incomplete numeric edits.
            VoxelAnimationPreview.update(clip,active.draft(),active.mode(),System.nanoTime());
        }
        ImGui.textWrapped(tr(switch (mode) {
            case LIVE -> "liveHint";
            case PAINT -> "loopPaintHint";
            case ENTRANCE -> "loopInHint";
            case EXIT -> "loopOutHint";
        }));
        if (ImGui.button(tr("stopAnimation"))) VoxelAnimationPreview.clear();
        if (!showModes) {
            sameLineIfFits("resetAnimation");
            if (ImGui.button(tr("resetAnimation"))) resetEffects(clip.effects());
        }
    }

    private void reset(VoxelClip clip) {
        owner = clip;
        textRefresh.reset();
        transformError=false;
        graphicLive = false;
        cachedShape = null;
        cachedDraft = null;
        VoxelAnimationPreview.clearGeometry();
        paintLayer.set(0);
        resetEffects(clip.effects());
        keyDraft = null;
        snapSource=snappedKeys=null;
        snapShape=null;
        original = clip.graphic();
        grid=savedGrid=clip.grid();
        layerSlot.set(0);
        var pattern=original.image()!=null ? original.image().pattern()
                : original.layers()==null ? null : original.layers().pattern();
        gradient.set(pattern==null ? 0 : pattern.axis().ordinal());
        reversePattern=pattern!=null && pattern.reverse();
        patternSeed.set(pattern==null ? 0 : pattern.seed());
        patternScale.set(pattern==null ? 8 : pattern.scale());
        mixes.clear();
        if (original.layers()!=null) mixes.putAll(original.layers().overrides());
        ratios = original.weights();
        blocks = original.palette()==null ? java.util.List.of() : original.palette();
        error = false;
        text.set(original.text());
        preview = original;
        if (original.image() != null) {
            var image = original.image();
            imageWidth.set(original.width());
            imageHeight.set(original.height());
            threshold.set(image.threshold());
            palette = image.palette();
            imageColors = image.swatches();
            blocks = imageColors.stream().map(VoxelImage.Swatch::block).toList();
            mode.set(image.mode().ordinal());
            proportional = image.proportional();
            dither = image.dither();
        }
        if (original.structure()==null && original.image()==null) {
            var style = original.style();
            if (fonts == null || !fonts[0].equals(style.family())) {
                var names = new java.util.LinkedHashSet<String>();
                names.add(style.family());
                names.add(java.awt.Font.SANS_SERIF);
                java.util.Collections.addAll(names, java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().getAvailableFontFamilyNames());
                fonts = names.toArray(String[]::new);
            }
            family.set(0);
            face.set(style.face());
            height.set(style.size());
            gap.set(style.gap());
            tracking.set(style.tracking());
            align.set(style.alignment());
            outline.set(style.outline());
            hollow = style.hollow();
            back.set(original.finish().back().ordinal());
            side.set(original.finish().side().ordinal());
            edge.set(original.finish().edge().ordinal());
            separate = !original.finish().equals(VoxelGraphic.Finish.solid(original.material()));
        }
        if (original.structure()!=null && original.structure().geometry()!=null) {
            var shape = original.structure().geometry();
            shell = shape.wall()>0;
            wall.set(Math.max(1,shape.wall()));
            shapeWidth.set(shape.width());
            shapeHeight.set(shape.height());
            shapeDepth.set(shape.depth());
            radius.set(shape.radius());
            tube.set(shape.tube());
            turns.set(shape.turns());
        }
        depth.set(original.depth());
        anchor.set(original.anchor().ordinal());
        pivotXYZ=new float[]{(float)-original.offsetX(),(float)-original.offsetY(),(float)-original.offsetZ()};
        material.set(original.material().ordinal());
        animate = !original.from().equals(original.to());
        endPoseInitialized = animate;
        for (int i = 0; i < 2; i++) {
            var p = i == 0 ? original.from() : original.to();
            precise[i] = p;
            position[i] = new float[]{(float)p.x(), (float)p.y(), (float)p.z()};
            tilt[i] = new float[]{p.pitch(), p.roll()};
            angleSize[i] = new float[]{p.yaw(), p.scale(),p.scaleY(),p.scaleZ()};
        }
    }

    private final VoxelGraphic.Pose[] precise = new VoxelGraphic.Pose[2];
    private VoxelKeyDraft keyDraft, snapSource, snappedKeys;
    private VoxelGrid snapSettings;
    private VoxelGraphic snapShape;
    private final VoxelAnimationPreview.PoseSink draftSink = (from, to, keys) -> {
        keyDraft = keys;
        for (int i = 0; i < (animate ? 2 : 1); i++) {
            var p = i == 0 ? from : to;
            precise[i] = p;
            position[i][0] = (float)p.x();
            position[i][1] = (float)p.y();
            position[i][2] = (float)p.z();
            angleSize[i][0] = p.yaw();
            angleSize[i][1] = p.scale();
            angleSize[i][2] = p.scaleY();
            angleSize[i][3] = p.scaleZ();
            tilt[i][0] = p.pitch();
            tilt[i][1] = p.roll();
        }
    };

    private VoxelGraphic.Pose pose(int i) {
        var xyz = position[i];
        var old = precise[i];
        return new VoxelGraphic.Pose(xyz[0] == (float)old.x() ? old.x() : xyz[0],
                xyz[1] == (float)old.y() ? old.y() : xyz[1], xyz[2] == (float)old.z() ? old.z() : xyz[2],
                angleSize[i][0], angleSize[i][1], tilt[i][0], tilt[i][1],angleSize[i][2],angleSize[i][3]);
    }

    private static void select(com.director.timeline.model.TimelineModel model,
                               com.director.timeline.model.clip.ClipKeyframe key) {
        model.setPlaying(false);
        model.setCurrentTime(key.getTime());
        model.selectItem(key, false);
        DirectorServices.get().uiSelection().setSelection(com.director.ui.selection.SelectionType.KEYFRAME, key);
    }

    static void gizmoMode() {
        var mode = new ImInt(java.util.Arrays.asList(MODES).indexOf(VoxelGizmo.mode()));
        if (ImGui.combo("Gizmo", mode, tr("modes").split(","))) VoxelGizmo.mode(MODES[mode.get()]);
    }

    private VoxelGeometry geometryParameters(VoxelGeometry.Kind kind) {
        if (shell && wall.get()<1) throw new IllegalArgumentException();
        return new VoxelGeometry(kind,shapeWidth.get(),shapeHeight.get(),shapeDepth.get(),
                radius.get(),tube.get(),turns.get(),shell ? wall.get() : 0);
    }

    private void geometryPreview(TimelineModel model,VoxelClip clip,VoxelGeometry.Kind kind) {

        if (!graphicLive) { VoxelAnimationPreview.clearGeometry(); return; }
        if (!VoxelAnimationPreview.available(model,clip) || VoxelAnimationPreview.forClip(clip)!=null) {
            ImGui.textWrapped(tr("geoPause"));
            return;
        }
        try {
            var shape = geometryParameters(kind);
            var block = VoxelGraphic.Material.values()[material.get()];
            if (!shape.equals(cachedShape) || block!=cachedMaterial) {
                cachedShape = shape;
                cachedMaterial = block;
                cachedDraft = null;
                var graphic = shape.generate(original.text(),block,original.from(),original.to(),
                        VoxelGraphic.Anchor.values()[anchor.get()]);
                graphic = applyLayers(graphic).withPivot(customPivot());
                cachedDraft = new VoxelClip(original.text(),0,1,graphic);
            }
            if (cachedDraft==null) {
                VoxelAnimationPreview.clearGeometry();
                ImGui.textWrapped(tr("geoError"));
                return;
            }
            publishDraft(clip);
        } catch (IllegalArgumentException invalid) {
            VoxelAnimationPreview.clearGeometry();
            ImGui.textWrapped(tr("geoError"));
        }
    }

    private VoxelGraphic build() {
        return applyLayers(buildBase()).withPivot(customPivot());
    }

    private VoxelGraphic buildBase() {
        var a = pose(0);
        if (original.structure()!=null && original.structure().geometry()!=null) {
            var source = original.structure().geometry();
            var shape = geometryParameters(source.kind());
            var block = VoxelGraphic.Material.values()[material.get()];
            if (!shape.equals(source) || block!=original.material())
                return shape.generate(original.text(),block,a,animate ? pose(1) : a,VoxelGraphic.Anchor.values()[anchor.get()]);
        }
        if (original.structure()!=null)
            return original.withPoses(a,animate ? pose(1) : a).withAnchor(VoxelGraphic.Anchor.values()[anchor.get()]);
        if (original.image()!=null) return buildImage(a,animate ? pose(1) : a);
        return buildText(a,animate ? pose(1) : a,VoxelGraphic.Anchor.values()[anchor.get()]);
    }

    private VoxelGraphic buildText(VoxelGraphic.Pose a,VoxelGraphic.Pose b,VoxelGraphic.Anchor pivot) {
        var materials = VoxelGraphic.Material.values();
        var front = materials[material.get()];
        var surface = separate ? new VoxelGraphic.Finish(materials[side.get()], materials[back.get()], materials[edge.get()])
                : VoxelGraphic.Finish.solid(front);
        var style = new Typography(fonts[family.get()], face.get(), height.get(), tracking.get(), gap.get(),
                align.get(), outline.get(), hollow);
        String content=text.get();
        // Palette changes reuse the rasterized mask. Reverting to the saved text restores its exact glyphs.
        var source=content.equals(original.text()) && style.equals(original.style()) ? original : preview;
        return source.edit(content,style,depth.get(),front,surface,a,b,pivot);
    }

    private VoxelGraphic buildImage(VoxelGraphic.Pose from,VoxelGraphic.Pose to) {
        return original.image().source().generate(original.text(),imageWidth.get(),imageHeight.get(),proportional,
                VoxelImage.Mode.values()[mode.get()],depth.get(),threshold.get(),palette,from,to,
                VoxelGraphic.Anchor.values()[anchor.get()],imageColors,dither,imageColors.size()<2 ? null : pattern());
    }

    private void imageControls(boolean materials) {
        var source = original.image().source();
        ImGui.textUnformatted(original.text());
        int oldW = imageWidth.get(), oldH = imageHeight.get(), oldDepth = depth.get();
        int oldThreshold = threshold.get(), oldMode = mode.get(), oldPalette = palette;
        boolean link = false, toggle = false;
        if (!materials) {
            link = ImGui.checkbox(tr("ratio"), proportional);
            if (link) proportional = !proportional;
            int w=VoxelNumericFields.imageSize(source.width(),source.height());
            int h=VoxelNumericFields.imageSize(source.height(),source.width());
            var widthEdit=VoxelNumericFields.integerEdit("width",imageWidth,1,64,w);
            if (proportional && widthEdit==VoxelNumericFields.Edit.RESET) imageHeight.set(h);
            else if (proportional && (widthEdit==VoxelNumericFields.Edit.CHANGE || link)) {
                imageWidth.set(Math.clamp(imageWidth.get(),1,Math.min(64,Math.max(1,64*source.width()/source.height()))));
                imageHeight.set(Math.max(1,Math.round((float)imageWidth.get()*source.height()/source.width())));
                imageHeight.set(Math.min(64,imageHeight.get()));
            }
            var heightEdit=VoxelNumericFields.integerEdit("imageHeight",imageHeight,1,64,h);
            if (proportional && heightEdit==VoxelNumericFields.Edit.RESET) imageWidth.set(w);
            else if (proportional && heightEdit==VoxelNumericFields.Edit.CHANGE) {
                imageHeight.set(Math.clamp(imageHeight.get(),1,Math.min(64,Math.max(1,64*source.height()/source.width()))));
                imageWidth.set(Math.clamp(Math.round((float)imageHeight.get()*source.width()/source.height()),1,64));
            }
            ImGui.combo(tr("imageMode"),mode,tr("imageModes").split(","));
            if (mode.get() != 0) VoxelNumericFields.integer("depth",depth,1,16,1);
            VoxelNumericFields.integer("threshold",threshold,0,255,1);
            if (gradient.get()==VoxelLayers.Axis.Z.ordinal() &&
                    (mode.get()!=VoxelImage.Mode.RELIEF.ordinal() || depth.get()<2)) gradient.set(0);
        } else {

            var selected = picker.drawImagePalette(blocks);
            if (picker.confirmed()) {
                imageColors = picker.imageColors();
                blocks = selected;
                if (palette == 0) palette = 65535;
            }
            if (imageColors.size()<2) gradient.set(0);
            else toggle=patternControls(true);
            if (gradient.get()==0 && ImGui.checkbox(tr("dither"),dither)) {
                dither=!dither;
                toggle=true;
            }
            if (!imageColors.isEmpty()) ImGui.textWrapped(tr("imageBlocks")+" "+imageColors.size());
            if (imageColors.isEmpty() && ImGui.treeNode(tr("palette"))) {
                if (ImGui.button(tr("all"))) palette = 65535;
                sameLineIfFits("concrete");
                if (ImGui.button(tr("concrete"))) palette = 255;
                String[] colors = tr("colors").split(",");
                for (int i=0; i<colors.length; i++) {
                    int bit = 1<<i;
                    if (ImGui.checkbox(colors[i],(palette & bit)!=0)) palette ^= bit;
                }
                ImGui.treePop();
            }
        }
        if (ImGui.button(tr("imagePreview")) || (materials && picker.confirmed()) || toggle || link
                || oldW != imageWidth.get() || oldH != imageHeight.get() || oldDepth != depth.get()
                || oldThreshold != threshold.get() || oldMode != mode.get() || oldPalette != palette) {
            refreshColumns();
        }
        if (!error) drawPreview();
    }

    private VoxelGraphic decoded;
    private byte[] pixels;
    private java.util.BitSet bits, border;
    private int count;

    static boolean stackComparison(float available,float labelWidth,float gap,int columns) {
        return available < 2*Math.max(labelWidth,columns*2f)+gap;
    }

    private static void sameLineIfFits(String next) {
        var style = ImGui.getStyle();
        float end = ImGui.getCursorScreenPosX()+ImGui.getContentRegionAvailX();
        float width = ImGui.calcTextSize(tr(next)).x + style.getFramePaddingX()*2;
        if (ImGui.getItemRectMaxX()+style.getItemSpacingX()+width <= end) ImGui.sameLine();
    }

    private long textureRevision;
    private int[] textColors;

    private void drawPreview() {
        long revision=com.director.client.renderer.VoxelRenderer.resourceRevision();
        if (decoded != preview || textureRevision!=revision) {
            textureRevision=revision;
            decoded = preview;
            pixels = preview.image() == null ? null : preview.image().data();
            if (pixels != null) {
                sourcePixels = preview.image().source().samples(preview.width(),preview.height());
                usage = preview.image().usage();
            }
            bits = preview.cells();
            border = java.util.BitSet.valueOf(java.util.Base64.getDecoder().decode(preview.border()));
            if (pixels==null) {
                textColors=new int[bits.length()];
                var colors=new java.util.HashMap<VoxelStructure.State,Integer>();
                for (int i=bits.nextSetBit(0);i>=0;i=bits.nextSetBit(i+1)) {
                    var surface=preview.textFront(i,border.get(i));
                    int rgb=surface instanceof VoxelGraphic.Material m ? VoxelImage.rgb(m.ordinal())
                            : colors.computeIfAbsent((VoxelStructure.State)surface,
                                    com.director.ui.blocklibrary.BlockTextureColor::preview);
                    textColors[i]=rgb<0 ? 0xff00ff : rgb;
                }
            }
            count = 0;
            for (int i=bits.nextSetBit(0);i>=0;i=bits.nextSetBit(i+1))
                count += pixels == null ? preview.depth() : pixels[2*i+1];
        }
        float available = Math.max(1f, ImGui.getContentRegionAvailX());
        float gap = ImGui.getStyle().getItemSpacingX();
        float offset = 0;
        boolean stacked = false;
        if (pixels != null) {
            String source = tr("sampled"), mapped = tr("mapped");
            float labelWidth = Math.max(ImGui.calcTextSize(source).x,ImGui.calcTextSize(mapped).x);
            stacked = stackComparison(available,labelWidth,gap,preview.width());
            ImGui.textUnformatted(source);
            if (!stacked) {
                offset = (available+gap)/2;
                ImGui.sameLine(ImGui.getCursorPosX()+offset);
                ImGui.textUnformatted(mapped);
            }
        }
        float unit = Math.min(6f, Math.min(Math.max(1f, available-offset) / preview.width(), 100f / preview.height()));
        float left = ImGui.getCursorScreenPosX(), top = ImGui.getCursorScreenPosY();
        var draw = ImGui.getWindowDrawList();
        if (pixels != null) {
            for (int i=0; i<sourcePixels.length; i++) {
                int argb = sourcePixels[i];
                if ((argb>>>24)==0) continue;
                float x = left + i%preview.width()*unit, y = top + i/preview.width()*unit;
                int tint = ImGui.getColorU32((argb>>16&255)/255f,(argb>>8&255)/255f,
                        (argb&255)/255f,(argb>>>24)/255f);
                draw.addRectFilled(x,y,x+unit,y+unit,tint);
            }
        }
        if (stacked) {
            ImGui.dummy(unit*preview.width(),unit*preview.height());
            ImGui.textUnformatted(tr("mapped"));
            top = ImGui.getCursorScreenPosY();
        }
        for (int i = bits.nextSetBit(0); i >= 0; i = bits.nextSetBit(i+1)) {
            float x = left + offset + i%preview.width()*unit, y = top + i/preview.width()*unit;
            int rgb=pixels==null ? textColors[i] : preview.image().previewColor(pixels[2*i]);
            int color=ImGui.getColorU32((rgb>>16&255)/255f,(rgb>>8&255)/255f,(rgb&255)/255f,1f);
            draw.addRectFilled(x,y,x+unit,y+unit,color);
        }
        ImGui.dummy(offset+unit*preview.width(),unit*preview.height());
        ImGui.textUnformatted(preview.width()+" × "+preview.height()+" × "+preview.depth()+"   "+count+" / "+VoxelGraphic.LIMIT);
        if (pixels != null && ImGui.treeNode(tr("usage"))) {
            ImGui.textWrapped(tr("usageHint"));
            String[] labels = tr("colors").split(",");
            var swatches = preview.image().swatches();
            for (int i=0; i<usage.length; i++) {
                if (usage[i]==0) continue;
                String label = swatches.isEmpty() ? labels[i] : swatches.get(i).block().id();
                ImGui.textWrapped(usage[i]+" × "+label);
            }
            ImGui.treePop();
        }
    }

    private static void apply(VoxelClip clip, VoxelGraphic g, String label) {
        clip.setGraphic(g);
        clip.setLabel(label);
    }

    private void graphicPage(VoxelGraphic before,VoxelClip clip) {
        if (before.structure()!=null) {
            ImGui.textUnformatted(before.text());
            ImGui.textUnformatted(before.width()+" × "+before.height()+" × "+before.depth());
            ImGui.textUnformatted(tr("shapeCount")+" "+clip.count()+" / "+VoxelStructure.LIMIT);
            if (clip.count()>VoxelPlacement.LIMIT) ImGui.textWrapped(tr("shapeBudget"));
            var geometry = before.structure().geometry();
            if (geometry==null) {
                ImGui.textUnformatted(tr("shapePalette")+" "+before.structure().palette().size());
                ImGui.textWrapped(tr("shapeHint"));
            } else {
                var kind = geometry.kind();
                var defaults=VoxelGeometry.defaults(kind);
                if (kind==VoxelGeometry.Kind.BOX) {
                    VoxelNumericFields.integer("geoWidth",shapeWidth,1,64,defaults.width());
                    VoxelNumericFields.integer("geoDepth",shapeDepth,1,64,defaults.depth());
                } else VoxelNumericFields.integer("geoRadius",radius,1,32,defaults.radius());
                if (kind!=VoxelGeometry.Kind.SPHERE && kind!=VoxelGeometry.Kind.RING && kind!=VoxelGeometry.Kind.DISC)
                    VoxelNumericFields.integer("geoHeight",shapeHeight,1,64,defaults.height());
                if (kind==VoxelGeometry.Kind.RING || kind==VoxelGeometry.Kind.HELIX)
                    VoxelNumericFields.integer("geoTube",tube,1,8,defaults.tube());
                if (kind==VoxelGeometry.Kind.HELIX) VoxelNumericFields.integer("geoTurns",turns,1,16,defaults.turns());
                if (kind!=VoxelGeometry.Kind.RING && kind!=VoxelGeometry.Kind.HELIX) {
                    if (ImGui.checkbox(tr("geoShell"),shell)) shell = !shell;
                    if (shell) VoxelNumericFields.integer("geoWall",wall,1,16,1);
                }
            }
        } else if (before.image()!=null) imageControls(false);
        else {
            ImGui.textUnformatted(tr("text"));
            boolean typing=ImGui.inputTextMultiline("##voxel_text",text,-1f,62f);
            boolean changed=ImGui.combo(tr("font"),family,fonts);
            changed |= ImGui.combo(tr("face"),face,tr("faces").split(","));
            changed |= VoxelNumericFields.integer("height",height,4,64,DEFAULT_LAYOUT.size());
            changed |= VoxelNumericFields.integer("depth",depth,1,16,1);
            boolean customLayout=tracking.get()!=0 || outline.get()!=0 || hollow
                    || align.get()!=DEFAULT_LAYOUT.alignment() || gap.get()!=DEFAULT_LAYOUT.gap();
            if (ImGui.treeNode(tr("typeDetails")+(customLayout?" *":"")+"###textLayout")) {
                try {
                    changed |= VoxelNumericFields.integer("tracking",tracking,-2,16,DEFAULT_LAYOUT.tracking());
                    changed |= VoxelNumericFields.integer("gap",gap,0,16,DEFAULT_LAYOUT.gap());
                    changed |= ImGui.combo(tr("align"),align,tr("alignments").split(","));
                    changed |= VoxelNumericFields.integer("outline",outline,0,6,DEFAULT_LAYOUT.outline());
                    if (ImGui.checkbox(tr("hollow"),hollow)) { hollow=!hollow; changed=true; }
                } finally { ImGui.treePop(); }
            }
            refreshText(typing,ImGui.button(tr("preview")) || changed);
            if (!error) drawPreview();
        }
    }

    private void refreshText(boolean typing,boolean force) {
        if (textRefresh.due(System.nanoTime(),typing,force)) refreshColumns();
    }

    // The panel and world read the same mask and material/depth pairs. Pose edits are committed separately.
    private void refreshColumns() {
        try {
            preview=original.image()!=null ? buildImage(original.from(),original.to())
                    : applyLayers(buildText(original.from(),original.to(),VoxelGraphic.Anchor.values()[anchor.get()]));
            preview=preview.withPivot(customPivot());
            error=false;
            glyphError=null;
        } catch (IllegalArgumentException failure) {
            invalid(failure);
            cachedDraft=null;
            VoxelAnimationPreview.clearGeometry();
        }
    }

    private void columnWorldPreview(TimelineModel model,VoxelClip clip) {
        if (!graphicLive || error) return;
        if (!VoxelAnimationPreview.available(model,clip)) {
            ImGui.textWrapped(tr("geoPause"));
            return;
        }
        if (cachedDraft==null || cachedDraft.graphic()!=preview)
            cachedDraft=new VoxelClip(clip.getLabel(),0,1,preview);
        publishDraft(clip);
    }

    private void publishDraft(VoxelClip clip) {
        try {
            var from=pose(0);
            var to=animate ? pose(1) : from;
            transformError=false;
            if (keyDraft == null || !keyDraft.changed() && !keyDraft.matches(clip))
                keyDraft = VoxelKeyDraft.capture(clip);
            if (!keyDraft.matches(clip)) {
                VoxelAnimationPreview.clearGeometry();
                return;
            }
            cachedDraft.setGrid(grid);
            var shape=cachedDraft.graphic();
            var start=grid.snap(shape,from);
            var end=grid.snap(shape,to);
            if (keyDraft!=snapSource || !grid.equals(snapSettings) || shape!=snapShape) {
                snappedKeys=grid.mode()==VoxelGrid.Mode.FREE ? keyDraft : keyDraft.transform(p -> grid.snap(shape,p));
                snapSource=keyDraft;
                snapSettings=grid;
                snapShape=shape;
            }
            VoxelAnimationPreview.showGeometry(clip,cachedDraft,start,end,draftSink,snappedKeys);
            ImGui.textUnformatted(tr("geoCount")+" "+cachedDraft.count());
        } catch (IllegalArgumentException invalid) {
            VoxelAnimationPreview.clearGeometry();
            transformError=true;
        }
    }

    private void capturedPreview(TimelineModel model,VoxelClip clip) {
        if (!VoxelAnimationPreview.available(model,clip)) {
            ImGui.textWrapped(tr("geoPause"));
            return;
        }
        var pivot=VoxelGraphic.Anchor.values()[anchor.get()];
        if (cachedDraft==null || cachedDraft.graphic().anchor()!=pivot)
            cachedDraft=new VoxelClip(clip.getLabel(),0,1,
                    original.withAnchor(pivot).withPivot(customPivot()));
        publishDraft(clip);
    }

    private void materialPage(VoxelGraphic before) {
        if (before.image()!=null) {
            imageControls(true);
            return;
        }
        boolean changed=blockControls();
        if (before.structure()!=null) {
            if (blocks.isEmpty()) ImGui.combo(tr("geoMaterial"),material,tr("colors").split(","));
            return;
        }
        if (blocks.isEmpty()) {
            ImGui.separator();
            String[] palette = tr("colors").split(",");
            changed |= ImGui.combo(tr("front"), material, palette);
            if (ImGui.checkbox(tr("separate"), separate)) {
                changed=true;
                separate = !separate;
                if (separate) { side.set(material.get()); back.set(material.get()); edge.set(material.get()); }
            }
            if (separate) {
                changed |= ImGui.combo(tr("side"), side, palette);
                changed |= ImGui.combo(tr("rear"), back, palette);
                changed |= ImGui.combo(tr("edge"), edge, palette);
            }
        }
        if (changed) refreshText(false,true);
        if (filter==Page.MATERIAL && !error) drawPreview();
    }

    private VoxelGrid grid, savedGrid;
    private static final float[] MOVES={.0625f,.125f,.25f,.5f,1,2,4,8};
    private static final float[] ANGLES={1,5,15,30,45,90};
    private static final float[] SIZES={.0625f,.125f,.25f,.5f,1};

    private static float gridStep(String label,float value,float[] steps) {
        int index=0;
        String[] names=new String[steps.length];
        for (int i=0;i<steps.length;i++) {
            if (steps[i]==value) index=i;
            names[i]=Float.toString(steps[i]);
        }
        var selected=new ImInt(index);
        return ImGui.combo(tr(label),selected,names) ? steps[selected.get()] : value;
    }

    private void gridControls(TimelineModel model,VoxelClip clip) {
        var choice=new ImInt(grid.mode().ordinal());
        ImGui.combo(tr("gridMode"),choice,tr("gridModes").split(","));
        var mode=VoxelGrid.Mode.values()[choice.get()];
        float move=grid.movement(), angle=grid.rotation(), size=grid.scaling();
        if (mode==VoxelGrid.Mode.STEP) {
            move=gridStep("gridMove",move,MOVES);
            angle=gridStep("gridAngle",angle,ANGLES);
            size=gridStep("gridSize",size,SIZES);
        }
        boolean guide=grid.guide();
        if (ImGui.checkbox(tr("gridGuide"),guide)) guide=!guide;
        grid=new VoxelGrid(mode,move,angle,size,guide);
        boolean align=ImGui.button(tr("gridAlign"));
        sameLineIfFits("gridUnit");
        boolean unit=ImGui.button(tr("gridUnit"));
        if (align || unit) {
            try {
                var g=build();
                var keys=keyDraft!=null && keyDraft.changed() ? keyDraft : VoxelKeyDraft.capture(clip);
                if (!keys.matches(clip)) { ImGui.textWrapped(tr("keyConflict")); return; }
                var a=VoxelGrid.align(g,g.from(),unit);
                var z=VoxelGrid.align(g,g.to(),unit);
                draftSink.set(a,z,keys.transform(p -> VoxelGrid.align(g,p,unit)));
                grid=new VoxelGrid(VoxelGrid.Mode.WORLD,move,angle,size,guide);
                transformError=false;
            } catch (IllegalArgumentException invalid) { ImGui.textWrapped(tr("transformInvalid")); }
        }
        if (grid.mode()!=VoxelGrid.Mode.FREE) ImGui.textWrapped(tr("gridHint"));
        float time=model.getCurrentTime();
        var displayed=VoxelAnimationPreview.renderSource(clip,graphicLive);
        var current=VoxelAnimationPreview.renderPose(clip,time,graphicLive);
        ImGui.textWrapped(tr(VoxelGrid.aligned(displayed.graphic(),current) ? "gridAligned" : "gridOff"));
    }

    private void transformPage(TimelineModel model,VoxelClip clip) {
        gridControls(model,clip);
        if (graphicLive) {
            gizmoMode();
            ImGui.textWrapped(tr(clip.getClipKeyframes().isEmpty() ? "transformHint" : "transformKeys"));
        } else gizmoMode();
        boolean pivotChanged=ImGui.combo(tr("anchor"),anchor,tr("anchors").split(","));
        var prior=customPivot();
        if (prior!=null) {
            VoxelNumericFields.row("pivotAxes",pivotXYZ,new float[]{original.width()*.5f,original.height()*.5f,original.depth()*.5f});
            pivotChanged |= !prior.equals(customPivot());
        }
        if (pivotChanged) {
            cachedDraft=null;
            if (original.structure()!=null) cachedShape=null;
            else if (original.image()!=null) refreshColumns();
            else refreshText(false,true);
        }
        if (ImGui.checkbox(tr("animate"), animate)) {
            animate = !animate;
            if (animate && !endPoseInitialized) {
                endPoseInitialized = true;
                precise[1] = precise[0];
                position[1] = position[0].clone();
                tilt[1] = tilt[0].clone();
                angleSize[1] = angleSize[0].clone();
            }
        }
        for (int i = 0; i < (animate ? 2 : 1); i++) {
            ImGui.pushID(i);
            if (animate) ImGui.textUnformatted(tr(i == 0 ? "start" : "end"));
            VoxelNumericFields.pose(position[i],angleSize[i],tilt[i],i==0 ? original.from() : original.to());
            ImGui.popID();
        }
        ImGui.separator();
        float time = model.getCurrentTime();
        var at = clip.findKeyframeAt(time, .0001f);
        ImGui.beginDisabled(graphicLive || !clip.containsTime(time));
        if (ImGui.button(tr(at == null ? "addKey" : "editKey"))) {
            model.setPlaying(false);
            if (at == null) {
                at = new com.director.core.voxel.VoxelKeyframe(time, clip.grid().snap(clip.graphic(),clip.sample(time)));
                TimelineCommandBridge.execute(new com.director.ui.timeline.commands.AddClipKeyframeCommand(
                        model, clip.getParentTrack(), clip, at));
            }
            select(model, at);
        }
        ImGui.endDisabled();
        ImGui.beginDisabled(graphicLive);
        for (var key : clip.getClipKeyframes()) {
            if (ImGui.selectable(String.format(java.util.Locale.ROOT, "%.3f s · %s##%s",
                    key.getTime(), key.getInterpolation().getDisplayName(), key.getId()))) select(model, key);
        }
        ImGui.endDisabled();
    }

    private void animationPage(TimelineModel model,VoxelClip clip,VoxelGraphic before) {
        if (ImGui.collapsingHeader(tr("animationPresets"))) animationTools(model,clip);
        if (ImGui.collapsingHeader(tr("motionSection"),imgui.flag.ImGuiTreeNodeFlags.DefaultOpen)) {
            boolean columns = before.glyphs().isEmpty();
            entrance.draw("entrance",columns);
            exit.draw("exit",columns);
            ImGui.inputInt(tr("seed"),seed);
        }
        if (before.structure()==null || before.structure().geometry()!=null) {
            if (ImGui.collapsingHeader(tr("paintSection"),imgui.flag.ImGuiTreeNodeFlags.DefaultOpen)) {
                if (VoxelFlow.available(before) || flowConfigured) flowControls(model,clip,before);
                else if (ImGui.treeNode(tr("flow"))) {
                    ImGui.textWrapped(tr("flowNeedsPattern"));
                    ImGui.treePop();
                }
                if (before.image()==null) paintLayerControls();
                paintPresets();
                if (ImGui.combo(tr("paintMode"),paintMode,tr("paintModes").split(","))) {
                    paintOffset = 0;
                    if (paintMode.get()!=0)
                        paintPlays.set(VoxelPaint.Timing.defaults(VoxelPaint.Mode.values()[paintMode.get()-1]).plays());
                }
                if (paintMode.get()!=0) {
                    paintControls();
                    paintTimingControls();
                    if (paintOffset>0 && ImGui.button(tr("paintRestart"))) paintOffset=0;
                }
            }
        } else if (paintMode.get()!=0) ImGui.textWrapped(tr("paintUnsupported"));
        if (ImGui.collapsingHeader(tr("transitionSection"))) {
            ImGui.combo(tr("morph"),morphMode,tr("morphModes").split(","));
            if (morphMode.get()!=0) {
                VoxelNumericFields.number("morphSeconds",morphDuration,.01f,.01f,600f,1);
                var target = com.director.core.voxel.VoxelMorph.adjacent(clip);
                if (target == null) ImGui.textWrapped(tr("morphMissing"));
                else {
                    ImGui.textUnformatted(tr("morphTarget")+" "+target.getLabel());
                    ImGui.textWrapped(tr("morphInfo"));
                }
            }
            if (com.director.core.voxel.VoxelMorph.incoming(clip)) ImGui.textWrapped(tr("morphIncoming"));
            ImGui.textWrapped(tr("effectsHint"));
        }
    }

    private void diagnostics(VoxelClip clip) {
        if (!ImGui.collapsingHeader(tr("diagnostics"))) return;
        if (ImGui.checkbox(tr("noCull"),com.director.client.renderer.VoxelRenderer.disableCulling))
            com.director.client.renderer.VoxelRenderer.disableCulling = !com.director.client.renderer.VoxelRenderer.disableCulling;
        if (clip.graphic().structure()!=null) {
            var stats = VoxelRenderStats.current(clip);
            if (stats!=null) {
                ImGui.textUnformatted(tr(stats.dynamic() ? "dynamicCount" : "staticCount")+" "+stats.submitted());
                if (stats.lookups()>0) ImGui.textUnformatted(tr("cacheHits")+" "+stats.percent()
                        +"% ("+stats.hits()+"/"+stats.lookups()+")");
            }
        }
    }

    private boolean validTransform() {
        try {
            pose(0);
            if (animate) pose(1);
            transformError=false;
        } catch (IllegalArgumentException invalid) {
            transformError=true;
        }
        return !transformError;
    }

    private void applyControls(TimelineModel model,VoxelClip clip,VoxelGraphic before) {
        var pendingKeys = keyDraft != null && keyDraft.changed() ? keyDraft : null;
        boolean conflict = pendingKeys != null && !pendingKeys.matches(clip);
        if (conflict) ImGui.textWrapped(tr("keyConflict"));
        ImGui.beginDisabled(conflict || com.director.client.gizmo.GizmoManager.get().isDraggingHandle());
        boolean applyAll = ImGui.button(tr("applyAll"));
        ImGui.endDisabled();
        if (applyAll && !conflict && validTransform()) {
            try {
                var oldGrid=clip.grid();
                var nextGrid=grid;
                var next = nextGrid.snap(build());
                var baseKeys=pendingKeys!=null ? pendingKeys : VoxelKeyDraft.capture(clip);
                var adjusted=baseKeys.transform(p -> nextGrid.snap(next,p));
                var keys=adjusted.changed() ? adjusted : null;
                String label = clip.getLabel();
                var previous = clip.effects();
                VoxelEffects effects;
                try {
                    effects = draftEffects();
                    animationError = false;
                } catch (IllegalArgumentException invalid) {
                    animationError = true;
                    return;
                }
                String newLabel = label.equals(before.text().replace('\n',' ')) ? next.text().replace('\n',' ') : label;
                if (!oldGrid.equals(nextGrid) || !before.equals(next) || !previous.equals(effects) || keys != null) {
                    var command=new StateChangeCommand(model,tr("applyAll"),
                            () -> { apply(clip,before,label); clip.setGrid(oldGrid); clip.setEffects(previous); if (keys != null) keys.install(clip,false); },
                            () -> { apply(clip,next,newLabel); clip.setGrid(nextGrid); clip.setEffects(effects); if (keys != null) keys.install(clip,true); });
                    if (TimelineCommandBridge.execute(command)!=TimelineCommand.Result.APPLIED) return;
                }
                VoxelAnimationPreview.clear();
                VoxelAnimationPreview.clearGeometry();
                reset(clip);
            } catch (IllegalArgumentException ex) { invalid(ex); }
        }
        if (ImGui.isItemHovered()) ImGui.setTooltip(tr("applyAllHint"));
        sameLineIfFits("reset");
        if (ImGui.button(tr("reset"))) reset(clip);
    }

    static boolean supportsWorldPreview(VoxelGraphic graphic) {
        return graphic.structure()==null || graphic.structure().geometry()!=null;
    }

    enum Page {
        ALL, GRAPHIC, MATERIAL, TRANSFORM, ANIMATION, PLACEMENT;

        String label() {
            return this==ALL ? com.director.i18n.DirectorI18n.translate("gui.director.properties.clip.tab_all")
                    : tr("page"+name());
        }

        boolean includes(Page section) {
            return section!=ALL && (this==ALL || this==section);
        }

        boolean available(VoxelGraphic graphic) {
            return this!=MATERIAL || graphic.structure()==null || graphic.structure().geometry()!=null;
        }

        boolean showGeometry(boolean live) {
            return this==ALL || this==GRAPHIC || this==MATERIAL || this==TRANSFORM || live;
        }
    }

    private static java.lang.ref.WeakReference<VoxelClip> placementRequest = new java.lang.ref.WeakReference<>(null);
    public static void requestPlacement(VoxelClip clip) {
        placementRequest = new java.lang.ref.WeakReference<>(clip);
    }

    private Page filter=Page.ALL;

    static int columns(float width,float gap,float minimum,int count) {
        int fit=Math.max(1,Math.min(count,(int)((width+gap)/(minimum+gap))));
        return fit<count ? Math.min(fit,(count+1)/2) : fit;
    }

    private boolean filters(VoxelClip clip,VoxelGraphic graphic) {
        boolean reveal=placementRequest.get()==clip;
        if (reveal) {
            placementRequest.clear();
            filter=Page.PLACEMENT;
        }
        if (!filter.available(graphic)) filter=Page.ALL;
        var pages=Page.values();
        float width=ImGui.getContentRegionAvailX(), gap=ImGui.getStyle().getItemSpacing().x;
        float minimum=UITheme.scaled(36f);
        for (var page:pages)
            minimum=Math.max(minimum,ImGui.calcTextSize(page.label()).x+2*ImGui.getStyle().getFramePadding().x);
        int cols=columns(width,gap,minimum,pages.length);
        float w=Math.max(1,(width-gap*(cols-1))/cols);
        var active=filter;
        for (int i=0;i<pages.length;i++) {
            var page=pages[i];
            if (i%cols!=0) ImGui.sameLine();
            boolean selected=active==page;
            ImGui.beginDisabled(!page.available(graphic));
            if (selected) {
                var fill=UITheme.toFloatArrayPublic(UITheme.DarkTheme.TAB_ACTIVE);
                ImGui.pushStyleColor(ImGuiCol.Button,fill[0],fill[1],fill[2],fill[3]);
                ImGui.pushStyleColor(ImGuiCol.ButtonHovered,fill[0],fill[1],fill[2],fill[3]);
            }
            try {
                if (ImGui.button(page.label()+"##voxelFilter"+page.name(),w,UITheme.Spacing.BUTTON_HEIGHT)) {
                    filter=page;
                    reveal=true;
                }
            } finally {
                if (selected) ImGui.popStyleColor(2);
                ImGui.endDisabled();
            }
        }
        ImGui.separator();
        return reveal;
    }

    private void liveControl(Page page,VoxelGraphic before) {
        if (graphicLive || page.includes(Page.TRANSFORM) || supportsWorldPreview(before) && page.showGeometry(false)) {
            String liveLabel=page==Page.TRANSFORM || !supportsWorldPreview(before) ? "transformLive"
                    : before.image()!=null ? "imageLive" : before.structure()==null ? "textLive" : "geoLive";
            ImGui.beginDisabled(com.director.client.gizmo.GizmoManager.get().isDraggingHandle());
            if (ImGui.checkbox(tr(liveLabel),graphicLive)) {
                graphicLive=!graphicLive;
                if (!graphicLive) VoxelAnimationPreview.clearGeometry();
                else {
                    com.director.client.gizmo.VoxelGizmo.stop();
                    VoxelAnimationPreview.clear();
                }
            }
            ImGui.endDisabled();
        }
    }

    private boolean cards(TimelineModel model,VoxelClip clip,VoxelGraphic before,boolean disabled,boolean reveal) {
        boolean graphicShown=false, animationShown=false;
        for (var page:Page.values()) {
            if (!filter.includes(page) || !page.available(before)) continue;
            if (reveal && filter==page) ImGui.setNextItemOpen(true);
            String id="voxelSection"+page.name();
            boolean open=Card.begin(id,page.label(),page!=Page.PLACEMENT);
            try {
                if (!open) continue;
                ImGui.pushID(id);
                ImGui.beginDisabled(disabled);
                try {
                    switch (page) {
                        case GRAPHIC -> {
                            graphicShown=true;
                            graphicPage(before,clip);
                            diagnostics(clip);
                        }
                        case MATERIAL -> materialPage(before);
                        case TRANSFORM -> transformPage(model,clip);
                        case ANIMATION -> {
                            animationShown=true;
                            if (ImGui.button(tr("applyAnimation"))) {
                                try { commitAnimation(model,clip,draftEffects(),"applyAnimation"); }
                                catch (IllegalArgumentException invalid) { animationError=true; }
                            }
                            sameLineIfFits("resetAnimation");
                            if (ImGui.button(tr("resetAnimation"))) resetEffects(clip.effects());
                            previewControls(model,clip,true);
                            ImGui.separator();
                            animationPage(model,clip,before);
                        }
                        case PLACEMENT -> {
                            ImGui.textWrapped(tr("placementHint"));
                            if (graphicLive || VoxelAnimationPreview.forClip(clip)!=null)
                                ImGui.textWrapped(tr("stopBeforePlace"));
                            ImGui.beginDisabled(graphicLive);
                            try { placement.render(model,clip); }
                            finally { ImGui.endDisabled(); }
                        }
                    }
                } finally {
                    ImGui.endDisabled();
                    ImGui.popID();
                }
            } finally { Card.end(); }
        }
        if (!animationShown && VoxelAnimationPreview.forClip(clip)!=null) previewControls(model,clip,false);
        return graphicShown;
    }

    @Override public boolean renderProperties(VoxelClip clip) {
        var model = DirectorServices.get().containerTimeline().getTimelineModel();
        if (model == null || model.findTrackForClip(clip) == null) return false;
        if (owner != clip || original != clip.graphic() || !clip.grid().equals(savedGrid)) reset(clip);
        if (savedEffects != clip.effects()) resetEffects(clip.effects());
        var before = original;
        var animationBefore = clip.effects();
        boolean reveal=filters(clip,before);
        boolean disabled = clip.getParentTrack().isLocked()
                || model.isPlaying()
                || model.isScrubbing()
                || com.director.export.video.VideoExportManager.getInstance().isExporting();
        ImGui.beginDisabled(disabled);
        try { applyControls(model,clip,before); }
        finally { ImGui.endDisabled(); }
        if (before!=clip.graphic()) return true;
        ImGui.beginDisabled(disabled);
        try { liveControl(filter,before); }
        finally { ImGui.endDisabled(); }
        boolean graphicShown=cards(model,clip,before,disabled,reveal);
        var page=filter;
        if (graphicLive) VoxelAnimationPreview.markLive(clip);
        ImGui.beginDisabled(disabled);
        try {
            // Preview lifetime belongs to the selected clip, not to the open section.
            if (before.structure()==null) {
                // Finish pending typing even when the user collapses the graphic card during the debounce interval.
                if (before.image()==null && !graphicShown) refreshText(false,false);
                columnWorldPreview(model,clip);
            } else if (before.structure().geometry()!=null
                    && page.showGeometry(graphicLive))
                geometryPreview(model,clip,before.structure().geometry().kind());
            else if (graphicLive && before.structure().geometry()==null)
                capturedPreview(model,clip);
            // Re-sample after edits below the toolbar, keeping the same loop clock.
            var active=VoxelAnimationPreview.forClip(clip);
            if (active!=null && page.includes(Page.ANIMATION)) {
                try {
                    var edited=draftEffects();
                    if (!edited.equals(active.draft()))
                        VoxelAnimationPreview.update(clip,edited,active.mode(),System.nanoTime());
                    animationError=false;
                } catch (IllegalArgumentException invalid) { animationError=true; }
            }
            if ((transformError || page.includes(Page.TRANSFORM)) && !validTransform())
                ImGui.textWrapped(tr("transformInvalid"));
            if (animationError) ImGui.textWrapped(tr("animationInvalid"));
            if (error) ImGui.textWrapped(glyphError!=null ? glyphError : tr(before.structure()!=null && before.structure().geometry()!=null ? "geoError" : before.image() == null ? "invalid" : "imageError"));

        } finally { ImGui.endDisabled(); }
        return before != clip.graphic() || animationBefore != clip.effects();
    }
}
