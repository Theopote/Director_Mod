package com.director.ui.container;

import com.director.core.DirectorServices;
import com.director.core.container.Container;
import com.director.core.voxel.*;
import com.director.timeline.model.*;
import com.director.ui.selection.SelectionType;
import com.director.ui.timeline.commands.*;
import net.minecraft.client.MinecraftClient;
import net.minecraft.text.Text;

public final class VoxelImport {
    private VoxelImport() {}

    public static void copy(Container source, TimelineTrack destination) {
        var model = DirectorServices.get().containerTimeline().getTimelineModel();
        if (model!=null) copy(source,destination,model.getCurrentTime());
    }

    public static void copy(Container source,TimelineTrack destination,float time) {
        var model = DirectorServices.get().containerTimeline().getTimelineModel();
        if (model == null || com.director.export.video.VideoExportManager.getInstance().isExporting()) return;
        if (destination!=null && (destination.isLocked() || destination.getType()!=TrackType.VOXEL
                || !model.getTracks().contains(destination))) return;
        VoxelGraphic graphic;
        try {
            graphic = StructureBlocks.capture(source);
        } catch (IllegalStateException unavailable) {
            message(unavailable.getMessage());
            return;
        } catch (IllegalArgumentException limit) {
            message("shapeLimit");
            return;
        }
        if (destination!=null) {
            com.director.ui.voxel.VoxelCreation.createGraphic(model,destination,time,graphic);
            return;
        }
        float start = Math.max(0, Math.min(time, model.getDuration()-.1f));
        var clip = new VoxelClip(graphic.text(),start,Math.min(start+5,model.getDuration()),graphic);
        var track = new TimelineTrack(com.director.i18n.TrackI18n.name(TrackType.VOXEL)+" · "+graphic.text(),TrackType.VOXEL);
        if (!track.addClip(clip)) return;
        var command = new AddTrackCommand(model,track);
        if (TimelineCommandBridge.execute(command)==TimelineCommand.Result.APPLIED) {
            model.setPlaying(false);
            model.setCurrentTime(start);
            model.selectItem(clip,false);
            DirectorServices.get().uiSelection().setSelection(SelectionType.CLIP,clip);
            message("copiedShape");
        }
    }

    private static void message(String key) {
        var client = MinecraftClient.getInstance();
        if (client.inGameHud!=null) client.inGameHud.setOverlayMessage(Text.translatable("gui.director.voxel."+key),false);
    }
}
