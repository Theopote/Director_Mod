package com.director.ui.actor.edit;

import com.director.actor.*;
import com.director.actor.Actor;
import com.director.timeline.model.*;
import com.director.timeline.model.entity.*;
import com.director.ui.timeline.commands.*;
import org.joml.Vector3f;
import org.junit.jupiter.api.*;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class ActorClipPropertyEditSessionTest {
    @Test void clearingEmbeddedReferenceRestoresItsEventsAndIdentityOnUndo() {
        var spawn=new EntitySpawnClip("Spawn",0,10);attach(spawn);spawn.setBoneAnimationId("missing:original");
        var child=spawn.getBoneAnimation();
        child.addEvent(new AnimationEvent(.5f,new com.director.timeline.playback.entity.EntityActionEvent(
                EntityActionClip.ActionType.CAMERA_SHAKE,java.util.Map.of("duration",.5f))));
        var edit=new ActorClipPropertyEditSession(model,spawn);
        ((EntitySpawnClip)edit.draft()).setBoneAnimationId(null);assertTrue(edit.commit());assertNull(spawn.getBoneAnimation());
        assertTrue(history.undo());assertSame(child,spawn.getBoneAnimation());assertEquals(1,child.getEvents().size());
        assertTrue(history.redo());assertNull(spawn.getBoneAnimation());
        assertTrue(history.undo());assertSame(child,spawn.getBoneAnimation());
    }
    @Test void sourceSlipIsUndoableAndUpdatesTheEmbeddedClock() {
        var spawn=new EntitySpawnClip("Spawn",0,10);attach(spawn);spawn.setBoneAnimationId("missing:original");
        var edit=new ActorClipPropertyEditSession(model,spawn);((EntitySpawnClip)edit.draft()).setSourceClock(2,10f);
        assertTrue(edit.commit());assertEquals(2,spawn.getBoneAnimation().getSourceOffset());
        assertTrue(history.undo());assertEquals(0,spawn.getBoneAnimation().getSourceOffset());
        assertTrue(history.redo());assertEquals(2,spawn.getBoneAnimation().getSourceOffset());
    }
    @Test void staticPoseIsRejectedInEitherActionSlot() {
        var spawn = new EntitySpawnClip("Actor", 0, 10);
        attach(spawn);
        var idle = ActorPresetBinding.select("idle", null);
        var rejected = new ActorClipPropertyEditSession(model, spawn);
        ((EntitySpawnClip) rejected.draft()).setSecondaryPreset(idle);
        assertThrows(IllegalArgumentException.class, rejected::commit);
        assertNull(spawn.getSecondaryPreset());

        var primary = new ActorClipPropertyEditSession(model, spawn);
        ((EntitySpawnClip) primary.draft()).setPreset(idle);
        assertThrows(IllegalArgumentException.class, primary::commit);
        assertNull(spawn.getPreset());
    }
    @Test void editingSecondPresetIsUndoableAndKeepsThePrimaryBinding() {
        var spawn = new EntitySpawnClip("Actor", 0, 10);
        var primary = ActorPresetBinding.select("wave", null);
        var fullOverride = new ActorPresetBinding("wave", false, 2f, com.director.actor.rig.skeleton.PoseBlendSettings.DEFAULT);
        spawn.setPreset(primary);
        attach(spawn);
        var rejected = new ActorClipPropertyEditSession(model, spawn);
        ((EntitySpawnClip) rejected.draft()).setSecondaryPreset(fullOverride);
        assertThrows(IllegalArgumentException.class, rejected::commit);
        assertNull(spawn.getSecondaryPreset());

        // Cross-action OVERRIDE on overlapping bones conflicts (A-01); ADDITIVE secondary is allowed.
        var overlapping = new ActorPresetBinding("attack", false, 2f, com.director.actor.rig.skeleton.PoseScope.UPPER.apply(
                com.director.actor.rig.skeleton.PoseBlendSettings.DEFAULT,
                com.director.actor.rig.skeleton.ArticulatedPlayerRig.DEFINITION));
        var blocked = new ActorClipPropertyEditSession(model, spawn);
        ((EntitySpawnClip) blocked.draft()).setSecondaryPreset(overlapping);
        assertThrows(IllegalArgumentException.class, blocked::commit);
        assertNull(spawn.getSecondaryPreset());

        var secondary = new ActorPresetBinding("attack", false, 2f,
                new com.director.actor.rig.skeleton.PoseBlendSettings(
                        com.director.actor.rig.skeleton.PoseLayer.BlendMode.ADDITIVE, .5f,
                        com.director.actor.rig.skeleton.RigPose.ALL_CHANNELS, true, java.util.Set.of()));
        var edit = new ActorClipPropertyEditSession(model, spawn);
        ((EntitySpawnClip) edit.draft()).setSecondaryPreset(secondary);
        assertTrue(edit.commit());
        assertEquals(primary, spawn.getPreset());
        assertEquals(secondary, spawn.getSecondaryPreset());
        assertEquals(1, com.director.ui.actor.pose.ActorAnimationAssetEditing.referenceCount(model, "wave"));
        assertEquals(1, com.director.ui.actor.pose.ActorAnimationAssetEditing.referenceCount(model, "attack"));
        assertTrue(history.undo());
        assertNull(spawn.getSecondaryPreset());
        assertEquals(primary, spawn.getPreset());
        assertTrue(history.redo());
        assertEquals(secondary, spawn.getSecondaryPreset());
    }

    @Test void loadedInvalidPresetsAreClearedAndDoNotBlockEditingTheSpawn() {
        var spawn = new EntitySpawnClip("Actor", 0, 10);
        spawn.setPreset(ActorPresetBinding.select("idle", null));
        spawn.setSecondaryPreset(ActorPresetBinding.select("wave", null));
        var persistence = com.director.timeline.persistence.TimelineModelPersistence.entityClipToDTO(spawn);
        var restored = (EntitySpawnClip) com.director.timeline.persistence.TimelineModelPersistence.entityClipFromDTO(persistence);
        assertNull(restored.getPreset());
        assertEquals(spawn.getSecondaryPreset(), restored.getSecondaryPreset());
        assertFalse(restored.getLoadWarnings().isEmpty());
        attach(restored);
        var edit = new ActorClipPropertyEditSession(model, restored);
        ((EntitySpawnClip) edit.draft()).setPosition(2, 3, 4);
        assertTrue(edit.commit());
        assertEquals(new Vector3f(2, 3, 4), restored.getPosition());

        spawn.setPreset(spawn.getSecondaryPreset());
        var duplicate = (EntitySpawnClip) com.director.timeline.persistence.TimelineModelPersistence.entityClipFromDTO(
                com.director.timeline.persistence.TimelineModelPersistence.entityClipToDTO(spawn));
        assertEquals(spawn.getPreset(), duplicate.getPreset());
        // D.1-C: conflicting secondary is downgraded to ADDITIVE (kept), not deleted.
        assertNotNull(duplicate.getSecondaryPreset());
        assertEquals(com.director.actor.rig.skeleton.PoseLayer.BlendMode.ADDITIVE,
                duplicate.getSecondaryPreset().blend().mode());
        assertEquals(spawn.getPreset().animationId(), duplicate.getSecondaryPreset().animationId());
        assertTrue(duplicate.getLoadWarnings().stream().anyMatch(w -> w.contains("降级") || w.contains("叠加")));
    }
    @Test void changedAnimationReferenceMustExistButLegacyMissingReferenceCanBeInspectedAndRestored() {
        var clip=new EntityAnimationClip("Animation",0,10);clip.setAnimationId("missing:old");attach(clip);
        var edit=new ActorClipPropertyEditSession(model,clip);((EntityAnimationClip)edit.draft()).setAnimationId("missing:new");
        assertThrows(IllegalArgumentException.class,edit::commit);assertEquals("missing:old",clip.getAnimationId());
        var speed=new ActorClipPropertyEditSession(model,clip);((EntityAnimationClip)speed.draft()).setSpeed(2);assertTrue(speed.commit());
        assertEquals(2,clip.getSpeed());assertTrue(history.undo());assertEquals(1,clip.getSpeed());
    }
    @Test void readOnlyDetachedSnapshotCannotModifySource() {
        var source=transform();track.setLocked(true);model.setPlaying(true);
        var copy=(EntityTransformClip)ActorClipPropertyEditSession.detached(source);
        assertEquals(source.getFromPos(),copy.getFromPos());copy.setFromPos(99,0,0);
        assertEquals(1,source.getFromPos().x);assertEquals(0,history.getUndoSize());
    }
    TimelineModel model; TimelineTrack track; TimelineCommandHistory history;
    @BeforeEach void setup() {
        ActorRegistryManager.setRegistry(null); ActorRegistryManager.setRegistry(new ActorRegistry());
        var actor = new Actor("Player", ActorType.PLAYER); ActorRegistryManager.getInstance().registerActor(actor);
        model = new TimelineModel(new TimelineViewportState()); model.setCurrentTime(5);
        track = new TimelineTrack("Actor", TrackType.ACTOR); var payload = new ActorTrack();
        payload.setActorRef(new ActorRef(actor.getActorId())); track.setActorTrackPayload(payload); model.addTrack(track);
        history = new TimelineCommandHistory(); TimelineCommandBridge.bind(history);
    }
    @AfterEach void cleanup() { TimelineCommandBridge.bind(null); ActorRegistryManager.setRegistry(null); }
    void attach(EntityClip clip) { track.getActorTrackPayload().addClip(clip); track.addClip(new EntityTimelineClip(clip, 0)); }
    EntityTransformClip transform() {
        var clip = new EntityTransformClip("Earlier", 0, 1); clip.setFromPos(1,2,3); clip.setToPos(4,5,6);
        clip.setPathId("legacy"); clip.setFollowPath(true); attach(clip); return clip;
    }
    EntityLookAtClip look() { var clip = new EntityLookAtClip("Look", 0,1); attach(clip); return clip; }
    @Test void selectedOwnedLookCanBeEditedAwayFromThePlayheadAndUndone() {
        var spawn = new EntitySpawnClip("Actor", 0, 10);
        var selected = new EntityLookAtClip("Earlier look", 0, 1);
        var active = new EntityLookAtClip("Current look", 4, 6);
        spawn.addLookTarget(selected);
        spawn.addLookTarget(active);
        attach(spawn);

        var edit = new ActorClipPropertyEditSession(model, selected, spawn);
        var draft = (EntityLookAtClip) edit.draft();
        draft.setMode(EntityLookAtClip.TargetMode.WORLD_POINT);
        draft.setWorldPoint(1, 2, 3);
        assertTrue(edit.commit());
        assertEquals(new Vector3f(1, 2, 3), selected.getWorldPoint());
        assertEquals(EntityLookAtClip.TargetMode.CAMERA, active.getMode());
        assertEquals(1, track.getClips().size());
        assertTrue(history.undo());
        assertEquals(EntityLookAtClip.TargetMode.CAMERA, selected.getMode());
        assertTrue(history.redo());
        assertEquals(EntityLookAtClip.TargetMode.WORLD_POINT, selected.getMode());
    }
    @Test void spawnPresetAndManualAssetsCountAsPersistentReferences() {
        var spawn=new EntitySpawnClip("Actor",0,10);spawn.setBoneAnimationId("test:manual");
        spawn.setPreset(new ActorPresetBinding("test:preset",false,1,com.director.actor.rig.skeleton.PoseBlendSettings.DEFAULT));
        spawn.setMuted(true);attach(spawn);track.setMuted(true);
        assertEquals(1,com.director.ui.actor.pose.ActorAnimationAssetEditing.referenceCount(model,"test:preset"));
        assertEquals(1,com.director.ui.actor.pose.ActorAnimationAssetEditing.referenceCount(model,"test:manual"));
        spawn.setPreset(null);
        assertEquals(0,com.director.ui.actor.pose.ActorAnimationAssetEditing.referenceCount(model,"test:preset"));
        assertEquals(1,com.director.ui.actor.pose.ActorAnimationAssetEditing.referenceCount(model,"test:manual"));
    }

    @Test void spawnPresetBindClearUndoKeepsManualKeysAndSingleWrapper() {
        var spawn=new EntitySpawnClip("Actor",0,10);spawn.setBoneAnimationId("test:manual");
        var key=new EntityClipKeyframe(2);spawn.addKeyframe(key);attach(spawn);var wrapper=spawn.getTimelineClip();
        var binding=new ActorPresetBinding("wave",true,1.5f,com.director.actor.rig.skeleton.PoseBlendSettings.DEFAULT);
        var edit=new ActorClipPropertyEditSession(model,spawn);
        ((EntitySpawnClip)edit.draft()).setPreset(binding);assertNull(spawn.getPreset());assertTrue(edit.commit());
        assertEquals(binding,spawn.getPreset());assertEquals(1,track.getClips().size());
        assertEquals("test:manual",spawn.getBoneAnimationId());assertSame(key,spawn.getKeyframes().getFirst());
        assertTrue(history.undo());assertNull(spawn.getPreset());assertTrue(history.redo());assertEquals(binding,spawn.getPreset());
        edit=new ActorClipPropertyEditSession(model,spawn);((EntitySpawnClip)edit.draft()).setPreset(null);
        assertTrue(edit.commit());assertNull(spawn.getPreset());assertTrue(history.undo());assertEquals(binding,spawn.getPreset());
        assertSame(wrapper,spawn.getTimelineClip());assertSame(key,spawn.getKeyframes().getFirst());
    }
    @Test void missingPresetRejectsAtomicallyButExistingBrokenBindingCanBeCleared() {
        var spawn=new EntitySpawnClip("Actor",0,10);attach(spawn);
        var invalid=new ActorPresetBinding("test:missing-preset",false,1,com.director.actor.rig.skeleton.PoseBlendSettings.DEFAULT);
        var edit=new ActorClipPropertyEditSession(model,spawn);((EntitySpawnClip)edit.draft()).setPreset(invalid);
        assertThrows(IllegalArgumentException.class,edit::commit);assertNull(spawn.getPreset());
        spawn.setPreset(invalid);edit=new ActorClipPropertyEditSession(model,spawn);((EntitySpawnClip)edit.draft()).setPreset(null);
        assertTrue(edit.commit());assertNull(spawn.getPreset());assertTrue(history.undo());assertEquals(invalid,spawn.getPreset());
    }

    @Test void editsExplicitInactiveClipInsteadOfActiveClipAtPlayhead() {
        var source = transform(); var active = new EntityTransformClip("Active", 4,6); attach(active);
        var edit = new ActorClipPropertyEditSession(model, source);
        ((EntityTransformClip) edit.draft()).setToPos(10,20,30); assertTrue(edit.commit());
        assertEquals(new Vector3f(10,20,30), source.getToPos()); assertEquals(new Vector3f(), active.getToPos());
        assertEquals(1, history.getUndoSize()); history.undo(); assertEquals(new Vector3f(4,5,6), source.getToPos());
    }
    @Test void manyDraftUpdatesCommitOnceAndUndoRetainsWrapperAndMetadata() {
        var source = transform(); var wrapper = source.getTimelineClip(); var edit = new ActorClipPropertyEditSession(model, source);
        var draft = (EntityTransformClip) edit.draft();
        for (int i=0; i<100; i++) draft.setFromPos(i,2,3);
        assertEquals(1, source.getFromPos().x); assertEquals(0, history.getUndoSize());
        assertTrue(edit.commit()); assertEquals(1, history.getUndoSize());
        history.undo(); assertEquals(1, source.getFromPos().x); history.redo(); assertEquals(99, source.getFromPos().x);
        assertSame(wrapper, source.getTimelineClip()); assertEquals("legacy", source.getPathId()); assertTrue(source.isFollowPath());
        assertEquals(0, source.getStartTime()); assertEquals(1, source.getEndTime());
    }
    @Test void noOpCancelAndReturningToOriginalDoNotCreateHistory() {
        var source = transform(); assertTrue(new ActorClipPropertyEditSession(model, source).commit());
        var edit = new ActorClipPropertyEditSession(model, source); ((EntityTransformClip)edit.draft()).setFromPos(8, 8, 8);
        edit.cancel(); assertFalse(edit.commit());
        edit = new ActorClipPropertyEditSession(model, source); ((EntityTransformClip)edit.draft()).setFromPos(1,2,3);
        assertTrue(edit.commit()); assertEquals(0, history.getUndoSize());
    }
    @Test void invalidCoordinatesScaleAndEmptyEntityTargetRejectAtomically() {
        var source = transform(); var edit = new ActorClipPropertyEditSession(model, source);
        ((EntityTransformClip)edit.draft()).setToPos(Float.NaN,0,0); assertThrows(IllegalArgumentException.class, edit::commit);
        edit = new ActorClipPropertyEditSession(model, source); ((EntityTransformClip)edit.draft()).setToScale(0,1,1);
        assertThrows(IllegalArgumentException.class, edit::commit); assertEquals(new Vector3f(4,5,6), source.getToPos());
        var look = look(); edit = new ActorClipPropertyEditSession(model, look);
        ((EntityLookAtClip)edit.draft()).setMode(EntityLookAtClip.TargetMode.ENTITY_UUID);
        assertThrows(IllegalArgumentException.class, edit::commit); assertEquals(EntityLookAtClip.TargetMode.CAMERA, look.getMode());
        assertEquals(0, history.getUndoSize());
    }
    @Test void keyedTransformRejectsEndpointEditsWithoutTouchingKeys() {
        var source = transform(); var key = new EntityClipKeyframe(.5f); key.setDisplayName("Keep"); source.addKeyframe(key);
        var edit = new ActorClipPropertyEditSession(model, source); ((EntityTransformClip)edit.draft()).setToPos(8,0,0);
        assertThrows(IllegalArgumentException.class, edit::commit); assertSame(key, source.getKeyframes().getFirst());
        assertEquals("Keep", key.getDisplayName()); assertEquals(0, history.getUndoSize());
    }
    @Test void strengthPreservesEntityTargetAndExistingKeyIdentity() {
        var source = look(); var target = UUID.randomUUID(); source.setMode(EntityLookAtClip.TargetMode.ENTITY_UUID);
        source.setTargetEntityUuid(target); var key = new EntityClipKeyframe(.5f); source.addKeyframe(key);
        var edit = new ActorClipPropertyEditSession(model, source); ((EntityLookAtClip)edit.draft()).setStrength(.3f);
        assertTrue(edit.commit()); history.undo(); assertEquals(1, source.getStrength()); history.redo();
        assertEquals(.3f, source.getStrength()); assertEquals(target, source.getTargetEntityUuid());
        assertEquals(EntityLookAtClip.TargetMode.ENTITY_UUID, source.getMode()); assertSame(key, source.getKeyframes().getFirst());
    }
    @Test void assigningEntityTargetIsOneAtomicUndo() {
        var source = look(); var edit = new ActorClipPropertyEditSession(model, source); var draft = (EntityLookAtClip)edit.draft();
        var target = UUID.randomUUID(); draft.setMode(EntityLookAtClip.TargetMode.ENTITY_UUID); draft.setTargetEntityUuid(target);
        assertTrue(edit.commit()); assertEquals(target, source.getTargetEntityUuid());
        history.undo(); assertNull(source.getTargetEntityUuid()); assertEquals(EntityLookAtClip.TargetMode.CAMERA, source.getMode());
        history.redo(); assertEquals(target, source.getTargetEntityUuid()); assertEquals(1, history.getUndoSize());
    }
    @Test void playheadLockPlaybackMuteAndActorRebindInvalidatePendingEdits() {
        var source = transform(); var edit = new ActorClipPropertyEditSession(model, source);
        model.setCurrentTime(6); assertFalse(edit.commit()); model.setCurrentTime(5);
        edit = new ActorClipPropertyEditSession(model, source); track.setLocked(true); assertFalse(edit.commit()); track.setLocked(false);
        edit = new ActorClipPropertyEditSession(model, source); model.setPlaying(true); assertFalse(edit.commit()); model.setPlaying(false);
        edit = new ActorClipPropertyEditSession(model, source); source.setMuted(true); assertFalse(edit.commit()); source.setMuted(false);
        edit = new ActorClipPropertyEditSession(model, source); track.getActorTrackPayload().setActorRef(new ActorRef(UUID.randomUUID()));
        assertFalse(edit.commit()); assertEquals(0, history.getUndoSize());
    }
    @Test void sourceCommonAndKeyMetadataChangesInvalidateDraft() {
        var source = look(); var key = new EntityClipKeyframe(.5f); source.addKeyframe(key);
        var edit = new ActorClipPropertyEditSession(model, source); key.setActionSpeed(1.5f); assertFalse(edit.commit());
        edit = new ActorClipPropertyEditSession(model, source); source.setWeight(.5f); assertFalse(edit.commit());
        edit = new ActorClipPropertyEditSession(model, source); source.setName("Renamed"); assertFalse(edit.commit());
        assertEquals(0, history.getUndoSize());
    }
    @Test void removalPayloadAndWrapperReplacementInvalidateBinding() {
        var source = transform(); var edit = new ActorClipPropertyEditSession(model, source);
        track.removeClip(source.getTimelineClip()); assertFalse(edit.commit());
        source = transform(); edit = new ActorClipPropertyEditSession(model, source);
        new EntityTimelineClip(source, 0); assertFalse(edit.commit());
        source = transform(); edit = new ActorClipPropertyEditSession(model, source);
        track.setActorTrackPayload(new ActorTrack()); assertFalse(edit.commit());
    }
    @Test void undoAndRedoCheckSourceAndKeepHistoryOnFailure() {
        var source = transform(); var edit = new ActorClipPropertyEditSession(model, source);
        ((EntityTransformClip)edit.draft()).setToPos(10,20,30); assertTrue(edit.commit());
        source.setToPos(99,20,30); assertThrows(IllegalArgumentException.class, history::undo); assertEquals(1, history.getUndoSize());
        source.setToPos(10,20,30); model.setCurrentTime(8); history.undo();
        track.setLocked(true); assertThrows(IllegalArgumentException.class, history::redo); assertEquals(1, history.getRedoSize());
        track.setLocked(false); history.redo(); assertEquals(10, source.getToPos().x);
    }
    @Test void selectionAwayAndBackCannotReviveOldDraft() {
        var source=transform(); model.setSelectedClip(source.getTimelineClip());
        var edit=new ActorClipPropertyEditSession(model,source); ((EntityTransformClip)edit.draft()).setToPos(9,0,0);
        model.clearSelection(); model.setSelectedClip(source.getTimelineClip());
        assertFalse(edit.commit()); assertEquals(4,source.getToPos().x); assertEquals(0,history.getUndoSize());
    }
    @Test void playbackAndPlayheadRoundTripsInvalidateGesture() {
        var source=transform(); var edit=new ActorClipPropertyEditSession(model,source);
        model.setPlaying(true); model.setPlaying(false); assertFalse(edit.commit());
        edit=new ActorClipPropertyEditSession(model,source); model.setCurrentTime(6); model.setCurrentTime(5);
        assertFalse(edit.commit()); assertEquals(0,history.getUndoSize());
    }
    @Test void redundantSelectionAndTimeUpdatesDoNotCancelAndUndoSurvivesSelectionChange() {
        var source=transform(); model.setSelectedClip(source.getTimelineClip());
        var edit=new ActorClipPropertyEditSession(model,source); ((EntityTransformClip)edit.draft()).setToPos(9,0,0);
        model.setSelectedClip(source.getTimelineClip()); model.setCurrentTime(5); model.setPlaying(false);
        assertTrue(edit.commit()); model.clearSelection(); history.undo(); assertEquals(4,source.getToPos().x);
        history.redo(); assertEquals(9,source.getToPos().x);
    }
    @Test void spawnBlendGestureUndoesWithoutCreatingClipsOrLosingAnimationBinding() {
        var source=new EntitySpawnClip("Spawn",0,10);source.setBoneAnimationId("project:test");attach(source);
        var edit=new ActorClipPropertyEditSession(model,source);
        var settings=new com.director.actor.rig.skeleton.PoseBlendSettings(
                com.director.actor.rig.skeleton.PoseLayer.BlendMode.ADDITIVE,.4f,2,false,java.util.Set.of("head"));
        ((EntitySpawnClip)edit.draft()).setBlendSettings(settings);
        assertTrue(edit.commit());assertEquals(settings,source.getBlendSettings());assertEquals(1,history.getUndoSize());
        history.undo();assertEquals(com.director.actor.rig.skeleton.PoseBlendSettings.DEFAULT,source.getBlendSettings());
        history.redo();assertEquals(settings,source.getBlendSettings());assertEquals("project:test",source.getBoneAnimationId());
        assertEquals(1,track.getClips().size());assertEquals(1,track.getActorTrackPayload().getClips().size());
    }
    @Test void explicitAnimationEditsAreUndoableAndRetainEvents() {
        var source=new EntityAnimationClip("Animation",0,10);attach(source);
        var event=new AnimationEvent(.2f,new com.director.timeline.playback.entity.EntityActionEvent(EntityActionClip.ActionType.ATTACK,java.util.Map.of()));source.addEvent(event);
        var edit=new ActorClipPropertyEditSession(model,source);var draft=(EntityAnimationClip)edit.draft();
        draft.setBlendSettings(new com.director.actor.rig.skeleton.PoseBlendSettings(
                com.director.actor.rig.skeleton.PoseLayer.BlendMode.OVERRIDE,.5f,2,true,java.util.Set.of()));
        draft.setSpeed(2);assertTrue(edit.commit());assertEquals(2,source.getSpeed());
        history.undo();assertEquals(1,source.getSpeed());history.redo();assertEquals(.5f,source.getBlendSettings().weight());
        assertSame(event,source.getEvents().getFirst());
    }
    @Test void changingOwnedAnimationInvalidatesPendingSpawnBlendGesture() {
        var source=new EntitySpawnClip("Spawn",0,10);source.setBoneAnimationId("project:first");attach(source);
        var edit=new ActorClipPropertyEditSession(model,source);source.setBoneAnimationId("project:other");
        assertFalse(edit.commit());assertEquals("project:other",source.getBoneAnimationId());assertEquals(0,history.getUndoSize());
    }
    @Test void fadeSettingsCommitOnceAndUndoRedoWithoutChangingKeysOrClipCount() {
        var source=new EntitySpawnClip("Spawn",0,10);source.setBoneAnimationId("project:test");attach(source);
        var key=new EntityClipKeyframe(.5f);source.addKeyframe(key);
        var edit=new ActorClipPropertyEditSession(model,source);
        var settings=new com.director.actor.rig.skeleton.PoseBlendSettings(
                com.director.actor.rig.skeleton.PoseLayer.BlendMode.ADDITIVE,.4f,2,false,java.util.Set.of("head"),.2f,.4f);
        ((EntitySpawnClip)edit.draft()).setBlendSettings(settings);
        assertEquals(0,source.getBlendSettings().fadeIn());
        assertTrue(edit.commit());assertEquals(settings,source.getBlendSettings());assertEquals(1,history.getUndoSize());
        history.undo();assertEquals(0,source.getBlendSettings().fadeIn());assertEquals(0,source.getBlendSettings().fadeOut());
        history.redo();assertEquals(settings,source.getBlendSettings());
        assertSame(key,source.getKeyframes().getFirst());assertEquals("project:test",source.getBoneAnimationId());
        assertEquals(1,track.getClips().size());
        var animation=new EntityAnimationClip("Animation",0,10);attach(animation);
        edit=new ActorClipPropertyEditSession(model,animation);((EntityAnimationClip)edit.draft()).setBlendSettings(settings);
        assertTrue(edit.commit());assertEquals(settings,animation.getBlendSettings());
        history.undo();assertEquals(0,animation.getBlendSettings().fadeIn());
        history.redo();assertEquals(settings,animation.getBlendSettings());
    }

    /** N-2: many live publishes still produce a single undo entry on commit. */
    @Test void manyLivePublishesCommitAsOneUndo() {
        var source = look();
        source.setStrength(0.25f);
        float original = source.getStrength();
        var edit = new ActorClipPropertyEditSession(model, source);
        for (int i = 1; i <= 60; i++) {
            float value = i / 100f;
            ((EntityLookAtClip) edit.draft()).setStrength(value);
            edit.publishLive();
            assertEquals(value, source.getStrength(), 1e-5f);
        }
        assertEquals(0, history.getUndoSize());
        assertTrue(edit.commit());
        assertEquals(1, history.getUndoSize());
        assertEquals(0.6f, source.getStrength(), 1e-5f);
        assertTrue(history.undo());
        assertEquals(original, source.getStrength(), 1e-5f);
    }
}
