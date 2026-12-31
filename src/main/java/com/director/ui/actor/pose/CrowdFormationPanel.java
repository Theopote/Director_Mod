package com.director.ui.actor.pose;

import com.director.actor.path.ActorCollisionDimensions;
import com.director.actor.path.ActorGroundTerrain;
import com.director.actor.preview.ActorPreviewManager;
import com.director.timeline.model.entity.EntityAnimationClip.Formation;
import imgui.ImGui;
import imgui.flag.ImGuiSliderFlags;
import imgui.type.*;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.resource.language.I18n;
import net.minecraft.util.math.Vec3d;

import java.util.*;

final class CrowdFormationPanel {
    private static final ImBoolean enabled=new ImBoolean(),inward=new ImBoolean(true),avoidance=new ImBoolean(true);
    private static final ImInt shape=new ImInt();
    private static final float[] spacing={2},clearance={3},yaw={0};
    private static final int[] seed={42};
    private static final float[] entrance={0},exit={0},stagger={0};
    private static Vec3d center;
    private static boolean portable;
    private static CrowdFormation preview;
    private static long world;
    private static List<ActorCrowd.Part> cast=List.of();

    private static String text(String key) { return I18n.translate("gui.director.actor.assets.stage_"+key); }

    static void reset() {
        center=null;
        preview=null;
        cast=List.of();
        portable=false;
        enabled.set(false);
        avoidance.set(true);
        entrance[0]=exit[0]=stagger[0]=0;
    }

    static void load(Formation saved) {
        reset();
        enabled.set(saved!=null);
        shape.set(saved==null?0:CrowdStage.Shape.valueOf(saved.shape()).ordinal());
        spacing[0]=saved==null?2:saved.spacing();
        clearance[0]=saved==null?3:saved.clearance();
        yaw[0]=saved==null?0:saved.yaw();
        inward.set(saved==null || saved.faceCenter());
        seed[0]=saved==null?42:saved.seed();
        if (saved!=null) {
            center=new Vec3d(saved.x(),saved.y(),saved.z());
            avoidance.set(saved.avoidance());
            entrance[0]=saved.entrance();
            exit[0]=saved.exit();
            stagger[0]=saved.stagger();
        }
    }

    static void loadPortable(Formation saved) {
        load(saved);
        portable=saved!=null;
        center=null;
    }

    static CrowdFormation draw(ActorCrowdBatch batch,List<ActorCrowd.Part> parts,boolean layout) {
        if (layout) ImGui.checkbox(text("arrange"),enabled);
        if (!enabled.get()) {
            preview=null;
            if (batch!=null && batch.setup().formation()!=null) ImGui.textWrapped(text("remove_layout"));
            return null;
        }
        if (parts.size()>64) throw new IllegalArgumentException(text("limit"));
        var player=MinecraftClient.getInstance().player;
        if (player==null) throw new IllegalArgumentException(text("world"));
        boolean capture=layout && ImGui.button(text("capture"),-1,0);
        if (center==null || capture) {
            center=new Vec3d(player.getX(),player.getY(),player.getZ());
            if (capture || !portable) yaw[0]=net.minecraft.util.math.MathHelper.wrapDegrees(player.getYaw());
            portable=false;
        }
        if (layout) {
            ImGui.textDisabled(String.format(Locale.ROOT,"X %.1f   Y %.1f   Z %.1f",center.x,center.y,center.z));
            ImGui.setNextItemWidth(-1);
            ImGui.combo("##recastShape",shape,new String[]{text("grid"),text("ring"),text("scatter")});
            int flags=ImGuiSliderFlags.AlwaysClamp;
            ImGui.sliderFloat(text("spacing"),spacing,1,6,"%.1f",flags);
            ImGui.sliderFloat(text("clearance"),clearance,1,16,"%.1f",flags);
            ImGui.sliderFloat(text("yaw"),yaw,-180,180,"%.1f°",flags);
            ImGui.checkbox(text("inward"),inward);
            if (shape.get()==2) ImGui.sliderInt(text("seed"),seed,0,9999);
            ImGui.sliderFloat(text("entrance"),entrance,0,30,"%.2f s",flags);
            ImGui.sliderFloat(text("exit"),exit,0,30,"%.2f s",flags);
            if (entrance[0]>0 || exit[0]>0) {
                ImGui.sliderFloat(text("stagger"),stagger,0,.75f,"%.2f",flags);
                ImGui.checkbox(text("avoidance"),avoidance);
                ImGui.textWrapped(text(avoidance.get()?"avoid_hint":"transit_hint"));
            }
        }
        var settings=new Formation(CrowdStage.Shape.values()[shape.get()].name(),spacing[0],clearance[0],
                seed[0],center.x,center.y,center.z,yaw[0],inward.get(),entrance[0],exit[0],stagger[0],avoidance.get());
        long revision=ActorPreviewManager.getInstance().worldRevision();
        if (preview!=null && (!preview.settings().equals(settings) || !cast.equals(parts) || world!=revision))
            preview=null;
        if ((layout || preview==null) && ImGui.button(text("preview"),-1,0)) {
            preview=null;
            preview=build(batch,parts,settings);
            cast=parts;
            world=revision;
        }
        if (preview==null) throw new IllegalArgumentException(text("preview_required"));
        if (layout) CrowdStagePanel.diagram(preview.plan(),settings.faceCenter(),preview);
        if (settings.entrance()>0 || settings.exit()>0) {
            var clip=preview.clips().values().iterator().next();
            ImGui.textDisabled(String.format(Locale.ROOT,"%.2f – %.2f s",clip.getStartTime(),clip.getEndTime()));
        }
        return preview;
    }

    static void confirm(ActorCrowdBatch batch,List<ActorCrowd.Part> parts,CrowdFormation expected) {
        if (expected==null) return;
        var fresh=build(batch,parts,expected.settings());
        if (world!=ActorPreviewManager.getInstance().worldRevision() || !fresh.plan().equals(expected.plan())
                || fresh.clips().entrySet().stream().anyMatch(e->!e.getValue().currentPosition()
                        .equals(expected.clips().get(e.getKey()).currentPosition())))
            throw new IllegalArgumentException(text("preview_required"));
    }

    private static CrowdFormation build(ActorCrowdBatch batch,List<ActorCrowd.Part> parts,Formation settings) {
        var mc=MinecraftClient.getInstance();
        if (mc.world==null || mc.player==null) throw new IllegalArgumentException(text("world"));
        var manager=ActorPreviewManager.getInstance();
        var own=new HashSet<net.minecraft.entity.Entity>();
        for (var p:parts) own.add(manager.getPreview(p.actor()));
        var occupied=new ArrayList<Vec3d>();
        occupied.add(new Vec3d(mc.player.getX(),mc.player.getY(),mc.player.getZ()));
        for (var e:manager.getPreviewEntities())
            if (!e.isRemoved() && !own.contains(e)) occupied.add(new Vec3d(e.getX(),e.getY(),e.getZ()));
        return CrowdFormation.build(batch,parts,settings,look->{
            var dim=ActorPreviewManager.previewEntityType(look.type()).getDimensions();
            return new ActorGroundTerrain(mc.world,new ActorCollisionDimensions(
                    dim.width()*look.scale(),dim.height()*look.scale()));
        },occupied);
    }
}
