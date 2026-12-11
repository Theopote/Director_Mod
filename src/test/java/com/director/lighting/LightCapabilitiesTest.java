package com.director.lighting;

import com.director.timeline.model.*;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.ui.timeline.commands.*;
import com.google.gson.Gson;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class LightCapabilitiesTest {
    private TimelineModel model() {
        var model=new TimelineModel(new TimelineViewportState());
        model.setSuppressPersistenceWrites(true);
        return model;
    }
    private LightTimelineClip schedule(TimelineModel model,PointLight light) {
        model.replacePointLight(light.id(),light);
        var track=new TimelineTrack("Light",TrackType.LIGHT);
        var clip=new LightTimelineClip("Light",0,10,light.id());
        track.addClip(clip);model.addTrack(track);
        return clip;
    }

    @Test void effectsAreDeterministicBoundedAndDoNotConsumeRandomState() {
        UUID id=new UUID(12,34);
        for(var mode:LightEffect.Mode.values()) {
            var effect=new LightEffect(mode,.6f,2,7);
            float expected=effect.multiplier(2.34,id);
            effect.multiplier(50,id);
            assertEquals(expected,effect.multiplier(2.34,id));
            for(int i=-100;i<100;i++) {
                float value=effect.multiplier(i*.13,id);
                assertTrue(value>=.4f-1e-6 && value<=1);
            }
            assertEquals(1,new LightEffect(mode,0,2,7).multiplier(10,id));
        }
        var flicker=new LightEffect(LightEffect.Mode.FLICKER,1,3,12);
        assertEquals(flicker.multiplier(2.01,id),flicker.multiplier(2.09,id));
        assertNotEquals(flicker.multiplier(2.01,id),flicker.multiplier(2.01,new UUID(12,35)));
    }

    @Test void groupAndClipEffectsMultiplyAnimatedBrightnessWithSceneOwnedMembership() {
        var model=model();
        var base=PointLight.create(0,0,0).inGroup("street");
        var clip=schedule(model,base);
        clip.addKeyframe(new LightKeyframe(0,base.inGroup("old").settings(8,8,1,true)));
        var effect=new LightEffect(LightEffect.Mode.BREATH,.5f,1,19);
        clip.setEffect(effect);
        clip.setTurnOn(new LightTurnOn(0,2));
        model.setLightGroup("street",new LightGroup(true,.5f,LightEffect.NONE));
        var sampled=LightTimelineSampler.sample(model,1).getFirst();
        assertEquals(8*.5*.5*effect.multiplier(1,base.id()),sampled.brightness(),1e-5);
        assertEquals("street",sampled.group());
        model.setLightGroup("street",new LightGroup(false,1,LightEffect.NONE));
        assertTrue(LightTimelineSampler.sample(model,1).isEmpty());
    }

    @Test void spotlightRejectsBehindAndOutsideConeAndSoftensItsEdge() {
        var light=PointLight.create(0,0,0).withRig(new LightRig(true,90,.5f,0,null));
        assertTrue(PointLightSampler.level(List.of(light),0,0,4)>0);
        assertEquals(0,PointLightSampler.level(List.of(light),0,0,-4));
        assertEquals(0,PointLightSampler.level(List.of(light),4,0,0));
        double angle=Math.toRadians(35);
        double edge=PointLightSampler.level(List.of(light),4*Math.sin(angle),0,4*Math.cos(angle));
        assertTrue(edge>0 && edge<7.5);
        var rotated=light.area(2,2,90,0);
        assertTrue(PointLightSampler.level(List.of(rotated),4,0,0)>0);
        assertEquals(0,PointLightSampler.level(List.of(rotated),0,0,4));
    }

    @Test void attachmentTransformsLocalOffsetAndDirection() {
        var light=PointLight.create(0,1,2).area(2,2,15,10);
        var resolved=LightAttachments.transform(light,new Vec3d(10,20,30),90,0);
        assertEquals(12,resolved.x(),1e-6);
        assertEquals(21,resolved.y(),1e-6);
        assertEquals(30,resolved.z(),1e-6);
        assertEquals(105,resolved.yaw());
        assertEquals(10,resolved.pitch());
    }

    @Test void moveUndoAndRedoRestoreEffectAndTurnOnAlongWithKeyframes() {
        var model=model();var light=PointLight.create(0,0,0);
        var clip=schedule(model,light);var track=model.findTrackForClip(clip);
        clip.setTurnOn(new LightTurnOn(1,2));
        clip.setEffect(new LightEffect(LightEffect.Mode.PULSE,.5f,2,4));
        clip.addKeyframe(new LightKeyframe(3,light));
        var history=new TimelineCommandHistory();
        history.executeCommand(new MoveClipCommand(model,clip,track,track,0,10,10,20));
        assertEquals(new LightTurnOn(11,12),clip.turnOn());
        history.undo();
        assertEquals(new LightTurnOn(1,2),clip.turnOn());
        assertEquals(LightEffect.Mode.PULSE,clip.effect().mode());
        history.redo();
        assertEquals(new LightTurnOn(11,12),clip.turnOn());
        assertEquals(13,clip.getClipKeyframes().getFirst().getTime());
    }

    @Test void rigsGroupsAndEffectsRoundTripThroughProjectDto() {
        var model=model();
        var light=PointLight.create(0,0,0).inGroup("street")
                .withRig(new LightRig(true,60,.2f,.3f,LightAttachments.CAMERA));
        var clip=schedule(model,light);
        clip.addKeyframe(new LightKeyframe(0,light.settings(8,8,1,true)));
        clip.setEffect(new LightEffect(LightEffect.Mode.FLICKER,.4f,2,53));
        model.setLightGroup("street",new LightGroup(true,.8f,new LightEffect(LightEffect.Mode.BREATH,.2f,1,5)));
        var gson=new Gson();
        var restored=model();
        TimelineModelPersistence.fromDTO(gson.fromJson(gson.toJson(TimelineModelPersistence.toDTO(model,null)),
                TimelineModelPersistence.TimelineDTO.class),restored,null);
        assertEquals(model.getPointLights(),restored.getPointLights());
        assertEquals(model.getLightGroups(),restored.getLightGroups());
        assertEquals(LightTimelineSampler.sample(model,2.3f),LightTimelineSampler.sample(restored,2.3f));
        var plain=gson.fromJson("{\"id\":\""+light.id()+"\",\"x\":0,\"y\":0,\"z\":0,\"brightness\":15,\"range\":8,\"falloff\":1,\"enabled\":true}",PointLight.class);
        assertEquals(LightRig.DEFAULT,plain.rig());
    }
}
