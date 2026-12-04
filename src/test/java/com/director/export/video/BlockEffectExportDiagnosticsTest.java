package com.director.export.video;
import com.director.timeline.model.*;
import com.director.core.animation.effect.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
class BlockEffectExportDiagnosticsTest {
    @Test void liveOnlyBlockParticlesFailExplicitlyWhileMutedAndOutOfRangeClipsPass() {
        var model=new TimelineModel(new TimelineViewportState(),false);
        var track=new TimelineTrack("Blocks",TrackType.CONTAINER);model.addTrack(track);
        var clip=new TimelineClip("Dust",1,2,0);clip.setBoundContainerId(java.util.UUID.randomUUID());track.addClip(clip);
        var effect=new EffectInstance(EffectType.DUST_BURST);effect.setEnabled(true);
        clip.getAnimationConfigForEditing().addEffect(effect);
        assertThrows(IllegalStateException.class,()->ActorEffectExportDiagnostics.requireSupported(model,0,3));
        assertDoesNotThrow(()->ActorEffectExportDiagnostics.requireSupported(model,10,11));
        track.setMuted(true);assertDoesNotThrow(()->ActorEffectExportDiagnostics.requireSupported(model,0,3));
        track.setMuted(false);effect.setEnabled(false);
        assertDoesNotThrow(()->ActorEffectExportDiagnostics.requireSupported(model,0,3));
    }

    @Test void wholeContainerDustIsAlsoDiagnosed() {
        var model=new TimelineModel(new TimelineViewportState(),false);
        var track=new TimelineTrack("Whole",TrackType.CONTAINER);model.addTrack(track);
        var clip=new TimelineClip("Landing",0,2,0);clip.setBoundContainerId(java.util.UUID.randomUUID());track.addClip(clip);
        var config=clip.getAnimationConfigForEditing();
        config.setScope(com.director.core.animation.ClipAnimationConfig.AnimationScope.WHOLE_CONTAINER);
        config.getWholeContainer().setDustEnabled(true);
        assertThrows(IllegalStateException.class,()->ActorEffectExportDiagnostics.requireSupported(model,0,3));
        config.getWholeContainer().setDustEnabled(false);
        assertDoesNotThrow(()->ActorEffectExportDiagnostics.requireSupported(model,0,3));
    }
}
