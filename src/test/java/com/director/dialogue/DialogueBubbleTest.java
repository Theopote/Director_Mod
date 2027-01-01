package com.director.dialogue;

import com.director.timeline.model.TimelineClipCopies;
import com.director.timeline.model.entity.EntityClip;
import com.director.timeline.model.entity.EntityDialogueClip;
import com.director.timeline.model.entity.EntitySpawnClip;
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
    void entityDialogueClipSpawnOwnershipShiftCopyAndPersistenceRoundTrip() {
        EntitySpawnClip spawn = new EntitySpawnClip("演员A", 0.0f, 10.0f);
        DialogueConfig cfg = new DialogueConfig(
                null,
                "快看！城堡马上建好了！\n准备放烟花！",
                SpeechBubbleStyle.SHOUT,
                0.0, 64.0, 0.0,
                0.85f, 1.35f, 180,
                true, 18.0f,
                0x3B1914, 0xFFE66D, 0xFF5C33, 0.92f);
        EntityDialogueClip dialogue = new EntityDialogueClip(null, 1.5f, 5.0f, cfg);
        spawn.addDialogueInterval(dialogue);
        assertEquals(1, spawn.getDialogueIntervals().size());

        // Translating spawn shifts owned dialogue interval automatically
        spawn.setTimeRange(2.0f, 12.0f);
        assertEquals(3.5f, dialogue.getStartTime(), 1e-4f);
        assertEquals(7.0f, dialogue.getEndTime(), 1e-4f);

        // Copy preserves full config
        EntityClip copiedSpawn = TimelineClipCopies.copyEntityClip(spawn);
        EntitySpawnClip restoredSpawn = assertInstanceOf(EntitySpawnClip.class, copiedSpawn);
        assertEquals(1, restoredSpawn.getDialogueIntervals().size());
        EntityDialogueClip copiedDialogue = restoredSpawn.getDialogueIntervals().getFirst();
        assertEquals(3.5f, copiedDialogue.getStartTime(), 1e-4f);
        assertEquals(7.0f, copiedDialogue.getEndTime(), 1e-4f);
        assertEquals(cfg, copiedDialogue.getConfig());

        // DTO round-trip preserves full config
        var dto = TimelineModelPersistence.entityClipToDTO(spawn);
        EntitySpawnClip fromDto = assertInstanceOf(EntitySpawnClip.class, TimelineModelPersistence.entityClipFromDTO(dto));
        assertEquals(1, fromDto.getDialogueIntervals().size());
        assertEquals(cfg, fromDto.getDialogueIntervals().getFirst().getConfig());
    }

    @Test
    void multipleActorsTurnTakingDialogueScheduling() {
        EntitySpawnClip spawnA = new EntitySpawnClip("演员A", 0.0f, 10.0f);
        EntitySpawnClip spawnB = new EntitySpawnClip("演员B", 0.0f, 10.0f);

        EntityDialogueClip lineA = new EntityDialogueClip("A说话", 0.0f, 2.5f,
                DialogueConfig.defaults(null, "你准备好了吗？", SpeechBubbleStyle.SPEECH, 0, 64, 0));
        EntityDialogueClip lineB = new EntityDialogueClip("B回复", 3.0f, 5.5f,
                DialogueConfig.defaults(null, "完全准备好了！", SpeechBubbleStyle.THOUGHT, 0, 64, 0));

        spawnA.addDialogueInterval(lineA);
        spawnB.addDialogueInterval(lineB);

        // At t=1.0s only A speaks; at t=2.75s silence; at t=4.0s only B speaks
        assertTrue(DialogueAnimator.sample(lineA.getConfig(), 1.0 - lineA.getStartTime(), lineA.getLength()).visible());
        assertFalse(DialogueAnimator.sample(lineB.getConfig(), 1.0 - lineB.getStartTime(), lineB.getLength()).visible());
        assertFalse(DialogueAnimator.sample(lineA.getConfig(), 2.75 - lineA.getStartTime(), lineA.getLength()).visible());
        assertFalse(DialogueAnimator.sample(lineB.getConfig(), 2.75 - lineB.getStartTime(), lineB.getLength()).visible());
        assertTrue(DialogueAnimator.sample(lineB.getConfig(), 4.0 - lineB.getStartTime(), lineB.getLength()).visible());
    }
}
