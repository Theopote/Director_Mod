package com.director.dialogue;

import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineClipCopies;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.persistence.TimelineModelPersistence;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class DialogueBubbleTest {

    @Test
    void dialogueAnimatorPopInFadeOutAndUnicodeTypewriterDeterminism() {
        DialogueConfig cfg = DialogueConfig.defaults(
                UUID.randomUUID(), "你好世界！✨", SpeechBubbleStyle.SPEECH, 0, 64, 0)
                .withTypewriter(true, 10.0f);

        // Out of range -> hidden
        assertFalse(DialogueAnimator.sample(cfg, -0.05, 3.0).visible());
        assertFalse(DialogueAnimator.sample(cfg, 3.05, 3.0).visible());
        assertFalse(DialogueAnimator.sample(cfg.withText("   "), 1.0, 3.0).visible());

        // Typewriter at 0.25s: 1 + floor(2.5) = 3 code points ("你好世")
        DialogueAnimator.Frame f1 = DialogueAnimator.sample(cfg, 0.25, 3.0);
        assertTrue(f1.visible());
        assertEquals("你好世", f1.visibleText());
        assertEquals(1.0f, f1.alphaMultiplier(), 1e-4f);

        // Jump to full text, then rewind to 0.25s -> bit-identical
        DialogueAnimator.Frame full = DialogueAnimator.sample(cfg, 1.5, 3.0);
        assertEquals("你好世界！✨", full.visibleText());
        DialogueAnimator.Frame f2 = DialogueAnimator.sample(cfg, 0.25, 3.0);
        assertEquals(f1, f2);

        // Fade-out near clip end
        DialogueAnimator.Frame ending = DialogueAnimator.sample(cfg, 2.95, 3.0);
        assertTrue(ending.visible());
        assertTrue(ending.alphaMultiplier() < 0.5f);
        assertTrue(ending.scaleMultiplier() < 1.0f);
    }

    @Test
    void dialogueClipTrackConstraintsCopyAndJsonRoundTrip() {
        TimelineViewportState vpOut = new TimelineViewportState();
        TimelineModel modelOut = new TimelineModel(vpOut, false);

        UUID actorId = UUID.randomUUID();
        DialogueConfig cfg = new DialogueConfig(
                actorId,
                "快看！城堡马上建好了！\n准备放烟花！",
                SpeechBubbleStyle.SHOUT,
                12.5, 70.0, -8.25,
                0.85f, 1.35f, 180,
                true, 18.0f,
                0x3B1914, 0xFFE66D, 0xFF5C33, 0.92f);
        DialogueClip clip = new DialogueClip(null, 1.5f, 5.0f, cfg);

        TimelineTrack dialogueTrack = new TimelineTrack("对话气泡", TrackType.DIALOGUE);
        TimelineTrack containerTrack = new TimelineTrack("容器轨道", TrackType.CONTAINER);
        assertFalse(containerTrack.canAddClip(clip), "DialogueClip must be rejected by non-DIALOGUE track");
        assertTrue(dialogueTrack.addClip(clip));
        modelOut.addTrack(dialogueTrack);

        // Copy preserves full config
        TimelineClip copied = TimelineClipCopies.copy(clip);
        assertInstanceOf(DialogueClip.class, copied);
        assertEquals(cfg, ((DialogueClip) copied).getConfig());

        // Full JSON persistence round-trip
        String json = TimelineModelPersistence.toCompactJson(TimelineModelPersistence.toDTO(modelOut, vpOut));
        TimelineViewportState vpIn = new TimelineViewportState();
        TimelineModel modelIn = new TimelineModel(vpIn, false);
        TimelineModelPersistence.fromDTO(TimelineModelPersistence.fromJson(json), modelIn, vpIn);

        TimelineTrack restoredTrack = modelIn.getTracks().stream()
                .filter(t -> t.getType() == TrackType.DIALOGUE)
                .findFirst().orElseThrow();
        assertEquals(1, restoredTrack.getClips().size());
        DialogueClip restored = assertInstanceOf(DialogueClip.class, restoredTrack.getClips().getFirst());
        assertEquals(1.5f, restored.getStartTime(), 1e-4f);
        assertEquals(5.0f, restored.getEndTime(), 1e-4f);
        assertEquals(cfg, restored.getConfig());
    }

    @Test
    void multipleActorsTurnTakingDialogueScheduling() {
        UUID actorA = UUID.randomUUID();
        UUID actorB = UUID.randomUUID();
        TimelineTrack track = new TimelineTrack("对白轨道", TrackType.DIALOGUE);

        DialogueClip lineA = new DialogueClip("A说话", 0.0f, 2.5f,
                DialogueConfig.defaults(actorA, "你准备好了吗？", SpeechBubbleStyle.SPEECH, 0, 64, 0));
        DialogueClip lineB = new DialogueClip("B回复", 3.0f, 5.5f,
                DialogueConfig.defaults(actorB, "完全准备好了！", SpeechBubbleStyle.THOUGHT, 4, 64, 0));

        assertTrue(track.addClip(lineA));
        assertTrue(track.addClip(lineB));

        // At t=1.0s only actorA speaks; at t=2.75s silence; at t=4.0s only actorB speaks
        assertTrue(DialogueAnimator.sample(lineA.getConfig(), 1.0 - lineA.getStartTime(), lineA.getEndTime() - lineA.getStartTime()).visible());
        assertFalse(DialogueAnimator.sample(lineB.getConfig(), 1.0 - lineB.getStartTime(), lineB.getEndTime() - lineB.getStartTime()).visible());
        assertFalse(DialogueAnimator.sample(lineA.getConfig(), 2.75 - lineA.getStartTime(), lineA.getEndTime() - lineA.getStartTime()).visible());
        assertFalse(DialogueAnimator.sample(lineB.getConfig(), 2.75 - lineB.getStartTime(), lineB.getEndTime() - lineB.getStartTime()).visible());
        assertTrue(DialogueAnimator.sample(lineB.getConfig(), 4.0 - lineB.getStartTime(), lineB.getEndTime() - lineB.getStartTime()).visible());
    }
}
