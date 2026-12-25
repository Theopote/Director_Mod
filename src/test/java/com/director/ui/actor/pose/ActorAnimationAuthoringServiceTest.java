package com.director.ui.actor.pose;

import com.director.actor.*;
import com.director.actor.Actor;
import com.director.actor.animation.asset.*;
import com.director.actor.rig.skeleton.*;
import com.director.timeline.model.*;
import com.director.timeline.model.entity.*;
import com.director.ui.timeline.commands.*;
import org.joml.*;
import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static com.director.ui.actor.pose.ActorAnimationAuthoringService.Channel.*;

class ActorAnimationAuthoringServiceTest {
    private TimelineModel model;

    @Test void numericMoveUsesTheRequestedTimeForApproximateSelections() {
        var channel = asset.getOrCreateBoneTrack("root").translation();
        channel.put(1f, new Vector3f(1), InterpolationMode.LINEAR);
        assertTrue(ActorAnimationAuthoringService.moveTime(context,
                List.of(key("root", TRANSLATION, 1.000005f)), 2f));
        assertEquals(2f, channel.keyframes().getFirst().time());
        assertTrue(history.undo());
        assertEquals(1f, channel.keyframes().getFirst().time());
    }

    @Test void repeatedApproximateSelectionsNeverDeleteANeighbor() {
        var channel = asset.getOrCreateBoneTrack("root").translation();
        channel.put(0, new Vector3f(1), InterpolationMode.LINEAR);
        channel.put(.000015f, new Vector3f(2), InterpolationMode.LINEAR);
        var before = channel.keyframes();
        assertTrue(ActorAnimationAuthoringService.delete(context, List.of(
                key("root", TRANSLATION, 0), key("root", TRANSLATION, .000006f))));
        assertEquals(List.of(before.getLast()), channel.keyframes());
        assertTrue(history.undo());
        assertEquals(before, channel.keyframes());
    }

    @Test void movingASelectionCannotOverwriteAnUnselectedNeighborWithinTolerance() {
        var channel = asset.getOrCreateBoneTrack("root").translation();
        var ease = new BezierEase(.2f, -.1f, .7f, 1.2f);
        channel.put(0, new Vector3f(1), InterpolationMode.BEZIER, ease);
        channel.put(.000030f, new Vector3f(2), InterpolationMode.LINEAR);
        channel.put(.000045f, new Vector3f(3), InterpolationMode.LINEAR);
        var before = channel.keyframes();
        var selection = List.of(key("root", TRANSLATION, 0), key("root", TRANSLATION, .000030f));
        assertFalse(ActorAnimationAuthoringService.move(context, selection, .000039f));
        assertEquals(before, channel.keyframes());
        assertTrue(ActorAnimationAuthoringService.move(context, selection, .000030f));
        var moved = channel.keyframes();
        assertEquals(3, moved.size());
        assertEquals(ease, moved.getFirst().ease());
        assertTrue(history.undo());
        assertEquals(before, channel.keyframes());
        assertTrue(history.redo());
        assertEquals(moved, channel.keyframes());
    }

    @Test void bezierHandlesSurviveMoveClipboardAndUndo() {
        var channel = asset.getOrCreateBoneTrack("head").rotation();
        channel.put(1, new Quaternionf(), InterpolationMode.BEZIER);
        var source = key("head", ROTATION, 1);
        var ease = new BezierEase(.2f, 0f, .4f, .8f);
        assertTrue(ActorAnimationAuthoringService.setBezierEase(context, source, ease));
        assertTrue(history.undo());
        assertEquals(BezierEase.DEFAULT, channel.findAt(1).orElseThrow().ease());
        assertTrue(history.redo());
        assertTrue(ActorAnimationAuthoringService.move(context, List.of(source), .5f));
        assertEquals(ease, channel.findAt(1.5f).orElseThrow().ease());
        var clipboard = new ActorKeyframeClipboard();
        assertTrue(clipboard.copy(asset, List.of(key("head", ROTATION, 1.5f))));
        assertTrue(ActorAnimationAuthoringService.paste(context, clipboard.at(asset, 2f, 5f)));
        assertEquals(ease, channel.findAt(2f).orElseThrow().ease());
    }

    @Test void handleDragKeepsTheOtherHandleAndClampsOnlyTime() {
        var ease = new BezierEase(.25f, .25f, .75f, .75f);
        assertEquals(ease, ActorBezierHandleEditor.offsetHandle(ease, true, 0f, 0f));
        var first = ActorBezierHandleEditor.offsetHandle(ease, true, -.5f, 1f);
        assertEquals(new BezierEase(0f, 1.25f, .75f, .75f), first);
        var second = ActorBezierHandleEditor.offsetHandle(ease, false, .5f, -.5f);
        assertEquals(new BezierEase(.25f, .25f, 1f, .25f), second);
    }
    private TimelineTrack track;
    private Actor actor;
    private EntityAnimationClip clip;
    private AnimationAsset asset;
    private TimelineCommandHistory history;
    private ActorAnimationEditContext context;
    @BeforeEach void setup() {
        ActorRegistryManager.setRegistry(null); ActorRegistryManager.setRegistry(new ActorRegistry());
        actor = new Actor("Player", ActorType.PLAYER); ActorRegistryManager.getInstance().registerActor(actor);
        model = new TimelineModel(new TimelineViewportState()); model.setCurrentTime(1);
        track = new TimelineTrack("Player", TrackType.ACTOR);
        ActorTrack payload = new ActorTrack(); payload.setActorRef(new ActorRef(actor.getActorId()));
        track.setActorTrackPayload(payload); model.addTrack(track);
        asset = new AnimationAsset("test:authoring", "Animation", ArticulatedPlayerRig.DEFINITION, 5, AnimationLoopMode.ONCE);
        AnimationAssetLibrary.getInstance().register(asset);
        clip = new EntityAnimationClip("Animation", 0, 15); clip.setAnimationId(asset.id());
        payload.addClip(clip); track.addClip(new EntityTimelineClip(clip, payload.getColorRgba()));
        history = new TimelineCommandHistory(); TimelineCommandBridge.bind(history);
        context = ActorAnimationEditContext.resolve(model, actor.getActorId());
        assertNotNull(context); assertTrue(context.isCurrent());
    }
    @AfterEach void cleanup() {
        TimelineCommandBridge.bind(null); ActorRegistryManager.setRegistry(null);
        AnimationAssetLibrary.getInstance().remove("test:authoring");
    }
    private ActorAnimationAuthoringService.Key key(String bone, ActorAnimationAuthoringService.Channel channel, float time) {
        return new ActorAnimationAuthoringService.Key(bone, channel, time);
    }
    private ActorAnimationAuthoringService.Paste paste(String bone, ActorAnimationAuthoringService.Channel channel, float time, Object value) {
        return new ActorAnimationAuthoringService.Paste(bone, channel, time, value, InterpolationMode.LINEAR);
    }
    private List<ActorAnimationAuthoringService.Key> seedMixed() {
        asset.getOrCreateBoneTrack("root").translation().put(1, new Vector3f(1,2,3), InterpolationMode.STEP);
        asset.getOrCreateBoneTrack("head").rotation().put(1, new Quaternionf().rotateX(.3f), InterpolationMode.SMOOTH);
        asset.getOrCreateBoneTrack("head").scale().put(1, new Vector3f(2), InterpolationMode.LINEAR);
        return List.of(key("root", TRANSLATION, 1), key("head", ROTATION, 1), key("head", SCALE, 1));
    }
    @Test void selectedKeyValueEditPreservesTimeInterpolationAndOtherChannels() {
        var keys=seedMixed();var head=asset.findBoneTrack("head").orElseThrow();
        assertTrue(ActorAnimationAuthoringService.setValue(context,keys.get(1),new Quaternionf().rotateY(.7f)));
        assertEquals(InterpolationMode.SMOOTH,head.rotation().findAt(1).orElseThrow().interpolation());
        assertEquals(new Vector3f(2),head.scale().findAt(1).orElseThrow().value());
        assertTrue(history.undo());assertTrue(head.rotation().findAt(1).orElseThrow().value().equals(new Quaternionf().rotateX(.3f),1e-5f));
        assertTrue(history.redo());assertFalse(ActorAnimationAuthoringService.setValue(context,keys.get(1),new Vector3f(2)));
    }
    @Test void mixedMoveUsesOneUndoAndPreservesValuesAndInterpolation() {
        var keys = seedMixed(); var head = asset.findBoneTrack("head").orElseThrow();
        assertTrue(ActorAnimationAuthoringService.move(context, keys, .5f));
        assertTrue(head.rotation().findAt(1).isEmpty()); assertTrue(head.scale().findAt(1.5f).isPresent());
        assertEquals(InterpolationMode.STEP, asset.findBoneTrack("root").orElseThrow().translation().findAt(1.5f).orElseThrow().interpolation());
        assertTrue(history.undo()); assertFalse(history.undo());
        assertEquals(new Vector3f(2), head.scale().findAt(1).orElseThrow().value());
        assertTrue(history.redo()); assertSame(head, asset.findBoneTrack("head").orElseThrow());
    }
    @Test void collisionInOneChannelRejectsTheWholeMixedMove() {
        var keys = seedMixed(); asset.getOrCreateBoneTrack("head").scale().put(2, new Vector3f(3), InterpolationMode.LINEAR);
        assertFalse(ActorAnimationAuthoringService.move(context, keys, 1));
        assertTrue(asset.findBoneTrack("root").orElseThrow().translation().findAt(1).isPresent());
        assertTrue(asset.findBoneTrack("head").orElseThrow().rotation().findAt(1).isPresent());
        assertFalse(history.undo());
    }
    @Test void mixedDeleteRestoresEveryChannelWithOneUndo() {
        var keys = seedMixed(); assertTrue(ActorAnimationAuthoringService.delete(context, keys));
        assertTrue(asset.findBoneTrack("root").orElseThrow().isEmpty());
        assertTrue(asset.findBoneTrack("head").orElseThrow().isEmpty());
        assertTrue(history.undo()); assertFalse(history.undo());
        assertTrue(asset.findBoneTrack("head").orElseThrow().scale().findAt(1).isPresent());
        assertTrue(history.redo()); assertTrue(asset.findBoneTrack("head").orElseThrow().isEmpty());
    }
    @Test void mixedPasteCreatesTracksOnlyOnCommitAndUndoRemovesThem() {
        var pasted = List.of(paste("root", TRANSLATION, 2, new Vector3f(1)),
                paste("head", ROTATION, 2, new Quaternionf()), paste("head", SCALE, 2, new Vector3f(2)));
        assertTrue(ActorAnimationAuthoringService.paste(context, pasted)); assertEquals(2, asset.boneTracks().size());
        assertTrue(history.undo()); assertTrue(asset.boneTracks().isEmpty()); assertFalse(history.undo());
        assertTrue(history.redo()); assertEquals(2, asset.boneTracks().size());
        assertTrue(asset.findBoneTrack("head").orElseThrow().scale().findAt(2).isPresent());
    }
    @Test void failedPasteLeavesNoTracksOrUndoEntry() {
        var valid = paste("head", ROTATION, 2, new Quaternionf());
        assertFalse(ActorAnimationAuthoringService.paste(context, List.of(valid, paste("missing", SCALE, 2, new Vector3f(1)))));
        assertTrue(asset.boneTracks().isEmpty()); assertFalse(history.undo());
        assertFalse(ActorAnimationAuthoringService.paste(context, List.of(valid, paste("root", TRANSLATION, 7, new Vector3f()))));
        assertTrue(asset.boneTracks().isEmpty());
        assertFalse(ActorAnimationAuthoringService.paste(context, List.of(valid, paste("body", SCALE, 2, new Vector3f(0)))));
        assertFalse(ActorAnimationAuthoringService.paste(context, List.of(valid, paste("body", SCALE, 2, new Vector3f(Float.NaN)))));
        assertTrue(asset.boneTracks().isEmpty());
    }
    @Test void approximateDuplicatePasteTargetsAreRejectedBeforeMutation() {
        assertFalse(ActorAnimationAuthoringService.paste(context, List.of(
                paste("head", ROTATION, 2, new Quaternionf()), paste("head", ROTATION, 2.000001f, new Quaternionf()))));
        assertTrue(asset.boneTracks().isEmpty()); assertFalse(history.undo());
    }
    @Test void selectedKeysCanMoveThroughEachOthersOriginalTimes() {
        var head = asset.getOrCreateBoneTrack("head");
        head.rotation().put(1, new Quaternionf().rotateX(.1f), InterpolationMode.STEP);
        head.rotation().put(2, new Quaternionf().rotateY(.2f), InterpolationMode.LINEAR);
        assertTrue(ActorAnimationAuthoringService.move(context, List.of(key("head", ROTATION, 1), key("head", ROTATION, 2)), 1));
        assertEquals(InterpolationMode.STEP, head.rotation().findAt(2).orElseThrow().interpolation());
        assertEquals(InterpolationMode.LINEAR, head.rotation().findAt(3).orElseThrow().interpolation());
        assertTrue(history.undo()); assertTrue(head.rotation().findAt(1).isPresent()); assertTrue(head.rotation().findAt(3).isEmpty());
    }
    @Test void locksPlaybackAndStaleContextsRejectNumericKeying() {
        var pose = new RigPose(ArticulatedPlayerRig.DEFINITION);
        track.setLocked(true); assertFalse(ActorAnimationAuthoringService.keyPose(context, pose, List.of("head"), InterpolationMode.LINEAR, RigPose.ROTATION));
        track.setLocked(false); model.setPlaying(true); assertFalse(context.isCurrent());
        model.setPlaying(false); track.setMuted(true); assertFalse(context.isCurrent()); track.setMuted(false);
        model.setCurrentTime(2); assertFalse(context.isCurrent()); model.setCurrentTime(1);
        clip.setSpeed(2); assertFalse(context.isCurrent()); clip.setSpeed(1);
        clip.setMuted(true); assertFalse(context.isCurrent()); clip.setMuted(false);
        clip.setTimeRange(0, 10); assertFalse(context.isCurrent()); clip.setTimeRange(0, 15);
        track.getActorTrackPayload().removeClip(clip.getId()); assertFalse(context.isCurrent());
        assertTrue(asset.boneTracks().isEmpty()); assertFalse(history.undo());
    }
    @Test void assetReplacementAndActorRebindingInvalidateCapturedTarget() {
        var replacement = new AnimationAsset(asset.id(), "Replacement", ArticulatedPlayerRig.DEFINITION, 5, AnimationLoopMode.ONCE);
        AnimationAssetLibrary.getInstance().register(replacement); assertFalse(context.isCurrent());
        AnimationAssetLibrary.getInstance().register(asset); assertTrue(context.isCurrent());
        track.getActorTrackPayload().setActorRef(new ActorRef(UUID.randomUUID())); assertFalse(context.isCurrent());
    }
    @Test void repeatedNumericKeyingIsANoOpAndUndoPreservesUntouchedChannels() {
        seedMixed(); var pose = asset.sample(1, AnimationLoopMode.ONCE);
        var original = asset.findBoneTrack("head").orElseThrow().rotation().findAt(1).orElseThrow();
        pose.setLocalTransform("head", pose.localTransform("head").withRotation(new Quaternionf().rotateY(.5f)));
        assertTrue(ActorAnimationAuthoringService.keyPose(context, pose, List.of("head"), InterpolationMode.LINEAR, RigPose.ROTATION));
        assertFalse(ActorAnimationAuthoringService.keyPose(context, pose, List.of("head"), InterpolationMode.LINEAR, RigPose.ROTATION));
        assertTrue(history.undo()); assertFalse(history.undo());
        assertEquals(original, asset.findBoneTrack("head").orElseThrow().rotation().findAt(1).orElseThrow());
        assertEquals(new Vector3f(2), asset.findBoneTrack("head").orElseThrow().scale().findAt(1).orElseThrow().value());
    }
    @Test void loopingClipKeysAtNormalizedAssetTime() {
        clip.setLoop(true); asset.setLoopMode(AnimationLoopMode.LOOP); model.setCurrentTime(7);
        context = ActorAnimationEditContext.resolve(model, actor.getActorId()); assertEquals(2, context.assetTime());
        assertTrue(ActorAnimationAuthoringService.keyPose(context, new RigPose(ArticulatedPlayerRig.DEFINITION), List.of("head"), InterpolationMode.LINEAR, RigPose.ROTATION));
        assertTrue(asset.findBoneTrack("head").orElseThrow().rotation().findAt(2).isPresent());
    }
    @Test void mirrorUndoRemovesNewTracksAndPreservesOriginalSparseKeys() {
        int rotatableBones = ArticulatedPlayerRig.DEFINITION.boneCount() - 1;
        asset.getOrCreateBoneTrack("left_arm").rotation().put(1, new Quaternionf().rotateZ(.3f), InterpolationMode.STEP);
        assertTrue(ActorAnimationAuthoringService.mirror(context, List.of(1f), InterpolationMode.LINEAR));
        assertEquals(rotatableBones, asset.boneTracks().size()); assertTrue(history.undo());
        assertEquals(1, asset.boneTracks().size()); assertFalse(history.undo());
        assertTrue(history.redo()); assertEquals(rotatableBones, asset.boneTracks().size());
    }
    @Test void timelineRoundTripRejectsFrozenKeyframeEditWithoutHistory() {
        model.setCurrentTime(2); model.setCurrentTime(1);
        assertFalse(ActorAnimationAuthoringService.keyPose(context,new RigPose(ArticulatedPlayerRig.DEFINITION),List.of("head"),InterpolationMode.LINEAR,RigPose.ROTATION));
        assertTrue(asset.boneTracks().isEmpty()); assertEquals(0,history.getUndoSize());
    }
    @Test void numericContextDetectsSelectionAndSettingsRoundTripsButNotHover() {
        var selection=ActorBoneSelectionController.getInstance(); var settings=ActorAnimationAuthoringSettings.getInstance();
        selection.activate(actor.getActorId()); selection.selectBone("head");
        try {
            var numeric=ActorBonePropertiesPanel.NumericContext.capture(context,"head");
            selection.setHoveredBone("body"); assertTrue(numeric.isCurrent());
            selection.selectBone("body"); selection.selectBone("head"); assertFalse(numeric.isCurrent());
            numeric=ActorBonePropertiesPanel.NumericContext.capture(context,"head");
            boolean old=settings.isAutoKeyframe(); settings.setAutoKeyframe(!old); settings.setAutoKeyframe(old);
            assertFalse(numeric.isCurrent());
        } finally { selection.deactivate(); }
    }
    @Test void undoRefusesExternalKeyframeChangesWithoutPartialRollback() {
        var pose=new RigPose(ArticulatedPlayerRig.DEFINITION);
        assertTrue(ActorAnimationAuthoringService.keyPose(context,pose,List.of("head","body"),InterpolationMode.LINEAR,RigPose.ROTATION));
        var head=asset.findBoneTrack("head").orElseThrow(); var body=asset.findBoneTrack("body").orElseThrow();
        head.rotation().put(2,new Quaternionf().rotateY(.3f),InterpolationMode.LINEAR);
        assertThrows(IllegalArgumentException.class,history::undo);
        assertSame(body,asset.findBoneTrack("body").orElseThrow()); assertEquals(1,history.getUndoSize()); assertEquals(0,history.getRedoSize());
        assertTrue(head.rotation().findAt(2).isPresent());
    }
    @Test void undoRedoIgnoreSelectionTimeButRejectReplacementAsset() {
        assertTrue(ActorAnimationAuthoringService.keyPose(context,new RigPose(ArticulatedPlayerRig.DEFINITION),List.of("head"),InterpolationMode.LINEAR,RigPose.ROTATION));
        model.selectItem(track,false); model.setCurrentTime(8); assertTrue(history.undo()); assertTrue(history.redo());
        var replacement=new AnimationAsset(asset.id(),"Replacement",ArticulatedPlayerRig.DEFINITION,5,AnimationLoopMode.ONCE);
        AnimationAssetLibrary.getInstance().register(replacement); assertThrows(IllegalArgumentException.class,history::undo);
        assertTrue(replacement.boneTracks().isEmpty()); assertEquals(1,history.getUndoSize());
    }
    @Test void redoRefusesExternalTrackInsertionAndWrapperRemovalIsReadOnly() {
        assertTrue(ActorAnimationAuthoringService.keyPose(context,new RigPose(ArticulatedPlayerRig.DEFINITION),List.of("head"),InterpolationMode.LINEAR,RigPose.ROTATION));
        assertTrue(history.undo()); var external=asset.getOrCreateBoneTrack("head");
        assertThrows(IllegalArgumentException.class,history::redo); assertSame(external,asset.findBoneTrack("head").orElseThrow());
        track.removeClip(clip.getTimelineClip());
        // A fresh captured context still cannot edit a clip whose wrapper is absent from its owner.
        var detached=ActorAnimationEditContext.capture(model,track,clip); assertFalse(detached.isCurrent());
    }
    @Test void duplicateActorTracksRequireExplicitSelectionAndNeverChooseAnotherOwner() {
        var other=new TimelineTrack("Duplicate",TrackType.ACTOR); var payload=new ActorTrack();
        payload.setActorRef(new ActorRef(actor.getActorId())); other.setActorTrackPayload(payload); model.addTrack(other);
        var otherClip=new EntityAnimationClip("Other",0,15); otherClip.setAnimationId(asset.id()); payload.addClip(otherClip);
        other.addClip(new EntityTimelineClip(otherClip,payload.getColorRgba()));
        assertNull(ActorAnimationEditContext.resolve(model,actor.getActorId()));
        model.selectItem(track,false); var selected=ActorAnimationEditContext.resolve(model,actor.getActorId());
        assertSame(track,selected.track()); assertSame(clip,selected.clip());
        model.selectItem(other,false); assertFalse(selected.isCurrent());
        assertSame(other,ActorAnimationEditContext.resolve(model,actor.getActorId()).track());
        other.setLocked(true); assertFalse(ActorAnimationEditContext.resolve(model,actor.getActorId()).isCurrent());
    }
    @Test void quickPoseTargetCannotUseAssetNumericDraft() {
        var selection=ActorBoneSelectionController.getInstance(); var settings=ActorAnimationAuthoringSettings.getInstance();
        var previous=settings.getEditTarget(); selection.activate(actor.getActorId()); selection.selectBone("head");
        try {
            settings.setEditTarget(ActorAnimationAuthoringSettings.EditTarget.QUICK_POSE);
            assertFalse(ActorBonePropertiesPanel.NumericContext.capture(context,"head").isCurrent());
            assertEquals(0,history.getUndoSize()); assertTrue(asset.boneTracks().isEmpty());
        } finally { settings.setEditTarget(previous); selection.deactivate(); }
    }
    @Test void selectedOverlappingReferenceControlsAuthoringTime() {
        var payload=track.getActorTrackPayload();
        var later=new EntityAnimationClip("Later", .5f, 15); later.setAnimationId(asset.id()); later.setSpeed(2);
        payload.addClip(later); track.addClip(new EntityTimelineClip(later,payload.getColorRgba()));
        assertSame(later,ActorAnimationEditContext.resolve(model,actor.getActorId()).clip());
        model.setSelectedClip(clip.getTimelineClip());
        var selected=ActorAnimationEditContext.resolve(model,actor.getActorId());
        assertSame(clip,selected.clip()); assertEquals(1f,selected.assetTime());
        model.setSelectedClip(later.getTimelineClip());
        assertFalse(selected.isCurrent());
        assertEquals(1f,ActorAnimationEditContext.resolve(model,actor.getActorId()).assetTime());
        later.setMuted(true);
        assertSame(later,ActorAnimationEditContext.resolve(model,actor.getActorId()).clip());
        assertFalse(ActorAnimationEditContext.resolve(model,actor.getActorId()).isCurrent());
    }
    @Test void sharedReferenceMoveEditsAssetOnceAndUndoRestoresBothSamples() {
        seedMixed();
        var payload=track.getActorTrackPayload();
        var other=new EntityAnimationClip("Shared",0,15); other.setAnimationId(asset.id()); other.setSpeed(2);
        payload.addClip(other); track.addClip(new EntityTimelineClip(other,payload.getColorRgba()));
        model.setSelectedClip(clip.getTimelineClip());
        var selected=ActorAnimationEditContext.resolve(model,actor.getActorId());
        var key=key("root",TRANSLATION,1);
        assertTrue(ActorAnimationAuthoringService.move(selected,List.of(key,key),.5f));
        assertEquals(1,asset.findBoneTrack("root").orElseThrow().translation().keyframes().size());
        assertTrue(asset.findBoneTrack("root").orElseThrow().translation().findAt(1.5f).isPresent());
        assertEquals(1,history.getUndoSize()); assertTrue(history.undo());
        assertTrue(asset.findBoneTrack("root").orElseThrow().translation().findAt(1).isPresent());
    }

    @Test void batchMoveCanOccupyVacatedSelectedKeysAndUndoInOneStep() {
        var root=asset.getOrCreateBoneTrack("root").translation();
        root.put(1,new Vector3f(1),InterpolationMode.STEP);
        root.put(2,new Vector3f(2),InterpolationMode.LINEAR);
        var head=asset.getOrCreateBoneTrack("head").rotation();
        head.put(1,new Quaternionf().rotateX(.3f),InterpolationMode.SMOOTH);
        assertTrue(ActorAnimationAuthoringService.move(context,List.of(key("root",TRANSLATION,1),
                key("root",TRANSLATION,2),key("head",ROTATION,1)),1));
        assertEquals(new Vector3f(1),root.findAt(2).orElseThrow().value());
        assertEquals(new Vector3f(2),root.findAt(3).orElseThrow().value());
        assertTrue(head.findAt(2).isPresent()); assertEquals(1,history.getUndoSize());
        assertTrue(history.undo()); assertEquals(new Vector3f(1),root.findAt(1).orElseThrow().value());
        assertTrue(head.findAt(1).isPresent()); assertFalse(history.undo());
    }

    @Test void sharedClipboardPasteUsesOneUndoAndRejectsWholeMixedCollision() {
        var keys=seedMixed(); var clipboard=new ActorKeyframeClipboard();
        assertTrue(clipboard.copy(asset,keys));
        var pasted=clipboard.at(asset,2,5);
        assertTrue(ActorAnimationAuthoringService.paste(context,pasted)); assertEquals(1,history.getUndoSize());
        assertTrue(history.undo());
        asset.findBoneTrack("head").orElseThrow().scale().put(2,new Vector3f(4),InterpolationMode.LINEAR);
        assertFalse(ActorAnimationAuthoringService.paste(context,pasted));
        assertTrue(asset.findBoneTrack("root").orElseThrow().translation().findAt(2).isEmpty());
        assertTrue(asset.findBoneTrack("head").orElseThrow().rotation().findAt(2).isEmpty());
        assertEquals(0,history.getUndoSize());
    }

    @Test void mixedInterpolationEditsOnlyModesAndUsesOneUndoRedo() {
        var keys=seedMixed();
        var root=asset.findBoneTrack("root").orElseThrow(); var head=asset.findBoneTrack("head").orElseThrow();
        var originalRotation=new Quaternionf(head.rotation().findAt(1).orElseThrow().value());
        var selection=new ArrayList<>(keys); selection.add(keys.getFirst());
        assertTrue(ActorAnimationAuthoringService.setInterpolation(context,selection,InterpolationMode.LINEAR));
        assertEquals(1,history.getUndoSize()); assertEquals(1,root.translation().keyframes().size());
        assertEquals(new Vector3f(1,2,3),root.translation().findAt(1).orElseThrow().value());
        assertEquals(originalRotation,head.rotation().findAt(1).orElseThrow().value());
        assertEquals(new Vector3f(2),head.scale().findAt(1).orElseThrow().value());
        assertEquals(InterpolationMode.LINEAR,root.translation().findAt(1).orElseThrow().interpolation());
        assertEquals(InterpolationMode.LINEAR,head.rotation().findAt(1).orElseThrow().interpolation());
        assertTrue(history.undo()); assertFalse(history.undo());
        assertEquals(InterpolationMode.STEP,root.translation().findAt(1).orElseThrow().interpolation());
        assertEquals(InterpolationMode.SMOOTH,head.rotation().findAt(1).orElseThrow().interpolation());
        assertTrue(history.redo()); assertEquals(InterpolationMode.LINEAR,head.rotation().findAt(1).orElseThrow().interpolation());
    }
    @Test void interpolationNoOpAndInvalidMixedSelectionProduceNoHistory() {
        var keys=seedMixed();
        assertFalse(ActorAnimationAuthoringService.setInterpolation(context,List.of(keys.getFirst()),InterpolationMode.STEP));
        var invalid=new ArrayList<>(keys); invalid.add(key("body",ROTATION,2));
        assertFalse(ActorAnimationAuthoringService.setInterpolation(context,invalid,InterpolationMode.LINEAR));
        assertTrue(asset.findBoneTrack("body").isEmpty());
        assertEquals(InterpolationMode.STEP,asset.findBoneTrack("root").orElseThrow().translation().findAt(1).orElseThrow().interpolation());
        assertFalse(ActorAnimationAuthoringService.setInterpolation(context,keys,null));
        assertFalse(ActorAnimationAuthoringService.setInterpolation(context,List.of(),InterpolationMode.LINEAR));
        assertEquals(0,history.getUndoSize());
    }
    @Test void interpolationUsesExistingExactTimeAndRefusesStaleOrReadOnlyContext() {
        var keys=seedMixed();
        assertTrue(ActorAnimationAuthoringService.setInterpolation(context,List.of(key("root",TRANSLATION,1.000001f)),InterpolationMode.SMOOTH));
        assertEquals(1f,asset.findBoneTrack("root").orElseThrow().translation().keyframes().getFirst().time());
        assertTrue(history.undo()); track.setLocked(true);
        assertFalse(ActorAnimationAuthoringService.setInterpolation(context,keys,InterpolationMode.LINEAR));
        track.setLocked(false); model.setCurrentTime(2); model.setCurrentTime(1);
        assertFalse(ActorAnimationAuthoringService.setInterpolation(context,keys,InterpolationMode.LINEAR));
        assertEquals(0,history.getUndoSize());
    }
    @Test void interpolationUndoRefusesExternalModeChangeWithoutPartialRollback() {
        var keys=seedMixed();
        assertTrue(ActorAnimationAuthoringService.setInterpolation(context,keys,InterpolationMode.LINEAR));
        var head=asset.findBoneTrack("head").orElseThrow();
        var frame=head.rotation().findAt(1).orElseThrow();
        head.rotation().put(1,frame.value(),InterpolationMode.STEP);
        assertThrows(IllegalArgumentException.class,history::undo);
        assertEquals(InterpolationMode.LINEAR,asset.findBoneTrack("root").orElseThrow().translation().findAt(1).orElseThrow().interpolation());
        assertEquals(InterpolationMode.STEP,head.rotation().findAt(1).orElseThrow().interpolation());
        assertEquals(1,history.getUndoSize());
    }

    @Test void numericTimeUsesAbsoluteSingleKeyAndUniformMixedOffset() {
        var keys=seedMixed();
        var single=new ActorKeyframeTimeDraft(context,List.of(keys.getFirst()));
        assertEquals(1f,single.delta(2)); assertTrue(single.apply(2)); assertEquals(1,history.getUndoSize());
        assertTrue(history.undo());
        var multiple=new ActorKeyframeTimeDraft(context,keys);
        assertEquals(.5f,multiple.delta(.5f)); assertTrue(multiple.apply(.5f));
        assertTrue(asset.findBoneTrack("head").orElseThrow().rotation().findAt(1.5f).isPresent());
        assertEquals(InterpolationMode.STEP,asset.findBoneTrack("root").orElseThrow().translation().findAt(1.5f).orElseThrow().interpolation());
        assertEquals(1,history.getUndoSize()); assertTrue(history.undo());
    }
    @Test void numericTimeRejectsTrimBoundsCollisionAndNonFiniteWithoutHistory() {
        var keys=seedMixed(); clip.setTimeRange(0,1.25f);
        var target=ActorAnimationEditContext.capture(model,track,clip);
        assertFalse(ActorAnimationAuthoringService.moveTime(target,keys,.5f));
        assertFalse(ActorAnimationAuthoringService.moveTime(target,keys,-2));
        assertFalse(ActorAnimationAuthoringService.moveTime(target,keys,Float.NaN));
        clip.setTimeRange(0,15); target=ActorAnimationEditContext.capture(model,track,clip);
        asset.findBoneTrack("head").orElseThrow().scale().put(2,new Vector3f(3),InterpolationMode.LINEAR);
        assertFalse(ActorAnimationAuthoringService.moveTime(target,keys,1));
        assertTrue(asset.findBoneTrack("root").orElseThrow().translation().findAt(1).isPresent());
        assertEquals(0,history.getUndoSize());
    }
    @Test void numericTimeDraftRejectsSourceSelectionAndTimeRoundTrips() {
        var keys=seedMixed(); var draft=new ActorKeyframeTimeDraft(context,keys);
        assertTrue(draft.isCurrent());
        asset.findBoneTrack("head").orElseThrow().scale().put(1,new Vector3f(4),InterpolationMode.LINEAR);
        assertFalse(draft.isCurrent()); assertFalse(draft.apply(.5f));
        draft=new ActorKeyframeTimeDraft(context,keys);
        var settings=ActorAnimationAuthoringSettings.getInstance(); boolean old=settings.isAutoKeyframe();
        settings.setAutoKeyframe(!old); settings.setAutoKeyframe(old); assertFalse(draft.isCurrent());
        draft=new ActorKeyframeTimeDraft(context,keys);
        model.setCurrentTime(2); model.setCurrentTime(1); assertFalse(draft.isCurrent());
        assertEquals(0,history.getUndoSize());
    }

    @Test void numericTimeRejectsRepeatingReferencesAndNoOpWithoutHistory() {
        var keys=seedMixed();
        assertFalse(ActorAnimationAuthoringService.moveTime(context,List.of(keys.getFirst()),1));
        clip.setLoop(true); asset.setLoopMode(AnimationLoopMode.PING_PONG);
        var repeating=ActorAnimationEditContext.capture(model,track,clip);
        assertFalse(ActorAnimationAuthoringService.moveTime(repeating,keys,.5f));
        assertEquals(0,history.getUndoSize());
    }

    @Test void sharedSelectionDeduplicatesScopesAndPrunesDeletedKeys() {
        var keys=seedMixed(); var selection=ActorKeyframeSelection.getInstance(); model.setSelectedClip(clip.getTimelineClip());
        var repeated=new ArrayList<>(keys); repeated.add(keys.getFirst());
        selection.replace(model,track,clip,asset,repeated,true);
        var state=selection.snapshot(model); assertEquals(keys,state.keys()); long revision=state.revision();
        selection.replace(model,track,clip,asset,repeated,true); assertEquals(revision,selection.revision());
        var anotherModel=new TimelineModel(new TimelineViewportState()); assertNull(selection.snapshot(anotherModel));
        assertEquals(keys,selection.snapshot(model).keys());
        asset.findBoneTrack("head").orElseThrow().scale().removeAt(1);
        assertEquals(2,selection.snapshot(model).keys().size()); assertTrue(selection.revision()>revision);
        model.selectItem(track,false); assertNull(selection.snapshot(model));
    }
    @Test void sharedSelectionRejectsReplacementAssetAndChangedReference() {
        var keys=seedMixed(); var selection=ActorKeyframeSelection.getInstance(); model.setSelectedClip(clip.getTimelineClip());
        selection.replace(model,track,clip,asset,keys,true);
        var other=new EntityAnimationClip("Same asset",0,15); other.setAnimationId(asset.id());
        track.getActorTrackPayload().addClip(other); track.addClip(new EntityTimelineClip(other,track.getActorTrackPayload().getColorRgba()));
        model.setSelectedClip(other.getTimelineClip()); assertNull(selection.snapshot(model));
        model.setSelectedClip(clip.getTimelineClip()); selection.replace(model,track,clip,asset,keys,true);
        AnimationAssetLibrary.getInstance().register(new AnimationAsset(asset.id(),"Replacement",ArticulatedPlayerRig.DEFINITION,5,AnimationLoopMode.ONCE));
        assertNull(selection.snapshot(model));
    }
    @Test void sharedSelectionChangesInvalidatePendingNumericDraft() {
        var keys=seedMixed(); var selection=ActorKeyframeSelection.getInstance(); model.setSelectedClip(clip.getTimelineClip());
        var target=ActorAnimationEditContext.capture(model,track,clip);
        selection.replace(model,track,clip,asset,keys,true);
        var draft=new ActorKeyframeTimeDraft(target,keys); assertTrue(draft.isCurrent());
        selection.replace(model,track,clip,asset,List.of(keys.getFirst()),true);
        selection.replace(model,track,clip,asset,keys,true);
        assertFalse(draft.isCurrent()); assertFalse(draft.apply(.5f)); assertEquals(0,history.getUndoSize());
    }

    @Test void numericTimeEditorsCancelOtherDraftsAndGlobalCancelPreservesAsset() {
        var keys=seedMixed(); var first=new ActorKeyframeTimePanel(); var second=new ActorKeyframeTimePanel();
        first.beginDraft(context,keys); assertTrue(first.hasDraft());
        second.beginDraft(context,keys); assertFalse(first.hasDraft()); assertTrue(second.hasDraft());
        ActorKeyframeTimePanel.cancelAll(); assertFalse(second.hasDraft());
        assertTrue(asset.findBoneTrack("root").orElseThrow().translation().findAt(1).isPresent());
        assertEquals(0,history.getUndoSize());
    }
    @Test void pendingTimePanelDropsInvalidSourceWithoutMutation() {
        var keys=seedMixed(); var panel=new ActorKeyframeTimePanel(); panel.beginDraft(context,keys);
        asset.findBoneTrack("head").orElseThrow().scale().put(1,new Vector3f(4),InterpolationMode.LINEAR);
        assertFalse(panel.hasDraft()); assertEquals(0,history.getUndoSize());
        assertEquals(new Vector3f(4),asset.findBoneTrack("head").orElseThrow().scale().findAt(1).orElseThrow().value());
    }

    @Test void lifecycleCleanupDropsDraftsButPreservesSelectionClipboardAndAsset() {
        var keys=seedMixed(); model.setSelectedClip(clip.getTimelineClip());
        var target=ActorAnimationEditContext.capture(model,track,clip);
        var selection=ActorKeyframeSelection.getInstance(); selection.replace(model,track,clip,asset,keys,true);
        ActorKeyframeClipboard.getInstance().copy(asset,keys);
        var panel=new ActorKeyframeTimePanel(); panel.beginDraft(target,keys); assertTrue(panel.hasDraft());
        ActorAnimationEditingLifecycle.cancelTransientWork(); ActorAnimationEditingLifecycle.cancelTransientWork();
        assertFalse(panel.hasDraft()); assertEquals(keys,selection.snapshot(model).keys());
        assertEquals(3,ActorKeyframeClipboard.getInstance().size()); assertEquals(0,history.getUndoSize());
        assertTrue(asset.findBoneTrack("root").orElseThrow().translation().findAt(1).isPresent());
    }

    @Test void moveHistoryRestoresSharedSelectionAtBeforeAndAfterTimes() {
        var keys=seedMixed(); model.setSelectedClip(clip.getTimelineClip());
        var target=ActorAnimationEditContext.capture(model,track,clip); var selection=ActorKeyframeSelection.getInstance();
        selection.replace(model,track,clip,asset,keys,true);
        assertTrue(ActorAnimationAuthoringService.move(target,keys,.5f));
        var moved=keys.stream().map(k -> key(k.boneId(),k.channel(),k.time()+.5f)).toList();
        assertEquals(moved,selection.snapshot(model).keys());
        assertTrue(history.undo()); assertEquals(keys,selection.snapshot(model).keys());
        assertTrue(history.redo()); assertEquals(moved,selection.snapshot(model).keys());
    }
    @Test void deleteAndPasteHistoryRestoreSelectionsAndInterpolationHistoryKeepsKeys() {
        var keys=seedMixed(); model.setSelectedClip(clip.getTimelineClip());
        var target=ActorAnimationEditContext.capture(model,track,clip); var selection=ActorKeyframeSelection.getInstance();
        selection.replace(model,track,clip,asset,keys,true);
        assertTrue(ActorAnimationAuthoringService.delete(target,keys)); assertTrue(selection.snapshot(model).keys().isEmpty());
        assertTrue(history.undo()); assertEquals(keys,selection.snapshot(model).keys());
        var clipboard=new ActorKeyframeClipboard(); assertTrue(clipboard.copy(asset,keys));
        assertTrue(ActorAnimationAuthoringService.paste(target,clipboard.at(asset,2,5)));
        assertEquals(List.of(2f,2f,2f),selection.snapshot(model).keys().stream().map(ActorAnimationAuthoringService.Key::time).toList());
        assertTrue(history.undo()); assertEquals(keys,selection.snapshot(model).keys());
        assertTrue(ActorAnimationAuthoringService.setInterpolation(target,keys,InterpolationMode.LINEAR));
        assertEquals(keys,selection.snapshot(model).keys()); assertTrue(history.undo()); assertEquals(keys,selection.snapshot(model).keys());
    }
    @Test void historyDoesNotStealSelectionFromAnotherReferenceOrAlterItOnFailure() {
        var keys=seedMixed(); model.setSelectedClip(clip.getTimelineClip()); var selection=ActorKeyframeSelection.getInstance();
        selection.replace(model,track,clip,asset,keys,true);
        var target=ActorAnimationEditContext.capture(model,track,clip);
        assertTrue(ActorAnimationAuthoringService.move(target,keys,.5f));
        var other=new EntityAnimationClip("Other",0,15); other.setAnimationId(asset.id());
        track.getActorTrackPayload().addClip(other); track.addClip(new EntityTimelineClip(other,track.getActorTrackPayload().getColorRgba()));
        model.setSelectedClip(other.getTimelineClip()); selection.replace(model,track,other,asset,List.of(),true);
        assertTrue(history.undo()); assertSame(other,selection.snapshot(model).clip()); assertTrue(selection.snapshot(model).keys().isEmpty());
        assertTrue(history.redo());
        asset.findBoneTrack("head").orElseThrow().scale().put(3,new Vector3f(4),InterpolationMode.LINEAR);
        var revision=selection.revision(); assertThrows(IllegalArgumentException.class,history::undo);
        assertEquals(revision,selection.revision()); assertSame(other.getTimelineClip(),model.getSelectedClip());
    }

    private BoneTransformDraft numericDraft() throws Exception {
        var selection=ActorBoneSelectionController.getInstance();selection.activate(actor.getActorId());selection.selectBone("head");
        var numeric=ActorBonePropertiesPanel.NumericContext.capture(context,"head");
        var field=ActorBonePropertiesPanel.class.getDeclaredField("numericContext");field.setAccessible(true);field.set(null,numeric);
        field=ActorBonePropertiesPanel.class.getDeclaredField("draft");field.setAccessible(true);
        var draft=(BoneTransformDraft)field.get(null);
        draft.synchronize(numeric,asset.sample(context.assetTime(),AnimationLoopMode.ONCE).localTransform("head"));
        draft.rotation[1]=90;draft.markChannelsChanged(RigPose.ROTATION);
        return draft;
    }
    @Test void numericPreviewUsesAssetIdentityAndMatchesCommittedWeightedFade() throws Exception {
        try {
            clip.setBlendSettings(new PoseBlendSettings(PoseLayer.BlendMode.OVERRIDE,.4f,RigPose.ROTATION,true,Set.of(),2,0));
            context=ActorAnimationEditContext.resolve(model,actor.getActorId());
            numericDraft();
            var sampled=asset.sample(context.assetTime(),AnimationLoopMode.ONCE);
            assertSame(sampled,ActorBonePropertiesPanel.previewAuthoredPose(actor.getActorId(),"another:asset",sampled));
            var edited=ActorBonePropertiesPanel.previewAuthoredPose(actor.getActorId(),asset.id(),sampled);
            assertNotSame(sampled,edited);assertTrue(asset.boneTracks().isEmpty());assertEquals(0,history.getUndoSize());
            var settings=clip.getBlendSettings();float envelope=settings.envelopeAt(1,15);
            var base=new RigPose(asset.rig());
            var preview=RigPoseComposer.compose(base,List.of(settings.layer(edited,envelope))).pose();
            assertTrue(preview.localTransform("head").rotation().equals(new Quaternionf().rotateY((float)java.lang.Math.toRadians(18)),1e-5f));
            assertTrue(ActorAnimationAuthoringService.keyPose(context,edited,List.of("head"),InterpolationMode.LINEAR,RigPose.ROTATION));
            ActorBonePropertiesPanel.cancelNumericDraft();
            var committed=RigPoseComposer.compose(base,List.of(settings.layer(asset.sample(1,AnimationLoopMode.ONCE),envelope))).pose();
            assertTrue(preview.localTransform("head").toMatrix().equals(committed.localTransform("head").toMatrix(),1e-6f));
            assertEquals(1,history.getUndoSize());
        } finally { ActorBonePropertiesPanel.cancelNumericDraft();ActorBoneSelectionController.getInstance().deactivate(); }
    }
    @Test void numericDraftCannotBypassAdditiveWeightOrExcludedChannels() throws Exception {
        try {
            numericDraft();var sampled=asset.sample(1,AnimationLoopMode.ONCE);
            var edited=ActorBonePropertiesPanel.previewAuthoredPose(actor.getActorId(),asset.id(),sampled);
            var base=new RigPose(asset.rig());base.setLocalTransform("head",base.localTransform("head").withRotation(new Quaternionf().rotateY(.2f)));
            var settings=new PoseBlendSettings(PoseLayer.BlendMode.ADDITIVE,.5f,RigPose.ROTATION,true,Set.of());
            var mixed=RigPoseComposer.compose(base,List.of(settings.layer(edited))).pose();
            assertTrue(mixed.localTransform("head").rotation().equals(new Quaternionf().rotateY(.2f+(float)java.lang.Math.PI/4),1e-5f));
            for(var excluded:List.of(new PoseBlendSettings(PoseLayer.BlendMode.OVERRIDE,0,7,true,Set.of()),
                    new PoseBlendSettings(PoseLayer.BlendMode.OVERRIDE,1,RigPose.SCALE,true,Set.of()),
                    new PoseBlendSettings(PoseLayer.BlendMode.OVERRIDE,1,7,false,Set.of("left_leg"))))
                assertEquals(base.localTransform("head"),RigPoseComposer.compose(base,List.of(excluded.layer(edited))).pose().localTransform("head"));
            ActorBonePropertiesPanel.cancelNumericDraft();
            assertSame(sampled,ActorBonePropertiesPanel.previewAuthoredPose(actor.getActorId(),asset.id(),sampled));
        } finally { ActorBonePropertiesPanel.cancelNumericDraft();ActorBoneSelectionController.getInstance().deactivate(); }
    }
    @Test void changingBlendSettingsInvalidatesDraftContextButNotExistingUndoTarget() {
        var before=context;
        clip.setBlendSettings(new PoseBlendSettings(PoseLayer.BlendMode.OVERRIDE,.2f,7,true,Set.of(),.2f,.3f));
        assertFalse(before.isCurrent());assertTrue(before.isBound());
        assertFalse(ActorAnimationAuthoringService.keyPose(before,new RigPose(asset.rig()),List.of("head"),InterpolationMode.LINEAR,RigPose.ROTATION));
        assertEquals(0,history.getUndoSize());
        context=ActorAnimationEditContext.resolve(model,actor.getActorId());
        assertTrue(ActorAnimationAuthoringService.keyPose(context,new RigPose(asset.rig()),List.of("head"),InterpolationMode.LINEAR,RigPose.ROTATION));
        clip.setBlendSettings(PoseBlendSettings.DEFAULT);assertTrue(history.undo());assertTrue(history.redo());
    }
    @Test void changingBlendSettingsDiscardsNumericDraftWithoutWritingKeys() throws Exception {
        try {
            numericDraft();assertTrue(ActorBonePropertiesPanel.hasNumericDraft());
            clip.setBlendSettings(new PoseBlendSettings(PoseLayer.BlendMode.ADDITIVE,1,7,true,Set.of()));
            assertFalse(ActorBonePropertiesPanel.hasNumericDraft());
            assertTrue(asset.boneTracks().isEmpty());assertEquals(0,history.getUndoSize());
        } finally { ActorBonePropertiesPanel.cancelNumericDraft();ActorBoneSelectionController.getInstance().deactivate(); }
    }
}
