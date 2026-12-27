# Phase 2.8-G.3.1 — Actor Group Editing Safety, Delete Commands & Selection State Closure

- **Repository**: `Theopote/Director_Mod`
- **Baseline Commit**: `17a8c2d86193634b66de1cacb251ca378a855940`
- **Actor Subsystem Stage Status**:
  - `Phase 2.8-G.1` (Performance Baseline & Stress Fixtures): **PASS / FROZEN**
  - `Phase 2.8-G.2.1` (Prop Timeline Incremental Replay): **PASS / FROZEN**
  - `Phase 2.8-G.2.2` (Asset-Level Revisions & Precise Invalidation): **PASS / FROZEN**
  - `Phase 2.8-G.2.3` (Prop Visual Dirty Checking & DisplayEntity Lifecycle): **PASS / FROZEN** (17/17 in-game verified)
  - `Phase 2.8-G.3.1` (Actor Group Editing Safety & Delete Closure): **Completed (awaiting review & in-game check)**
  - `Phase 2.8-G.3.2` – `G.3.5`: Pending

---

## 1. Pre-Change Call Chains (Before G.3.1)

1. **Timeline Delete Shortcut (Bypassed `ShortcutDispatcher`)**:
   - `ActorGroupTimelineFolders.handleInteraction()` polled `ImGui.isKeyPressed(ImGuiKey.Delete)` directly without checking Timeline window focus, modal popups, or `VideoExportManager.isExporting()`.
   - When `model.getSelectedItems().isEmpty()`, it inspected `PropertyContextService.get().getContextTarget() instanceof ActorGroup` and immediately invoked `deleteGroupFromTimeline(model, live, true)` — **silently deleting the group AND all member actors/tracks without confirmation**, even if the user pressed `Delete` in another panel!
2. **Timeline Right-Click Context Menu**:
   - `ActorGroupTimelineFolders.renderContextMenu()` offered two direct menu items (`confirm_delete_only`, `confirm_delete_with_members`) that executed immediately with no confirmation modal and no locked-member guard.
3. **Properties Panel (`ActorGroupPropertyAdapter`)**:
   - Already had an inline two-step confirmation (`DELETE_GROUP` → `confirm_delete_only` / `confirm_delete_with_members` / `cancel`), routing to `ActorProjectEditing.deleteGroup(...)` and `ActorProjectEditing.deleteGroupWithMembers(...)`, but did not check locked member tracks.
4. **Command Layer (`ActorProjectEditing`)**:
   - `editing(model, registry)` checked `model.isPlaying() || model.isScrubbing()`, but did **not** check `VideoExportManager.isExporting()`.
   - `deleteGroupWithMembers(...)` already preserved members shared with another group, but did **not**:
     - block when any member track was locked (`track.isLocked()`),
     - clear/restore dangling `ActorRelationClip` / `EntityLookAtClip` target UUIDs on surviving tracks,
     - remove preview entities / skin caches / owned editor drafts or prune deleted tracks from `model.getSelectedItems()`.
5. **Exception Handling**:
   - `ActorGroupTimelineFolders.deleteGroupFromTimeline()` caught `IllegalArgumentException` and silently ignored it (`catch (IllegalArgumentException ignored) {}`).

---

## 2. Confirmed Issues & Implemented Fixes

| Priority | Confirmed Issue | Fix & Code Location |
|---|---|---|
| **P0** | Rogue `Delete` polling in `ActorGroupTimelineFolders.handleInteraction()` bypassed Timeline focus and used `PropertyContextService` as delete authority | Removed direct `ImGui.isKeyPressed(Delete)` polling. Routed Delete strictly through `ShortcutDispatcher` → `TimelinePanel.deleteSelected()` → `TimelineRenderer.handleActorKeyCommand("delete")` → `ActorGroupTimelineFolders.handleDeleteCommand(model)`. Added explicit timeline-owned `selectedGroupId` (never inferred from `PropertyContextService`). |
| **P0** | No confirmation modal before destructive group/member deletion | Added unified ImGui modal `##ActorGroupDeleteConfirmModal` (`删除演员组`, showing group name + member count, with **仅删除组** / **删除组及成员** / **取消**, **default focus on 取消**, `Esc` cancels). Both Timeline `Delete` key and Timeline right-click `删除演员组...` open this same modal. Single group keyframe deletion remains immediate without modal. |
| **P0** | `ActorProjectEditing` lacked video-export guard and member track lock protection | `ActorProjectEditing.editing()` now blocks when `VideoExportManager.getInstance().isExporting()`. Added `ActorProjectEditing.hasLockedMemberTrack(...)` (muted != locked). `deleteGroupWithMembers(...)` rejects atomically (before `TimelineCommandBridge.execute`, 0 partial delete, 0 Undo record, 0 dirty state) if any exclusive member track is locked — and re-validates on Redo. Both confirmation modal and `ActorGroupPropertyAdapter` disable `删除组及成员` with a concise warning when locked. |
| **P0** | `deleteGroupWithMembers` left dangling `FOLLOW`/`LOOK_AT` UUIDs, preview entities, and selection items | `ActorProjectEditing.deleteGroupWithMembers(...)` now atomically clears & Undo-restores dangling `ActorRelationClip` and `EntityLookAtClip` target UUIDs on surviving tracks, prunes deleted tracks/clips from `model.getSelectedItems()`, removes preview entities (`ActorPreviewManager`), invalidates skins (`ActorSkinTextureManager`), and cancels owned editor drafts (`ActorDeletionService.cancelEditingSideEffectsOwnedBy`). Shared actors and shared `AnimationAsset`s are preserved untouched. |
| **P1** | Selection / isolation / drag / gizmo cleanup & silent exception swallowing | `executeDeleteGroup(...)` clears `isolatedGroupId`, `selectedGroupId`, `selectedKeyframeGroupId`, `contextMenuGroupId`, `activeDrag`, `uiSelection`, `ActorGizmoController`, and `PropertyContextService` **only** inside the command execute callback (never on cancel/rejection). `IllegalArgumentException` surfaces concise error feedback & logs once at `WARN`; unexpected `RuntimeException` logs at `ERROR` and is never silently swallowed. |

---

## 3. Modified & Added Files

| File | Change | Summary |
|---|---|---|
| `src/main/java/com/director/ui/actor/ActorProjectEditing.java` | Modified | Added `VideoExportManager.isExporting()` guard, `hasLockedMemberTrack(...)`, atomic lock rejection on execute & redo, dangling relation/look-at cleanup & Undo restore, preview/skin/draft/selection cleanup. |
| `src/main/java/com/director/ui/timeline/render/ActorGroupTimelineFolders.java` | Modified | Explicit `selectedGroupId`, `handleDeleteCommand(...)` with full context guards, unified `renderDeleteConfirmModal(...)` (Cancel default focus, lock warning), structured error handling, null-safe `DirectorServices.isInitialized()` cleanup. |
| `src/main/java/com/director/ui/timeline/render/TimelineRenderer.java` | Modified | Routed `handleActorKeyCommand("delete")` to `actorGroupFolders.handleDeleteCommand(model)`. |
| `src/main/java/com/director/ui/properties/adapters/ActorGroupPropertyAdapter.java` | Modified | Added `hasLockedMemberTrack` check & tooltip disabling `删除组及成员` when a member track is locked. |
| `src/main/resources/assets/director/lang/zh_cn.json` & `en_us.json` | Modified | Added 4 bilingual keys (`menu_delete`, `delete_confirm_title`, `delete_confirm_body`, `delete_locked_warning`). |
| `src/test/java/com/director/ui/timeline/render/Phase28G31ActorGroupEditingSafetyTest.java` | Added | 8 test methods covering all 16 required scenarios (T01–T16) through real production command paths. |
| `docs/reviews/phase-2.8-g.3.1-actor-group-editing-safety.md` | Added | This review & delivery report. |

---

## 4. Automated Test & Build Results

### Targeted Suite (`Phase28G31ActorGroupEditingSafetyTest` + `*ActorGroup*`)
- Command: `.\gradlew.bat test --tests "com.director.ui.timeline.render.Phase28G31ActorGroupEditingSafetyTest" --tests "*ActorGroup*" --rerun-tasks`
- Result: **64/64 PASS** (`BUILD SUCCESSFUL in 16s`), covering T01–T16:
  - `T01`: Delete group only preserves members/tracks/clips + Undo/Redo
  - `T02` & `T15`: Delete group + members cleans exclusive tracks & dangling `FOLLOW`/`LOOK_AT` refs while preserving shared members and shared `AnimationAsset`s
  - `T03`: Cancel confirmation leaves project & selection untouched (0 Undo records)
  - `T04`, `T05`, `T13`: Locked member blocks destructive delete atomically (0 partial delete, 0 Undo); muted != locked allows normal deletion
  - `T06`, `T07`, `T08`, `T10`: Guards for playing, scrubbing, exporting, non-timeline focus, `PropertyContextService`-only, text input, active modal, and single-consumption confirmation
  - `T09`: Deleting a selected group keyframe removes only the keyframe without deleting the group
  - `T11`, `T12`, `T16`: Atomic single-step Undo/Redo, zero dangling selection/isolation/gizmo references, 5× repeated Undo/Redo with zero duplicate registrations
  - `T14`: `ActorRegistryPersistence.saveToFile` / `loadFromFile` round-trip consistency

### Full Regression Build
- Command: `.\gradlew.bat --no-daemon test build --rerun-tasks`
- Result: **`BUILD SUCCESSFUL in 2m 41s`**
- JUnit XML Tally: **`suites=568, total=3,895, passed=3,891, failures=0, errors=0, skipped=4`** (`+8` new G.3.1 test methods vs G.2.3's `3,887`; 4 pre-existing skipped external/FFmpeg tests).

---

## 5. Open / Deferred Items
- `ActorGroupPropertyAdapter` keeps its existing inline confirmation row (now lock-aware) rather than duplicating a modal; both entry points share the exact same `ActorProjectEditing` command layer and lock semantics.
- `Phase 2.8-G.3.2` (real actor rendering vs editor chrome boundary, including Iris overlay pipeline fallback audit) is intentionally deferred to the next sub-phase.

---

## 6. `MANUAL_REQUIRED` — In-Game Verification Checklist
- [ ] **Timeline Delete confirmation**: Select an ActorGroup row on the Timeline and press `Delete` → opens `删除演员组` modal with `取消` focused by default; pressing `Enter` or `Esc` cancels without modifying the project.
- [ ] **Non-timeline focus safety**: Inspect an ActorGroup in Properties, then click in another panel or type in a text box and press `Delete` → ActorGroup is **not** deleted.
- [ ] **Right-click menu**: Right-click an ActorGroup row → `删除演员组...` opens the same confirmation modal; verify both `仅删除组` (members remain) and `删除组及成员` (members + tracks removed, single `Ctrl+Z` restores all).
- [ ] **Locked member protection**: Lock one member track inside a group → `删除组及成员` is disabled with lock warning, while `仅删除组` remains available; muting a member track does not block deletion.
- [ ] **Group keyframe vs group delete**: Select a group keyframe diamond and press `Delete` → removes only that keyframe without opening the group delete modal.
