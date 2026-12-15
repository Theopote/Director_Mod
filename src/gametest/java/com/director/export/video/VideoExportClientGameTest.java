package com.director.export.video;

import com.director.core.DirectorServices;
import com.director.timeline.model.camera.path.RecordedPathClip;
import com.director.timeline.playback.camera.CameraAccessor;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineViewportState;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.texture.NativeImage;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.util.math.Vec3d;

import java.nio.file.*;
import java.util.concurrent.atomic.AtomicReference;

/** Real client/GPU proof, isolated from the user's saves and excluded from the production jar. */
public final class VideoExportClientGameTest implements FabricClientGameTest {
    private static void require(boolean condition,String message) { if(!condition)throw new AssertionError(message); }
    private static void verifyConfigCommands(ClientGameTestContext context) {
        var server = context.computeOnClient(MinecraftClient::getServer);
        var playerId = context.computeOnClient(client -> client.player.getUuid());
        var check = server.submit(() -> {
            var player = server.getPlayerManager().getPlayer(playerId);
            ServerCommandSource source = null;
            if (player != null) {
                source = player.getCommandSource().withLevel(2);
            }
            var dispatcher = server.getCommandManager().getDispatcher();
            boolean before = com.director.config.DirectorConfig.isDebugMode();
            String toggle = "director debug " + (before ? "disable" : "enable");
            try {
                require(dispatcher.execute(toggle, server.getCommandSource().withEntity(player)) == 0,
                        "Impersonated host changed local config");
                require(dispatcher.execute(toggle, source) == 1, "Host debug command failed");
                require(com.director.config.DirectorConfig.isDebugMode() != before, "Debug flag unchanged");
                require(dispatcher.execute("director config reload", source) == 1, "Reload failed");
                require(com.director.config.DirectorConfig.isDebugMode() != before, "Debug flag not persisted");
                require(dispatcher.execute("director config show", source) == 1, "Show failed");
                require(dispatcher.execute("director debug status", source) == 1, "Status failed");
            } catch (com.mojang.brigadier.exceptions.CommandSyntaxException e) {
                throw new AssertionError(e);
            } finally {
                require(com.director.config.DirectorConfig.setDebugMode(before), "Could not restore test config");
            }
        });
        context.waitFor(client -> check.isDone(), 400);
        check.join();
    }

    private static void verifySkinChanges(com.director.actor.Actor actor, Path image) {
        var id = actor.getActorId();
        var relative = com.director.actor.skin.ActorSkinStorage.importSkin(image, id);
        require(relative != null, "Test skin import failed");
        actor.setSkinFileName(relative);
        require(com.director.actor.skin.ActorSkinTextureManager.getOrLoad(id) != null, "Test skin missing");
        actor.setSkinFileName("skins/missing.png");
        require(com.director.actor.skin.ActorSkinTextureManager.getOrLoad(id) == null, "Stale skin reused");
        actor.setSkinFileName(relative);
        require(com.director.actor.skin.ActorSkinTextureManager.getOrLoad(id) != null, "Skin failed to reload");
        actor.setSkinFileName(null);
        require(com.director.actor.skin.ActorSkinTextureManager.getOrLoad(id) == null, "Removed skin reused");
    }

    @Override public void runTest(ClientGameTestContext context) {
        try(var world=context.worldBuilder().create()) {
            world.getClientWorld().waitForChunksRender();
            verifyConfigCommands(context);
            ContainerEraseAcceptance.run(context);
            context.runOnClient(client -> {
                if (client.player != null) {
                    client.player.setPitch(65);
                }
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
                    verifySkinChanges(actor, root.resolve("transparent/frame_00001.png"));
                    var track=new com.director.timeline.model.TimelineTrack("Overlay cow",com.director.timeline.model.TrackType.ACTOR);
                    track.getOrCreateActorTrackPayload().setActorRef(com.director.actor.ActorRef.of(actor));
                    var spawn=new com.director.timeline.model.entity.EntitySpawnClip("Spawn",0,1);
                    Vec3d position= null;
                    if (client.player != null) {
                        position = client.player.getEyePos().add(client.player.getRotationVec(1).multiply(4));
                    }
                    if (position != null) {
                        spawn.setPosition((float)position.x,(float)position.y-.6f,(float)position.z);
                    }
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
                context.runOnClient(client -> {
                    var model = DirectorServices.get().containerTimeline().getTimelineModel();
                    var track = new com.director.timeline.model.TimelineTrack("Take", com.director.timeline.model.TrackType.CAMERA);
                    var view = CameraAccessor.sampleFromGameCamera(client);
                    require(view != null, "Missing game view");
                    track.addCameraPathClip(new RecordedPathClip("REC", 0, java.util.List.of(
                            new RecordedPathClip.Frame(0, view.position(), view.yaw(), 80, 65),
                            new RecordedPathClip.Frame(.067f, view.position(), view.yaw(), -80, 75))));
                    settings.cameraTrackIndex = (int)model.getTracks().stream()
                            .filter(t -> t.getType() == com.director.timeline.model.TrackType.CAMERA).count();
                    settings.cameraTrackName = track.getName();
                    model.addTrack(track);
                });
                settings.cameraMode = VideoExportSettings.CAMERA_TRACK;
                settings.transparentBackground = false;
                settings.format = VideoExportSettings.FORMAT_PNG_SEQUENCE;
                settings.outputPath = root.resolve("take.png").toString();
                export(context, settings);
                require(Files.mismatch(root.resolve("take/frame_00001.png"), root.resolve("take/frame_00003.png")) != -1,
                        "Recorded camera produced identical ground and sky frames");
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
