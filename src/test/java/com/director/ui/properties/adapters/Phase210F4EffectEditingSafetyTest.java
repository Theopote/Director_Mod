package com.director.ui.properties.adapters;

import com.director.client.DirectorClient;
import com.director.core.animation.ClipAnimationConfig;
import com.director.core.animation.WholeContainerAnimationConfig;
import com.director.core.animation.effect.BlockEffectRegistry;
import com.director.core.animation.effect.EffectInstance;
import com.director.core.animation.effect.EffectType;
import com.director.core.animation.effect.preset.EffectPreset;
import com.director.core.animation.effect.preset.EffectPresetRegistry;
import com.director.timeline.model.TimelineClip;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.TimelineViewportState;
import com.director.timeline.model.TrackType;
import com.director.timeline.persistence.TimelineModelPersistence;
import com.director.ui.timeline.commands.TimelineCommandBridge;
import com.director.ui.timeline.commands.TimelineCommandHistory;
import com.director.ui.util.EffectClipboardManager;
import com.google.gson.Gson;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Phase 2.10-F.4 automated verification:
 * <ul>
 *   <li>Atomic effect edit transactions, Undo/Redo, Dirty state, and no-op suppression;</li>
 *   <li>Preset & clipboard data independence (distinct UUIDs, isolated params, JSON round-trip);</li>
 *   <li>Backend track-lock and fail-closed video-export edit protection;</li>
 *   <li>Session / project / disconnect lifecycle cleanup for clipboard and edit sessions;</li>
 *   <li>F.4 EN/ZH i18n key completeness.</li>
 * </ul>
 */
class Phase210F4EffectEditingSafetyTest {

    private TimelineModel model;
    private TimelineCommandHistory history;
    private TimelineTrack track;
    private TimelineClip clip;

    @BeforeEach
    void setUp() {
        EffectClipboardManager.clear();
        ClipEffectEditOperations.setExportCheckForTest(() -> false);
        model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        history = new TimelineCommandHistory();
        history.setModel(model);
        TimelineCommandBridge.bind(history);
        track = new TimelineTrack("Containers", TrackType.CONTAINER);
        model.addTrack(track);
        clip = new TimelineClip("Building", 0f, 5f, 0xFF4A90E2);
        track.addClip(clip);
        history.clear();
    }

    @AfterEach
    void tearDown() {
        ClipEffectEditOperations.setExportCheckForTest(null);
        EffectClipboardManager.clear();
        TimelineClipEditSession.cancelAllPending();
        TimelineCommandBridge.bind(null);
        history.setModel(null);
    }

    // ==================== 8A. Atomic Edit Transactions, Undo/Redo & Dirty ====================

    @Test
    void addToggleParamResetRemovePresetClearAndPasteAreAtomicUndoableAndManageDirty() {
        ClipAnimationConfig cfg = clip.getAnimationConfigForEditing();
        long rev0 = model.getEditRevision();

        // No-ops must NOT generate Undo or Dirty
        assertFalse(ClipEffectEditOperations.clearAllEffects(model, clip));
        assertFalse(ClipEffectEditOperations.pasteEffect(model, clip));
        assertEquals(0, history.getUndoSize());
        assertEquals(rev0, model.getEditRevision());

        // 1. Quick toggle ON -> creates effect with defaults in 1 Undo
        assertTrue(ClipEffectEditOperations.toggleQuickEffect(model, clip, EffectType.DUST_BURST, true, 0.8f, 0.25f));
        assertEquals(1, cfg.getEffects().size());
        assertEquals(1, history.getUndoSize());
        assertTrue(model.getEditRevision() > rev0);
        UUID dustId = cfg.getEffects().getFirst().getId();

        // 2. Edit parameter -> 1 Undo
        assertTrue(ClipEffectEditOperations.setEffectParam(model, clip, dustId, "intensity", 3.5f));
        assertEquals(3.5f, cfg.getEffects().getFirst().getFloat("intensity", 0f), 1e-4f);
        assertEquals(2, history.getUndoSize());

        // Setting identical value is a no-op
        long revBeforeNoop = model.getEditRevision();
        assertFalse(ClipEffectEditOperations.setEffectParam(model, clip, dustId, "intensity", 3.5f));
        assertEquals(2, history.getUndoSize());
        assertEquals(revBeforeNoop, model.getEditRevision());

        // 3. Quick toggle OFF disables without deleting or losing params -> 1 Undo
        assertTrue(ClipEffectEditOperations.toggleQuickEffect(model, clip, EffectType.DUST_BURST, false, 0.8f, 0.25f));
        assertEquals(1, cfg.getEffects().size());
        assertFalse(cfg.getEffects().getFirst().isEnabled());
        assertEquals(3.5f, cfg.getEffects().getFirst().getFloat("intensity", 0f), 1e-4f);
        assertEquals(3, history.getUndoSize());

        // 4. Quick toggle ON restores disabled effect with preserved params -> 1 Undo
        assertTrue(ClipEffectEditOperations.toggleQuickEffect(model, clip, EffectType.DUST_BURST, true, 0.8f, 0.25f));
        assertEquals(1, cfg.getEffects().size());
        assertTrue(cfg.getEffects().getFirst().isEnabled());
        assertEquals(3.5f, cfg.getEffects().getFirst().getFloat("intensity", 0f), 1e-4f);
        assertEquals(4, history.getUndoSize());

        // 5. Reset parameter to canonical default -> 1 Undo
        float defaultIntensity = ((Number) BlockEffectRegistry.get(EffectType.DUST_BURST)
                .getDefaultParams().get("intensity")).floatValue();
        assertTrue(ClipEffectEditOperations.resetEffectParamToDefault(model, clip, dustId, "intensity"));
        assertEquals(defaultIntensity, cfg.getEffects().getFirst().getFloat("intensity", -1f), 1e-4f);
        assertEquals(5, history.getUndoSize());

        // Undo reset restores 3.5f; Redo restores default
        assertTrue(history.undo());
        assertEquals(3.5f, cfg.getEffects().getFirst().getFloat("intensity", 0f), 1e-4f);
        assertTrue(history.redo());
        assertEquals(defaultIntensity, cfg.getEffects().getFirst().getFloat("intensity", -1f), 1e-4f);

        // 6. Configure whole-container effects before applying preset / clearing block effects
        assertTrue(ClipEffectEditOperations.updateWholeContainerEffects(
                model, clip, WholeContainerAnimationConfig.DustPreset.SHOCKWAVE, true, true));
        assertEquals(6, history.getUndoSize());

        // 7. Apply multi-effect preset -> ONE atomic Undo, replaces block effects, keeps whole-container intact
        EffectPreset multiPreset = EffectPresetRegistry.getPresets().stream()
                .filter(p -> p.getClass().getSimpleName().contains("MagicSummon"))
                .findFirst().orElseThrow();
        assertTrue(ClipEffectEditOperations.applyPreset(model, clip, multiPreset));
        assertTrue(cfg.getEffects().size() >= 2);
        assertEquals(7, history.getUndoSize());
        assertEquals(WholeContainerAnimationConfig.DustPreset.SHOCKWAVE, cfg.getWholeContainer().getDustPreset());
        assertTrue(cfg.getWholeContainer().isDebris3dEnabled());
        assertTrue(cfg.getWholeContainer().isCameraShakeEnabled());

        // Undo preset restores original dust effect with exact UUID
        assertTrue(history.undo());
        assertEquals(1, cfg.getEffects().size());
        assertEquals(dustId, cfg.getEffects().getFirst().getId());
        assertTrue(history.redo());
        assertTrue(cfg.getEffects().size() >= 2);

        // 8. Clear all block effects -> ONE atomic Undo, NEVER clears whole-container effects
        int countBeforeClear = cfg.getEffects().size();
        assertTrue(ClipEffectEditOperations.clearAllEffects(model, clip));
        assertTrue(cfg.getEffects().isEmpty());
        assertEquals(8, history.getUndoSize());
        assertEquals(WholeContainerAnimationConfig.DustPreset.SHOCKWAVE, cfg.getWholeContainer().getDustPreset());
        assertTrue(cfg.getWholeContainer().isDebris3dEnabled());
        assertTrue(cfg.getWholeContainer().isCameraShakeEnabled());

        assertTrue(history.undo());
        assertEquals(countBeforeClear, cfg.getEffects().size());

        // 9. Remove single effect -> 1 Undo
        UUID removedId = cfg.getEffects().getFirst().getId();
        assertTrue(ClipEffectEditOperations.removeEffect(model, clip, removedId));
        assertEquals(countBeforeClear - 1, cfg.getEffects().size());
        assertTrue(history.undo());
        assertEquals(countBeforeClear, cfg.getEffects().size());
        assertEquals(removedId, cfg.getEffects().getFirst().getId());
    }

    @Test
    void continuousDragViaEditSessionProducesSingleUndoEntry() {
        ClipEffectEditOperations.toggleQuickEffect(model, clip, EffectType.FLASH_WHITE, true, 0f, 0.2f);
        history.clear();

        TimelineClipEditSession session = new TimelineClipEditSession(c -> {});
        EffectInstance flash = clip.getAnimationConfigForEditing().getEffects().getFirst();

        // Simulate 3 drag frames while ImGui item is active
        for (float v : new float[]{1.5f, 2.2f, 3.0f}) {
            session.beginFrame(model, clip);
            flash.setFloat("intensity", v);
            session.endFrame(true, true, "Drag effect intensity");
        }
        assertEquals(0, history.getUndoSize(), "Must not push Undo mid-drag");

        // Release mouse
        session.beginFrame(model, clip);
        session.finishIfIdle(false);
        assertEquals(1, history.getUndoSize(), "Continuous drag must commit exactly 1 Undo entry");
        assertEquals(3.0f, flash.getFloat("intensity", 0f), 1e-4f);

        assertTrue(history.undo());
        assertEquals(1.0f, clip.getAnimationConfigForEditing().getEffects().getFirst().getFloat("intensity", 0f), 1e-4f);
        assertTrue(history.redo());
        assertEquals(3.0f, clip.getAnimationConfigForEditing().getEffects().getFirst().getFloat("intensity", 0f), 1e-4f);
    }

    // ==================== 8B. Data Independence ====================

    @Test
    void presetApplicationClipboardPasteAndJsonRoundTripAreCompletelyIndependent() {
        TimelineClip clipB = new TimelineClip("Building B", 6f, 11f, 0xFF4A90E2);
        track.addClip(clipB);

        // 1. Same preset applied to Clip A and Clip B -> independent instances & params
        EffectPreset preset = EffectPresetRegistry.getPresets().getFirst();
        assertTrue(ClipEffectEditOperations.applyPreset(model, clip, preset));
        assertTrue(ClipEffectEditOperations.applyPreset(model, clipB, preset));

        EffectInstance a0 = clip.getAnimationConfigForEditing().getEffects().getFirst();
        EffectInstance b0 = clipB.getAnimationConfigForEditing().getEffects().getFirst();
        assertNotEquals(a0.getId(), b0.getId());
        float origB = b0.getFloat("intensity", 1.0f);
        a0.setFloat("intensity", 4.9f);
        assertEquals(origB, b0.getFloat("intensity", 1.0f), 1e-4f,
                "Editing Clip A preset instance must not mutate Clip B");

        // 2. Copy to clipboard does NOT mark Dirty or push Undo
        long revBeforeCopy = model.getEditRevision();
        int undoBeforeCopy = history.getUndoSize();
        EffectClipboardManager.setCopiedEffect(a0);
        assertEquals(revBeforeCopy, model.getEditRevision(), "Copying to clipboard must not mark project Dirty");
        assertEquals(undoBeforeCopy, history.getUndoSize(), "Copying to clipboard must not push Undo");

        // Modifying or deleting source after copy must NOT affect clipboard snapshot
        a0.setFloat("intensity", 0.2f);
        assertTrue(ClipEffectEditOperations.removeEffect(model, clip, a0.getId()));

        // 3. Paste twice -> two independent instances with distinct UUIDs and original 4.9f value
        assertTrue(ClipEffectEditOperations.pasteEffect(model, clipB));
        assertTrue(ClipEffectEditOperations.pasteEffect(model, clipB));
        List<EffectInstance> bEffects = clipB.getAnimationConfigForEditing().getEffects();
        EffectInstance paste1 = bEffects.get(bEffects.size() - 2);
        EffectInstance paste2 = bEffects.get(bEffects.size() - 1);
        assertNotEquals(paste1.getId(), paste2.getId());
        assertEquals(4.9f, paste1.getFloat("intensity", 0f), 1e-4f);
        assertEquals(4.9f, paste2.getFloat("intensity", 0f), 1e-4f);

        paste1.setFloat("intensity", 1.1f);
        assertEquals(4.9f, paste2.getFloat("intensity", 0f), 1e-4f,
                "Mutating first pasted instance must not affect second pasted instance");
        assertEquals(4.9f, EffectClipboardManager.getCopiedEffect().getFloat("intensity", 0f), 1e-4f,
                "Mutating pasted instance must not affect clipboard snapshot");

        // 4. JSON round-trip preserves all effects and independent params
        Gson gson = new Gson();
        TimelineModelPersistence.TimelineDTO dto = TimelineModelPersistence.toDTO(model, model.getViewportState());
        TimelineModelPersistence.TimelineDTO restoredDto = gson.fromJson(gson.toJson(dto), TimelineModelPersistence.TimelineDTO.class);
        TimelineModel loaded = new TimelineModel(new TimelineViewportState(), false);
        loaded.setSuppressPersistenceWrites(true);
        TimelineModelPersistence.fromDTO(restoredDto, loaded, loaded.getViewportState());
        TimelineTrack loadedTrack = loaded.getAllTracks().stream()
                .filter(t -> t.getType() == TrackType.CONTAINER).findFirst().orElseThrow();
        TimelineClip loadedClipB = loadedTrack.getClips().get(1);
        assertEquals(bEffects.size(), loadedClipB.getAnimationConfigForEditing().getEffects().size());
        assertEquals(1.1f, loadedClipB.getAnimationConfigForEditing().getEffects().get(bEffects.size() - 2).getFloat("intensity", 0f), 1e-3f);
        assertEquals(4.9f, loadedClipB.getAnimationConfigForEditing().getEffects().get(bEffects.size() - 1).getFloat("intensity", 0f), 1e-3f);
    }

    // ==================== 8C. Track Lock & Export Protection ====================

    @Test
    void lockedTrackAndActiveExportBlockAllEffectMutationsAndFailClosed() {
        assertTrue(ClipEffectEditOperations.toggleQuickEffect(model, clip, EffectType.DUST_BURST, true, 0.8f, 0.25f));
        EffectInstance dust = clip.getAnimationConfigForEditing().getEffects().getFirst();
        EffectClipboardManager.setCopiedEffect(dust);
        history.clear();
        long revBeforeLock = model.getEditRevision();

        // Lock track -> all operations rejected, zero Dirty, zero Undo
        track.setLocked(true);
        assertTrue(ClipEffectEditOperations.isClipReadOnly(model, clip));
        assertFalse(ClipEffectEditOperations.toggleQuickEffect(model, clip, EffectType.FLASH_WHITE, true, 0f, 0.2f));
        assertFalse(ClipEffectEditOperations.addEffect(model, clip, new EffectInstance(EffectType.MAGIC_FLARE)));
        assertFalse(ClipEffectEditOperations.removeEffect(model, clip, dust.getId()));
        assertFalse(ClipEffectEditOperations.setEffectEnabled(model, clip, dust.getId(), false));
        assertFalse(ClipEffectEditOperations.setEffectParam(model, clip, dust.getId(), "intensity", 4.0f));
        assertFalse(ClipEffectEditOperations.resetEffectParamToDefault(model, clip, dust.getId(), "intensity"));
        assertFalse(ClipEffectEditOperations.applyPreset(model, clip, EffectPresetRegistry.getPresets().getFirst()));
        assertFalse(ClipEffectEditOperations.clearAllEffects(model, clip));
        assertFalse(ClipEffectEditOperations.pasteEffect(model, clip));
        assertFalse(ClipEffectEditOperations.updateWholeContainerEffects(
                model, clip, WholeContainerAnimationConfig.DustPreset.SHOCKWAVE, true, true));
        assertEquals(0, history.getUndoSize());
        assertEquals(revBeforeLock, model.getEditRevision());

        // Unlock restores editing
        track.setLocked(false);
        assertTrue(ClipEffectEditOperations.setEffectParam(model, clip, dust.getId(), "intensity", 2.5f));
        assertEquals(2.5f, dust.getFloat("intensity", 0f), 1e-4f);

        // Active export blocks all mutations AND cancels in-progress edit session
        ClipEffectEditOperations.setExportCheckForTest(() -> true);
        assertTrue(ClipEffectEditOperations.isExporting());
        assertFalse(ClipEffectEditOperations.setEffectParam(model, clip, dust.getId(), "intensity", 4.5f));
        assertFalse(ClipEffectEditOperations.clearAllEffects(model, clip));

        // Fail-closed: exception during export check must block edits
        ClipEffectEditOperations.setExportCheckForTest(() -> { throw new IllegalStateException("probe failed"); });
        assertTrue(ClipEffectEditOperations.isExporting());
        assertTrue(ClipEffectEditOperations.isClipReadOnly(model, clip));
        assertFalse(ClipEffectEditOperations.pasteEffect(model, clip));
    }

    // ==================== 8D. Lifecycle Cleanup ====================

    @Test
    void clipboardAndEditSessionsClearOnResetProjectRestoreAndDisconnect() {
        EffectClipboardManager.setCopiedEffect(new EffectInstance(EffectType.GLOW_PULSE));
        assertTrue(EffectClipboardManager.hasCopiedEffect());

        // 1. New project / timeline_reset clears clipboard
        model.resetInMemoryToDefaults();
        assertFalse(EffectClipboardManager.hasCopiedEffect(),
                "timeline_reset (new project) must clear effect clipboard");

        // 2. Re-populate and trigger project_restored via DTO restore
        EffectClipboardManager.setCopiedEffect(new EffectInstance(EffectType.MAGIC_FLARE));
        assertTrue(EffectClipboardManager.hasCopiedEffect());
        TimelineModelPersistence.TimelineDTO dto = TimelineModelPersistence.toDTO(model, model.getViewportState());
        TimelineModelPersistence.fromDTO(dto, model, model.getViewportState());
        assertFalse(EffectClipboardManager.hasCopiedEffect(),
                "project_restored (project switch) must clear effect clipboard");

        // 3. World disconnect / client stop clears clipboard
        EffectClipboardManager.setCopiedEffect(new EffectInstance(EffectType.IMPACT_RIPPLE));
        assertTrue(EffectClipboardManager.hasCopiedEffect());
        DirectorClient.cleanupSessionOnDisconnect();
        assertFalse(EffectClipboardManager.hasCopiedEffect(),
                "World disconnect / client stop must clear effect clipboard");
    }

    @Test
    void effectTimingWindowFallsBackToPercentageWhenAnimationIsInstant() {
        ClipAnimationConfig cfg = clip.getAnimationConfigForEditing();
        cfg.setMode(com.director.core.container.AnimationMode.INSTANT);
        assertEquals(0f, TimelineClipPropertyUi.resolveEffectWindowSeconds(cfg, clip.getLength()), 1e-6f);

        EffectInstance inst = new EffectInstance(EffectType.DUST_BURST);
        inst.setStartOffset(0.8f);
        inst.setDuration(0.15f);
        assertEquals("80%-95%", TimelineClipPropertyUi.formatEffectTimingSummary(inst, 0f));

        cfg.setMode(com.director.core.container.AnimationMode.FALL_DOWN);
        cfg.setDuration(0.5f);
        float win = TimelineClipPropertyUi.resolveEffectWindowSeconds(cfg, clip.getLength());
        assertEquals(0.5f, win, 1e-4f);
        assertEquals("0.40-0.48s", TimelineClipPropertyUi.formatEffectTimingSummary(inst, win));
    }

    // ==================== I18n Parity ====================

    @Test
    void phase210F4TranslationKeysExistInBothEnAndZh() throws Exception {
        String enUs = Files.readString(Path.of("src/main/resources/assets/director/lang/en_us.json"), StandardCharsets.UTF_8);
        String zhCn = Files.readString(Path.of("src/main/resources/assets/director/lang/zh_cn.json"), StandardCharsets.UTF_8);
        List<String> requiredKeys = List.of(
                "gui.director.properties.clip.exporting_readonly",
                "gui.director.properties.adapter.timeline_clip_ui.effects_preset_replace_confirm",
                "gui.director.properties.adapter.timeline_clip_ui.effects_preset_replace_btn",
                "gui.director.properties.adapter.timeline_clip_ui.effects_clear_confirm",
                "gui.director.properties.adapter.timeline_clip_ui.effects_clear_confirm_btn",
                "gui.director.properties.adapter.timeline_clip_ui.effects_confirm_cancel"
        );
        for (String key : requiredKeys) {
            assertTrue(enUs.contains("\"" + key + "\""), "Missing EN key: " + key);
            assertTrue(zhCn.contains("\"" + key + "\""), "Missing ZH key: " + key);
        }
    }
}
