package com.director.ui.panels;

import com.director.core.DirectorServices;
import com.director.actor.ActorRegistry;
import com.director.actor.ActorRegistryManager;
import com.director.i18n.ActorPropertyAdapterI18n;
import com.director.i18n.DirectorLang;
import com.director.ui.actor.path.ActorPathLibraryPanel;
import com.director.ui.actor.ActorSelectorPanel;
import com.director.ui.properties.IPropertyAdapter;
import com.director.ui.properties.PropertyAdapterRegistry;
import com.director.ui.PanelId;
import com.director.ui.PanelWindows;
import com.director.ui.aware.ICommandsAware;
import com.director.ui.commands.UICommandFacade;
import com.director.timeline.model.TimelineModel;
import imgui.ImGui;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class ActorsPanel extends AbstractPanel implements ICommandsAware {

    public static final String PANEL_NAME = PanelId.ACTORS;
    private static final Logger LOGGER = LoggerFactory.getLogger(ActorsPanel.class);
    private static final String ACTOR_PROJECT_MARKER = "ACTOR_PROJECT";
    /** Pose tool / property shortcuts request the Animation tab without embedding a second library. */
    private static boolean preferAnimationTab;
    /** Set by UIPanelManager so library jumps can open a closed Actors panel. */
    private static UICommandFacade commands;

    private final imgui.type.ImString diagnosticSearch = new imgui.type.ImString(128);
    private final imgui.type.ImBoolean hiddenOnly = new imgui.type.ImBoolean(false);
    private java.util.List<com.director.actor.query.ActorProjectDiagnostics.Issue> projectIssues = java.util.List.of();
    private TimelineModel diagnosticModel;
    private boolean projectScanned;
    private ActorSelectorPanel actorSelectorPanel;
    private final ActorPathLibraryPanel actorPathLibraryPanel = new ActorPathLibraryPanel();

    @Override
    public String getPanelName() {
        return PANEL_NAME;
    }

    @Override
    public String getWindowName() {
        return PanelWindows.actors();
    }

    @Override
    public int getPriority() {
        return 145;
    }

    @Override
    public void setCommands(UICommandFacade facade) {
        commands = facade;
    }

    /**
     * Open the Actors panel Animation tab (shared library entry for pose tool shortcuts).
     * Ensures the panel is visible when the UI command facade is available.
     */
    public static void requestAnimationTab() {
        com.director.ui.actor.pose.ActorAnimationAssetPanel.showLibrary();
        preferAnimationTab = true;
        if (commands != null) {
            try {
                commands.view().showPanel(PanelId.ACTORS);
            } catch (RuntimeException ignored) {
                // Headless / early init: tab flag still consumed on next Actors render.
            }
        }
    }

    /** Test / diagnostics: whether the next Animation tab render will force-select. */
    public static boolean isAnimationTabRequested() {
        return preferAnimationTab;
    }

    /** Test helper: drop a pending tab request without rendering. */
    public static void clearAnimationTabRequest() {
        preferAnimationTab = false;
    }

    @Override
    protected void doRender() {
        if (ImGui.beginTabBar("##actorPanelTabs")) {
            int animFlags = 0;
            if (preferAnimationTab) {
                animFlags = imgui.flag.ImGuiTabItemFlags.SetSelected;
                preferAnimationTab = false;
            }
            if (ImGui.beginTabItem(ActorPropertyAdapterI18n.tr("gui.director.actor.panel.tab_actors"))) {
                renderActorProjectSection();
                ImGui.endTabItem();
            }
            if (ImGui.beginTabItem(ActorPropertyAdapterI18n.tr("gui.director.actor.panel.tab_animation"), animFlags)) {
                renderAnimationWorkbenchSection();
                ImGui.endTabItem();
            }
            if (ImGui.beginTabItem(ActorPropertyAdapterI18n.tr("gui.director.actor.panel.tab_paths"))) {
                actorPathLibraryPanel.render();
                ImGui.endTabItem();
            }
            String diagTabLabel = (projectScanned && !projectIssues.isEmpty())
                    ? diagnosticText("tab") + " (" + projectIssues.size() + ")###actorDiagTab"
                    : diagnosticText("tab") + "###actorDiagTab";
            if (ImGui.beginTabItem(diagTabLabel)) {
                renderSceneDiagnostics();
                ImGui.endTabItem();
            }
            ImGui.endTabBar();
        }
    }

    private void renderAnimationWorkbenchSection() {
        var model = DirectorServices.get().containerTimeline().getTimelineModel();
        if (model == null) {
            ImGui.textDisabled(diagnosticText("no_model"));
            return;
        }
        com.director.ui.actor.pose.ActorAnimationAssetPanel.renderInTab(model,animationActorId());
    }

    public static java.util.UUID animationActorId() {
        java.util.UUID selectedActorId = null;
        Object sel = DirectorServices.get().uiSelection().getCurrentSelection();
        if (sel instanceof com.director.timeline.model.TimelineClip clip) sel=clip.getParentTrack();
        if (sel instanceof com.director.actor.Actor actor) {
            selectedActorId = actor.getActorId();
        } else if (sel instanceof com.director.timeline.model.TimelineTrack track
                && track.getActorTrackPayload() != null
                && track.getActorTrackPayload().getActorRef() != null) {
            selectedActorId = track.getActorTrackPayload().getActorRef().getActorId();
        }
        return selectedActorId;
    }

    private static String diagnosticText(String key) {
        return ActorPropertyAdapterI18n.tr("gui.director.actor.scene_diagnostics." + key);
    }
    private void renderSceneDiagnostics() {
        var model = DirectorServices.get().containerTimeline().getTimelineModel();
        if (model == null) { ImGui.textDisabled(diagnosticText("no_model")); return; }
        if (diagnosticModel != model) { diagnosticModel = model; projectIssues = java.util.List.of(); projectScanned = false; }

        // 顶部固定控制条：扫描 + 仅看隐藏 + 帮助提示
        if (ImGui.button(diagnosticText("scan"), 0, com.director.ui.theme.UITheme.Spacing.BUTTON_HEIGHT)) {
            projectIssues = com.director.actor.query.ActorProjectDiagnostics.scan(model, ActorRegistryManager.getInstance());
            projectScanned = true;
        }
        ImGui.sameLine();
        ImGui.checkbox(diagnosticText("hidden_only"), hiddenOnly);
        ImGui.sameLine();
        ImGui.textDisabled("(?)");
        if (ImGui.isItemHovered()) {
            ImGui.beginTooltip();
            ImGui.pushTextWrapPos(ImGui.getFontSize() * 22f);
            ImGui.textWrapped(diagnosticText("scope"));
            ImGui.popTextWrapPos();
            ImGui.endTooltip();
        }

        // 搜索框 + 一键清空
        boolean hasQuery = !diagnosticSearch.get().isEmpty();
        float btnSize = com.director.ui.theme.UITheme.Spacing.BUTTON_HEIGHT;
        float searchW = hasQuery
                ? Math.max(40f, ImGui.getContentRegionAvailX() - btnSize - ImGui.getStyle().getItemSpacing().x)
                : -1f;
        ImGui.setNextItemWidth(searchW);
        ImGui.inputTextWithHint("##actorDiagSearch", diagnosticText("search"), diagnosticSearch);
        if (hasQuery) {
            ImGui.sameLine();
            if (ImGui.button(com.director.ui.theme.Icons.CLOSE + "##clearDiagSearch", btnSize, btnSize)) {
                diagnosticSearch.set("");
            }
            if (ImGui.isItemHovered()) ImGui.setTooltip(diagnosticText("clear_search"));
        }
        ImGui.separator();

        String query = diagnosticSearch.get().strip().toLowerCase(java.util.Locale.ROOT);
        // 独立滚动结果区，避免问题较多时把顶部扫描与搜索栏顶出视野
        if (ImGui.beginChild("actorDiagResults", 0, 0, true)) {
            try {
                if (projectScanned) {
                    ImGui.textDisabled(diagnosticText("scan_scope"));
                    if (projectIssues.isEmpty()) {
                        com.director.ui.theme.UITheme.colored(com.director.ui.theme.UITheme.Semantic.SUCCESS, diagnosticText("scan_clear"));
                    } else {
                        for (var issue : projectIssues) {
                            boolean notice = issue.reason() == com.director.actor.query.ActorProjectDiagnostics.Reason.FORMAT_V2_WORLD_ASSET_SCOPE;
                            String reasonText = diagnosticText(issue.reason().name().toLowerCase(java.util.Locale.ROOT));
                            String label = issue.track() == null
                                    ? (notice ? diagnosticText("asset_scope") : diagnosticText("project"))
                                    : issue.track().getName() + (issue.clip() == null ? "" : " · " + issue.clip().getName());
                            if (!query.isEmpty() && !(label + " " + reasonText + " " + issue.reference())
                                    .toLowerCase(java.util.Locale.ROOT).contains(query)) continue;
                            ImGui.pushID("audit:" + System.identityHashCode(issue.track()) + ":" + issue.reason() + ":" + issue.reference() + ":" + (issue.clip() == null ? "track" : issue.clip().getId()));
                            com.director.ui.theme.UITheme.colored(
                                    notice ? com.director.ui.theme.UITheme.Semantic.WARNING
                                            : com.director.ui.theme.UITheme.Semantic.DANGER,
                                    label
                            );
                            ImGui.textWrapped(reasonText + " · " + issue.reference());
                            if (issue.track() != null && model.getAllTracks().contains(issue.track())
                                    && ImGui.smallButton(diagnosticText("inspect_track"))) {
                                model.selectItem(issue.track(), false);
                                DirectorServices.get().uiSelection().setCurrentSelection(issue.track());
                                com.director.ui.properties.PropertyContextService.get().onTimelineSelectionChanged(issue.track());
                            }
                            var wrapper = issue.currentWrapper(model);
                            if (wrapper != null) {
                                ImGui.sameLine();
                                if (ImGui.smallButton(diagnosticText("inspect_clip"))) {
                                    model.selectItem(wrapper, false);
                                    DirectorServices.get().uiSelection().selectClip(issue.clip());
                                    com.director.ui.properties.PropertyContextService.get().onTimelineSelectionChanged(wrapper);
                                }
                            }
                            ImGui.separator();
                            ImGui.popID();
                        }
                    }
                }

                var tracks = model.getAllTracks().stream().filter(t -> t.getActorTrackPayload() != null
                        && t.getActorTrackPayload().getActorRef() != null && !t.isMuted()).toList();
                int count = 0;
                for (var actor : ActorRegistryManager.getInstance().getAllActors()) {
                    var issues = com.director.actor.runtime.ActorRuntimeController.getInstance().diagnostics()
                            .current(actor.getActorId(), model.getCurrentTime(), tracks);
                    for (var issue : issues) {
                        String reason = issue.reason() == null ? issue.message() : ActorPropertyAdapterI18n.tr(issue.reason().translationKey());
                        if (hiddenOnly.get() && !issue.hidden()) continue;
                        if (!(actor.getName() + " " + reason).toLowerCase(java.util.Locale.ROOT).contains(query)) continue;
                        ImGui.pushID(actor.getActorId() + ":" + count++);
                        int badgeColor = issue.hidden()
                                ? com.director.ui.theme.UITheme.Semantic.DANGER
                                : com.director.ui.theme.UITheme.Semantic.WARNING;
                        com.director.ui.theme.UITheme.colored(
                                badgeColor,
                                actor.getName() + " · " + ActorPropertyAdapterI18n.tr("gui.director.actor.diagnostics." + (issue.hidden() ? "hidden" : "limited"))
                        );
                        ImGui.textWrapped(reason);
                        if (issue.track() instanceof com.director.timeline.model.TimelineTrack track)
                            ImGui.textDisabled(track.getName() + String.format(" · %.2f s", issue.sampleTime()));
                        if (ImGui.smallButton(diagnosticText("inspect"))) {
                            com.director.ui.actor.selection.ActorSelectionHub.selectActor(actor.getActorId());
                            com.director.ui.properties.PropertyContextService.get().inspectActorObject(actor);
                        }
                        ImGui.separator();
                        ImGui.popID();
                    }
                }
                if (count == 0) ImGui.textDisabled(diagnosticText("empty"));
            } finally {
                ImGui.endChild();
            }
        }
    }

    private void renderActorProjectSection() {
        IPropertyAdapter<Object> adapter = PropertyAdapterRegistry.getAdapterFor(ACTOR_PROJECT_MARKER);
        if (adapter != null && adapter.supports(ACTOR_PROJECT_MARKER)) {
            try {
                if (adapter.renderProperties(ACTOR_PROJECT_MARKER)) {
                    var model = DirectorServices.get().containerTimeline().getTimelineModel();
                    if (model != null) model.markDirty();
                }
            } catch (Exception e) {
                LOGGER.error("[ActorsPanel] Failed to render actor panel", e);
                ImGui.textDisabled(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Project.PANEL_RENDER_ERROR));
            }
        } else {
            ensureActorSelectorInitialized();
            if (actorSelectorPanel == null) {
                ImGui.textDisabled(ActorPropertyAdapterI18n.tr(DirectorLang.Properties.AdapterActor.Project.TIMELINE_NOT_READY));
            } else {
                actorSelectorPanel.render();
            }
        }


    }

    private void ensureActorSelectorInitialized() {
        if (actorSelectorPanel != null) {
            return;
        }

        TimelineModel timelineModel = DirectorServices.get().containerTimeline().getTimelineModel();
        if (timelineModel == null) {
            return;
        }

        ActorRegistry actorRegistry = ActorRegistryManager.getInstance();
        actorSelectorPanel = new ActorSelectorPanel(actorRegistry, timelineModel);
        LOGGER.debug("[ActorsPanel] ActorSelectorPanel initialized");
    }
}
