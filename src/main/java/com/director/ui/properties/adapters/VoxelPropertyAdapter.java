package com.director.ui.properties.adapters;

import com.director.core.DirectorServices;
import com.director.core.voxel.VoxelClip;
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
import com.director.client.gizmo.GizmoMode;
import com.director.client.gizmo.VoxelGizmo;
import com.director.core.voxel.VoxelGraphic;
import com.director.ui.properties.IPropertyAdapter;
import com.director.ui.timeline.commands.StateChangeCommand;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import imgui.ImGui;
import imgui.type.ImInt;
import imgui.type.ImString;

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
    private boolean proportional;
    private int palette;
    private final ImInt anchor = new ImInt();
    private final ImInt wall = new ImInt(1);
    private boolean shell, geometryLive;
    private final com.director.ui.blocklibrary.BlockPicker picker = new com.director.ui.blocklibrary.BlockPicker();
    private java.util.List<VoxelStructure.State> blocks = java.util.List.of();

    private java.util.List<Integer> ratios;
    private void blockControls() {
        var selected = picker.draw(blocks,true,ratios);
        if (picker.confirmed()) {
            ratios = picker.weights();
            blocks = selected;
            cachedShape = null;
        }
        if (!blocks.isEmpty()) ImGui.textWrapped(tr("blockOverride")+" "+blocks.getFirst().id());
    }
    private VoxelGeometry cachedShape;
    private VoxelGraphic.Material cachedMaterial;
    private VoxelClip cachedDraft;
    private final ImInt shapeWidth=new ImInt(), shapeDepth=new ImInt(), shapeHeight=new ImInt();
    private final ImInt radius=new ImInt(), tube=new ImInt(), turns=new ImInt();
    private final ImString text = new ImString(512);
    private final ImInt height = new ImInt(), depth = new ImInt(), material = new ImInt();
    private final float[][] position = new float[2][3], angleSize = new float[2][2], tilt = new float[2][2];
    private final VoxelPresetPanel presetPanel = new VoxelPresetPanel();
    private final VoxelPlacementDialog placement = new VoxelPlacementDialog();
    private VoxelClip owner;
    private VoxelEffects savedEffects, copiedEffects;
    private boolean animationError;
    private static final VoxelPreset[] PRESETS = VoxelPreset.values();
    private final ImInt paintMode = new ImInt(), paintTarget = new ImInt();
    private final float[] paintDuration = {1};
    private double paintOffset;
    private final ImInt paintAxis = new ImInt();
    private final java.util.List<ImInt> sequence = new java.util.ArrayList<>();

    private void paintControls() {
        var kind = VoxelPaint.Mode.values()[paintMode.get()-1];
        String[] colors = tr("colors").split(",");
        if (kind==VoxelPaint.Mode.WAVE || kind==VoxelPaint.Mode.RAINBOW)
            ImGui.combo(tr("paintAxis"),paintAxis,tr("paintAxes").split(","));
        if (kind==VoxelPaint.Mode.WAVE || kind==VoxelPaint.Mode.SEQUENCE) {
            for (int i=0;i<sequence.size();i++) {
                ImGui.pushID(i);
                ImGui.combo(tr("paintStep")+" "+(i+1),sequence.get(i),colors);
                ImGui.popID();
            }
            ImGui.beginDisabled(sequence.size()>=16);
            if (ImGui.button(tr("paintAdd"))) sequence.add(new ImInt());
            ImGui.endDisabled();
            ImGui.sameLine();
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
        boolean directed = kind==VoxelPaint.Mode.WAVE || kind==VoxelPaint.Mode.RAINBOW;
        return new VoxelPaint(kind,blocks[paintTarget.get()],paintDuration[0],paintOffset,
                custom ? sequence.stream().map(i -> blocks[i.get()]).toList() : null,
                directed ? VoxelPaint.Axis.values()[paintAxis.get()] : null);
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
                ImGui.dragFloat(tr("seconds"),duration,.01f,.01f,600f);
                if (kind.get()>=VoxelEffects.Kind.FLY.ordinal()) ImGui.dragFloat(tr("distance"),distance,.1f,0f,256f);
                if (ImGui.checkbox(tr("reverse"),reverse)) reverse = !reverse;
            }
            ImGui.popID();
        }

        VoxelEffects.Phase value() {
            return kind.get()==0 ? VoxelEffects.OFF :
                    new VoxelEffects.Phase(VoxelEffects.Kind.values()[kind.get()], duration[0], distance[0], reverse);
        }
    }

    private void resetEffects(VoxelEffects effects) {
        animationDraft(effects);
        VoxelAnimationPreview.clear();
        savedEffects = effects;
    }

    private void animationDraft(VoxelEffects effects) {
        animationError = false;
        var paint = effects.paint();
        paintMode.set(paint==null ? 0 : paint.mode().ordinal()+1);
        paintTarget.set(paint==null ? VoxelGraphic.Material.GOLD_BLOCK.ordinal() : paint.target().ordinal());
        paintDuration[0] = paint==null ? 1 : paint.seconds();
        paintOffset = paint==null ? 0 : paint.offset();
        paintAxis.set(paint==null || paint.axis()==null ? 0 : paint.axis().ordinal());
        sequence.clear();
        for (var block : paint==null || paint.sequence()==null ? VoxelPaint.SPECTRUM : paint.sequence())
            sequence.add(new ImInt(block.ordinal()));
        seed.set(effects.seed());
        morphMode.set(effects.morph().ordinal());
        morphDuration[0] = effects.seconds();
        entrance.reset(effects.entrance());
        exit.reset(effects.exit());
    }
    private VoxelGraphic original;
    private boolean error;
    private String glyphError;
    private void invalid(IllegalArgumentException ex) {
        error = true;
        glyphError = ex instanceof Typography.MissingGlyph glyph
                ? tr("missingGlyph")+" "+Character.toString(glyph.codePoint)+String.format(" (U+%04X)",glyph.codePoint)
                : null;
    }
    private boolean animate;

    @Override public String getAdapterName() { return tr("title"); }
    @Override public Class<VoxelClip> getTargetType() { return VoxelClip.class; }
    @Override public int getPriority() { return 150; }

    private VoxelEffects draftEffects() {
        return new VoxelEffects(entrance.value(),exit.value(),seed.get(),
                VoxelEffects.Morph.values()[morphMode.get()],morphDuration[0],
                draftPaint());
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
        ImGui.sameLine();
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

    private void previewControls(TimelineModel model,VoxelClip clip) {
        var active = VoxelAnimationPreview.forClip(clip);
        boolean available = VoxelAnimationPreview.available(model,clip)
                && !com.director.export.video.VideoExportManager.getInstance().isExporting()
                && com.director.core.DirectorServices.get().uiSelection().getSelectionPayload()==clip;
        VoxelEffects draft = null;
        try { draft = draftEffects(); }
        catch (IllegalArgumentException invalid) { animationError = true; }
        var mode = active==null ? null : active.mode();
        ImGui.beginDisabled(!available || draft==null);
        if (ImGui.button(tr("liveAnimation"))) mode = VoxelAnimationPreview.Mode.LIVE;
        ImGui.beginDisabled(draft==null || draft.entrance().duration()==0);
        if (ImGui.button(tr("loopEntrance"))) mode = VoxelAnimationPreview.Mode.ENTRANCE;
        ImGui.endDisabled();
        ImGui.sameLine();
        ImGui.beginDisabled(draft==null || draft.exit().duration()==0);
        if (ImGui.button(tr("loopExit"))) mode = VoxelAnimationPreview.Mode.EXIT;
        ImGui.endDisabled();
        ImGui.endDisabled();
        if (!available) ImGui.textWrapped(tr("previewUnavailable"));
        if (mode==null) return;
        if (!available) {
            VoxelAnimationPreview.clear();
            return;
        }
        geometryLive = false;
        if (draft!=null) {
            if (mode==VoxelAnimationPreview.Mode.ENTRANCE && draft.entrance().duration()==0
                    || mode==VoxelAnimationPreview.Mode.EXIT && draft.exit().duration()==0)
                mode = VoxelAnimationPreview.Mode.LIVE;
            VoxelAnimationPreview.update(clip,draft,mode,System.nanoTime());
        } else if (active!=null) {
            // Keep the last valid sample during incomplete numeric edits.
            VoxelAnimationPreview.update(clip,active.draft(),active.mode(),System.nanoTime());
        }
        ImGui.textWrapped(tr(switch (mode) {
            case LIVE -> "liveHint";
            case ENTRANCE -> "loopInHint";
            case EXIT -> "loopOutHint";
        }));
        if (ImGui.button(tr("stopAnimation"))) VoxelAnimationPreview.clear();
        ImGui.sameLine();
        if (ImGui.button(tr("cancelAnimation"))) resetEffects(clip.effects());
    }

    private void reset(VoxelClip clip) {
        owner = clip;
        geometryLive = false;
        cachedShape = null;
        cachedDraft = null;
        VoxelAnimationPreview.clearGeometry();
        resetEffects(clip.effects());
        original = clip.graphic();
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
            mode.set(image.mode().ordinal());
            proportional = image.proportional();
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
        material.set(original.material().ordinal());
        animate = !original.from().equals(original.to());
        for (int i = 0; i < 2; i++) {
            var p = i == 0 ? original.from() : original.to();
            position[i] = new float[]{(float)p.x(), (float)p.y(), (float)p.z()};
            tilt[i] = new float[]{p.pitch(), p.roll()};
            angleSize[i] = new float[]{p.yaw(), p.scale()};
        }
    }

    private VoxelGraphic.Pose pose(int i) {
        var xyz = position[i];
        var old = i == 0 ? original.from() : original.to();
        return new VoxelGraphic.Pose(xyz[0] == (float)old.x() ? old.x() : xyz[0],
                xyz[1] == (float)old.y() ? old.y() : xyz[1], xyz[2] == (float)old.z() ? old.z() : xyz[2],
                angleSize[i][0], angleSize[i][1], tilt[i][0], tilt[i][1]);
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
        if (ImGui.checkbox(tr("geoLive"),geometryLive)) geometryLive = !geometryLive;
        if (!geometryLive) { VoxelAnimationPreview.clearGeometry(); return; }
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
                var graphic = shape.generate(original.text(),block,original.from(),original.to(),original.anchor());
                if (!blocks.isEmpty()) graphic = graphic.withPalette(blocks,ratios);
                cachedDraft = new VoxelClip(original.text(),0,1,graphic);
            }
            if (cachedDraft==null) { ImGui.textWrapped(tr("geoError")); return; }
            VoxelAnimationPreview.showGeometry(clip,cachedDraft);
            ImGui.textUnformatted(tr("geoCount")+" "+cachedDraft.count());
        } catch (IllegalArgumentException invalid) {
            ImGui.textWrapped(tr("geoError"));
        }
    }

    private VoxelGraphic build() {
        var graphic = buildBase();
        var chosen = blocks.isEmpty() ? null : blocks;
        return java.util.Objects.equals(chosen,graphic.palette()) && java.util.Objects.equals(ratios,graphic.weights()) ? graphic : graphic.withPalette(chosen,ratios);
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
        if (original.image() != null) {
            return original.image().source().generate(original.text(), imageWidth.get(), imageHeight.get(), proportional,
                    VoxelImage.Mode.values()[mode.get()], depth.get(), threshold.get(), palette, a, animate ? pose(1) : a,
                    VoxelGraphic.Anchor.values()[anchor.get()]);
        }
        var materials = VoxelGraphic.Material.values();
        var front = materials[material.get()];
        var surface = separate ? new VoxelGraphic.Finish(materials[side.get()], materials[back.get()], materials[edge.get()])
                : VoxelGraphic.Finish.solid(front);
        var style = new Typography(fonts[family.get()], face.get(), height.get(), tracking.get(), gap.get(),
                align.get(), outline.get(), hollow);
        return original.edit(text.get(), style, depth.get(), front, surface, a, animate ? pose(1) : a,
                VoxelGraphic.Anchor.values()[anchor.get()]);
    }

    private void imageControls() {
        var source = original.image().source();
        ImGui.textUnformatted(original.text());
        boolean link = ImGui.checkbox(tr("ratio"), proportional);
        if (link) proportional = !proportional;
        if ((ImGui.inputInt(tr("width"), imageWidth) || link) && proportional) {
            imageWidth.set(Math.clamp(imageWidth.get(),1,Math.min(64,Math.max(1,64*source.width()/source.height()))));
            imageHeight.set(Math.max(1,Math.round((float)imageWidth.get()*source.height()/source.width())));
            imageHeight.set(Math.min(64,imageHeight.get()));
        }
        if (ImGui.inputInt(tr("imageHeight"),imageHeight) && proportional) {
            imageHeight.set(Math.clamp(imageHeight.get(),1,Math.min(64,Math.max(1,64*source.height()/source.width()))));
            imageWidth.set(Math.clamp(Math.round((float)imageHeight.get()*source.width()/source.height()),1,64));
        }
        ImGui.combo(tr("imageMode"),mode,tr("imageModes").split(","));
        if (mode.get() != 0) ImGui.inputInt(tr("depth"),depth);
        ImGui.inputInt(tr("threshold"),threshold);
        if (ImGui.treeNode(tr("palette"))) {
            if (ImGui.button(tr("all"))) palette = 65535;
            ImGui.sameLine();
            if (ImGui.button(tr("concrete"))) palette = 255;
            String[] colors = tr("colors").split(",");
            for (int i=0; i<colors.length; i++) {
                int bit = 1<<i;
                if (ImGui.checkbox(colors[i],(palette & bit)!=0)) palette ^= bit;
            }
            ImGui.treePop();
        }
        if (ImGui.button(tr("imagePreview"))) {
            try { preview = build(); error = false; }
            catch (IllegalArgumentException ex) { invalid(ex); }
        }
        if (!error) drawPreview();
    }

    private VoxelGraphic decoded;
    private byte[] pixels;
    private java.util.BitSet bits, border;
    private int count;

    private void drawPreview() {
        if (decoded != preview) {
            decoded = preview;
            pixels = preview.image() == null ? null : preview.image().data();
            bits = preview.cells();
            border = java.util.BitSet.valueOf(java.util.Base64.getDecoder().decode(preview.border()));
            count = 0;
            for (int i=bits.nextSetBit(0);i>=0;i=bits.nextSetBit(i+1))
                count += pixels == null ? preview.depth() : pixels[2*i+1];
        }
        float unit = Math.min(6f, Math.min(Math.max(1f, ImGui.getContentRegionAvailX()) / preview.width(), 100f / preview.height()));
        float left = ImGui.getCursorScreenPosX(), top = ImGui.getCursorScreenPosY();
        int fill = ImGui.getColorU32(.85f,.94f,1,1), stroke = ImGui.getColorU32(.25f,.85f,.72f,1);
        var draw = ImGui.getWindowDrawList();
        for (int i = bits.nextSetBit(0); i >= 0; i = bits.nextSetBit(i+1)) {
            float x = left + i%preview.width()*unit, y = top + i/preview.width()*unit;
            int color = border.get(i) ? stroke : fill;
            if (pixels != null) {
                int rgb = VoxelImage.rgb(pixels[2*i]);
                color = ImGui.getColorU32((rgb>>16)/255f, (rgb>>8&255)/255f,(rgb&255)/255f,1f);
            }
            draw.addRectFilled(x,y,x+unit,y+unit,color);
        }
        ImGui.dummy(unit*preview.width(),unit*preview.height());
        ImGui.textUnformatted(preview.width()+" × "+preview.height()+" × "+preview.depth()+"   "+count+" / "+VoxelGraphic.LIMIT);
    }

    private static void apply(VoxelClip clip, VoxelGraphic g, String label) {
        clip.setGraphic(g);
        clip.setLabel(label);
    }

    @Override public boolean renderProperties(VoxelClip clip) {
        var model = DirectorServices.get().containerTimeline().getTimelineModel();
        if (model == null || model.findTrackForClip(clip) == null) return false;
        if (owner != clip || original != clip.graphic()) reset(clip);
        if (savedEffects != clip.effects()) resetEffects(clip.effects());
        var before = original;
        var animationBefore = clip.effects();
        ImGui.beginDisabled(clip.getParentTrack().isLocked() || com.director.export.video.VideoExportManager.getInstance().isExporting());
        gizmoMode();
        if (ImGui.checkbox(tr("noCull"),com.director.client.renderer.VoxelRenderer.disableCulling))
            com.director.client.renderer.VoxelRenderer.disableCulling = !com.director.client.renderer.VoxelRenderer.disableCulling;
        if (ImGui.collapsingHeader(tr("appearance"), imgui.flag.ImGuiTreeNodeFlags.DefaultOpen)) {
            if (before.structure()!=null) {
                ImGui.textUnformatted(before.text());
                ImGui.textUnformatted(before.width()+" × "+before.height()+" × "+before.depth());
                ImGui.textUnformatted(tr("shapeCount")+" "+clip.count()+" / "+VoxelStructure.LIMIT);
                if (clip.count()>VoxelPlacement.LIMIT) ImGui.textWrapped(tr("shapeBudget"));
                var stats = VoxelRenderStats.current(clip);
                if (stats!=null) {
                    ImGui.textUnformatted(tr(stats.dynamic() ? "dynamicCount" : "staticCount")+" "+stats.submitted());
                    if (stats.lookups()>0) ImGui.textUnformatted(tr("cacheHits")+" "+stats.percent()
                            +"% ("+stats.hits()+"/"+stats.lookups()+")");
                }
                var geometry = before.structure().geometry();
                if (geometry==null) {
                    ImGui.textUnformatted(tr("shapePalette")+" "+before.structure().palette().size());
                    ImGui.textWrapped(tr("shapeHint"));
                } else {
                    var kind = geometry.kind();
                    if (kind==VoxelGeometry.Kind.BOX) {
                        ImGui.inputInt(tr("geoWidth"),shapeWidth);
                        ImGui.inputInt(tr("geoDepth"),shapeDepth);
                    } else ImGui.inputInt(tr("geoRadius"),radius);
                    if (kind!=VoxelGeometry.Kind.SPHERE && kind!=VoxelGeometry.Kind.RING && kind!=VoxelGeometry.Kind.DISC)
                        ImGui.inputInt(tr("geoHeight"),shapeHeight);
                    if (kind==VoxelGeometry.Kind.RING || kind==VoxelGeometry.Kind.HELIX)
                        ImGui.inputInt(tr("geoTube"),tube);
                    if (kind==VoxelGeometry.Kind.HELIX) ImGui.inputInt(tr("geoTurns"),turns);
                    if (kind!=VoxelGeometry.Kind.RING && kind!=VoxelGeometry.Kind.HELIX) {
                        if (ImGui.checkbox(tr("geoShell"),shell)) shell = !shell;
                        if (shell) ImGui.inputInt(tr("geoWall"),wall);
                    }
                    blockControls();
                    if (blocks.isEmpty()) ImGui.combo(tr("geoMaterial"),material,tr("colors").split(","));
                    geometryPreview(model,clip,kind);
                }
            } else if (before.image() != null) imageControls();
            else {
                ImGui.textUnformatted(tr("text"));
                ImGui.inputTextMultiline("##voxel_text", text, -1f, 62f);
                ImGui.combo(tr("font"), family, fonts);
                ImGui.combo(tr("face"), face, tr("faces").split(","));
                ImGui.inputInt(tr("height"), height);
                ImGui.inputInt(tr("depth"), depth);
                ImGui.inputInt(tr("tracking"), tracking);
                ImGui.inputInt(tr("gap"), gap);
                ImGui.combo(tr("align"), align, tr("alignments").split(","));
                ImGui.inputInt(tr("outline"), outline);
                if (ImGui.checkbox(tr("hollow"), hollow)) hollow = !hollow;
                if (ImGui.button(tr("preview"))) {
                    try { preview = build(); error = false; }
                    catch (IllegalArgumentException ex) { invalid(ex); }
                }
                if (!error) drawPreview();
                blockControls();
                ImGui.beginDisabled(!blocks.isEmpty());
                String[] palette = tr("colors").split(",");
                ImGui.combo(tr("front"), material, palette);
                if (ImGui.checkbox(tr("separate"), separate)) {
                    separate = !separate;
                    if (separate) { side.set(material.get()); back.set(material.get()); edge.set(material.get()); }
                }
                if (separate) {
                    ImGui.combo(tr("side"), side, palette);
                    ImGui.combo(tr("rear"), back, palette);
                    ImGui.combo(tr("edge"), edge, palette);
                }
                ImGui.endDisabled();
            }
        }
        if (ImGui.collapsingHeader(tr("transform"))) {
            ImGui.combo(tr("anchor"), anchor, tr("anchors").split(","));
            if (ImGui.checkbox(tr("animate"), animate)) {
                animate = !animate;
                if (animate) {
                    position[1] = position[0].clone();
                    tilt[1] = tilt[0].clone();
                    angleSize[1] = angleSize[0].clone();
                }
            }
            for (int i = 0; i < (animate ? 2 : 1); i++) {
                ImGui.pushID(i);
                if (animate) ImGui.textUnformatted(tr(i == 0 ? "start" : "end"));
                ImGui.inputFloat3(tr("position"), position[i]);
                ImGui.inputFloat2(tr("angleSize"), angleSize[i]);
                ImGui.inputFloat2(tr("tilt"), tilt[i]);
                ImGui.popID();
            }
        }
        ImGui.separator();
        if (ImGui.collapsingHeader(tr("animation"))) {
            animationTools(model,clip);
            boolean columns = before.glyphs().isEmpty();
            entrance.draw("entrance",columns);
            exit.draw("exit",columns);
            ImGui.inputInt(tr("seed"),seed);
            if (before.structure()==null || before.structure().geometry()!=null) {
                if (ImGui.combo(tr("paintMode"),paintMode,tr("paintModes").split(","))) paintOffset = 0;
                if (paintMode.get()!=0) {
                    paintControls();
                    ImGui.dragFloat(tr("paintDuration"),paintDuration,.01f,.01f,600f);
                    if (paintOffset>0 && ImGui.button(tr("paintRestart"))) paintOffset=0;
                    ImGui.textWrapped(tr(paintMode.get()>4 ? "paintLoopHint" : "paintHint"));
                }
            } else if (paintMode.get()!=0) ImGui.textWrapped(tr("paintUnsupported"));
            ImGui.combo(tr("morph"),morphMode,tr("morphModes").split(","));
            if (morphMode.get()!=0) {
                ImGui.dragFloat(tr("morphSeconds"),morphDuration,.01f,.01f,600f);
                var target = com.director.core.voxel.VoxelMorph.adjacent(clip);
                if (target == null) ImGui.textWrapped(tr("morphMissing"));
                else {
                    ImGui.textUnformatted(tr("morphTarget")+" "+target.getLabel());
                    ImGui.textWrapped(tr("morphInfo"));
                }
            }
            if (com.director.core.voxel.VoxelMorph.incoming(clip)) ImGui.textWrapped(tr("morphIncoming"));
            ImGui.textWrapped(tr("effectsHint"));
            previewControls(model,clip);
            if (ImGui.button(tr("applyAnimation"))) {
                try { commitAnimation(model,clip,draftEffects(),"applyAnimation"); }
                catch (IllegalArgumentException invalid) { animationError = true; }
            }
            if (animationError) ImGui.textWrapped(tr("animationInvalid"));
        }
        if (ImGui.button(tr("apply"))) {
            try {
                var next = build();
                String label = clip.getLabel();
                var previous = clip.effects();
                var effects = draftEffects();
                String newLabel = label.equals(before.text().replace('\n',' ')) ? next.text().replace('\n',' ') : label;
                if (!before.equals(next) || !previous.equals(effects))
                    TimelineCommandBridge.execute(new StateChangeCommand(model, tr("apply"),
                            () -> { apply(clip, before, label); clip.setEffects(previous); },
                            () -> { apply(clip, next, newLabel); clip.setEffects(effects); }));
                VoxelAnimationPreview.clear();
                VoxelAnimationPreview.clearGeometry();
                geometryLive = false;
                error = false;
            } catch (IllegalArgumentException ex) { invalid(ex); }
        }
        ImGui.sameLine();
        if (ImGui.button(tr("reset"))) reset(clip);
        if (error) ImGui.textWrapped(glyphError!=null ? glyphError : tr(before.structure()!=null && before.structure().geometry()!=null ? "geoError" : before.image() == null ? "invalid" : "imageError"));
        ImGui.separator();
        float time = model.getCurrentTime();
        var at = clip.findKeyframeAt(time, .0001f);
        ImGui.beginDisabled(!clip.containsTime(time));
        if (ImGui.button(tr(at == null ? "addKey" : "editKey"))) {
            model.setPlaying(false);
            if (at == null) {
                at = new com.director.core.voxel.VoxelKeyframe(time, clip.sample(time));
                TimelineCommandBridge.execute(new com.director.ui.timeline.commands.AddClipKeyframeCommand(
                        model, clip.getParentTrack(), clip, at));
            }
            select(model, at);
        }
        ImGui.endDisabled();
        for (var key : clip.getClipKeyframes()) {
            if (ImGui.selectable(String.format(java.util.Locale.ROOT, "%.3f s · %s##%s",
                    key.getTime(), key.getInterpolation().getDisplayName(), key.getId()))) select(model, key);
        }
        ImGui.beginDisabled(VoxelAnimationPreview.forClip(clip)!=null || VoxelAnimationPreview.geometryFor(clip)!=null);
        placement.render(model,clip);
        ImGui.endDisabled();
        ImGui.endDisabled();
        return before != clip.graphic() || animationBefore != clip.effects();
    }
}
