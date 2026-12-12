package com.director.export.video;

import com.director.core.DirectorServices;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineViewportState;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.texture.NativeImage;
import java.nio.file.*;
import java.util.concurrent.atomic.AtomicReference;

/** Real client/GPU proof, isolated from the user's saves and excluded from the production jar. */
public final class VideoExportClientGameTest implements FabricClientGameTest {
    private static void require(boolean condition,String message) { if(!condition)throw new AssertionError(message); }
    @Override public void runTest(ClientGameTestContext context) {
        try(var world=context.worldBuilder().create()) {
            world.getClientWorld().waitForChunksRender();
            context.runOnClient(client -> {
                client.player.setPitch(65);
                DirectorServices.get().containerTimeline().setTimelineModel(new TimelineModel(new TimelineViewportState(),false));
            });
            context.waitTicks(3);
            Path root=context.computeOnClient(client->client.runDirectory.toPath().resolve("export-acceptance"));
            try { Files.createDirectories(root); } catch(Exception failure) { throw new AssertionError(failure); }
            var settings=new VideoExportSettings();settings.format=VideoExportSettings.FORMAT_PNG_SEQUENCE;
            settings.width=64;settings.height=64;settings.rangeMode=VideoExportSettings.RANGE_CUSTOM;
            settings.customStartTime=0;settings.customEndTime=.1f;settings.fps=30;
            settings.enableAudio=false;settings.waitForScene=true;settings.exportDepth=true;
            settings.outputPath=root.resolve("opaque.png").toString();
            export(context,settings,true);
            try {
                Path frames=root.resolve("opaque");
                require(Files.isRegularFile(frames.resolve("frame_00001.png")),"Cancel lost a completed frame");
                require(!Files.exists(frames.resolve("frame_00003.png")),"Cancel did not stop export");
                settings.resumeSequence=true;export(context,settings);
                require(Files.isRegularFile(frames.resolve("frame_00003.png")),"PNG sequence did not complete");
                require(Files.isRegularFile(frames.resolve("frame_00001.exr")),"Depth channel missing");
                long modified=Files.getLastModifiedTime(frames.resolve("frame_00001.png")).toMillis();
                settings.resumeSequence=true;export(context,settings);
                require(modified==Files.getLastModifiedTime(frames.resolve("frame_00001.png")).toMillis(),"Resume rewrote a valid frame");
                settings.resumeSequence=false;settings.exportDepth=false;settings.transparentBackground=true;
                settings.outputPath=root.resolve("transparent.png").toString();export(context,settings);
                try(var input=Files.newInputStream(root.resolve("transparent/frame_00001.png"));var image=NativeImage.read(input)) {
                    for(int y=0;y<64;y++)for(int x=0;x<64;x++)require(image.getColorArgb(x,y)>>>24==0,"Native scenery leaked into alpha export");
                }
                context.runOnClient(client -> {
                    var actor=com.director.actor.ActorRegistryManager.getInstance().createActor("Overlay cow",com.director.actor.ActorType.COW);
                    var track=new com.director.timeline.model.TimelineTrack("Overlay cow",com.director.timeline.model.TrackType.ACTOR);
                    track.getOrCreateActorTrackPayload().setActorRef(com.director.actor.ActorRef.of(actor));
                    var spawn=new com.director.timeline.model.entity.EntitySpawnClip("Spawn",0,1);
                    var position=client.player.getEyePos().add(client.player.getRotationVec(1).multiply(4));
                    spawn.setPosition((float)position.x,(float)position.y-.6f,(float)position.z);
                    track.getOrCreateActorTrackPayload().addClip(spawn);
                    track.addClip(new com.director.timeline.model.entity.EntityTimelineClip(spawn,0));
                    DirectorServices.get().containerTimeline().getTimelineModel().addTrack(track);
                });
                settings.outputPath=root.resolve("actor.png").toString();export(context,settings);
                try(var input=Files.newInputStream(root.resolve("actor/frame_00001.png"));var image=NativeImage.read(input)) {
                    int visible=0,empty=0;
                    for(int y=0;y<64;y++)for(int x=0;x<64;x++) {
                        int pixel=image.getColorArgb(x,y),alpha=pixel>>>24;
                        if(alpha>0)visible++;else empty++;
                        require(!(alpha>0 && alpha<255 && (pixel&0xFFFFFF)==0),"Ground shadow leaked into overlay");
                    }
                    require(visible>10 && empty>100,"Actor overlay missing foreground or transparent background");
                }
                Path ffmpeg=root.getParent().resolve("../../../run/ffmpeg.exe").normalize();
                if(Files.isRegularFile(ffmpeg)) {
                    context.runOnClient(client->System.setProperty("director.ffmpeg",ffmpeg.toString()));
                    settings.format=VideoExportSettings.FORMAT_WEBM;settings.outputPath=root.resolve("actor.webm").toString();
                    export(context,settings);require(Files.size(root.resolve("actor.webm"))>0,"WebM GPU output is empty");
                }
            } catch(Exception failure) { throw new AssertionError(failure); }
        }
    }
    private static void export(ClientGameTestContext context,VideoExportSettings settings) {
        export(context,settings,false);
    }
    private static void export(ClientGameTestContext context,VideoExportSettings settings,boolean cancelAfterFirst) {
        var outcome=new AtomicReference<String>();
        context.runOnClient(client->VideoExportManager.getInstance().start(settings,new VideoExportManager.ProgressListener() {
            @Override public void onProgress(float progress,String message) {
                if(cancelAfterFirst && progress>0)VideoExportManager.getInstance().requestCancel();
            }
            @Override public void onCanceled(String message) { outcome.set("CANCELED"); }
            @Override public void onCompleted(boolean success,String error) { outcome.set(success?"OK":String.valueOf(error)); }
        }));
        context.waitFor(client->outcome.get()!=null,2400);
        require((cancelAfterFirst?"CANCELED":"OK").equals(outcome.get()),"GPU export failed: "+outcome.get());
    }
}
