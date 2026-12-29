package com.director.lighting;

import com.director.timeline.model.TimelineModel;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * Phase 2.10-E.2 (E2-02 / E2-03): Pure, authoritative resolver for lighting search-filter selection scope
 * and single/same-group/cross-group visibility rules.
 * <p>
 * Strictly distinguishes search-filter hiding from group collapsing, timeline mute, or world visibility.
 */
public final class LightSelectionScope {

    public enum GroupSelectionMode {
        NONE,
        SINGLE_UNGROUPED,
        SINGLE_GROUPED,
        MULTI_SAME_GROUP,
        MULTI_CROSS_GROUP
    }

    public record GroupSelectionInfo(
            GroupSelectionMode mode,
            String commonGroup,
            boolean groupLocked,
            int selectedCount,
            int totalGroupMembers
    ) {
        public boolean showsGroupSettings() {
            return mode == GroupSelectionMode.SINGLE_GROUPED || mode == GroupSelectionMode.MULTI_SAME_GROUP;
        }
    }

    public record SelectionScope(
            String normalizedQuery,
            List<PointLight> allSelected,
            List<PointLight> visibleSelected,
            List<PointLight> hiddenSelected
    ) {
        public boolean hasActiveFilter() {
            return normalizedQuery != null && !normalizedQuery.isEmpty();
        }

        public boolean hasHiddenSelected() {
            return !hiddenSelected.isEmpty();
        }

        public Set<UUID> visibleSelectedIds() {
            Set<UUID> ids = new LinkedHashSet<>();
            for (PointLight l : visibleSelected) ids.add(l.id());
            return ids;
        }

        public Set<UUID> allSelectedIds() {
            Set<UUID> ids = new LinkedHashSet<>();
            for (PointLight l : allSelected) ids.add(l.id());
            return ids;
        }

        /**
         * Returns the safe batch operation targets: when hidden selected lights exist and the user has NOT
         * explicitly opted in to include hidden targets, returns only {@link #visibleSelected}.
         */
        public List<PointLight> effectiveBatchTargets(boolean includeHiddenConfirmed) {
            return (hasHiddenSelected() && !includeHiddenConfirmed) ? visibleSelected : allSelected;
        }

        public Set<UUID> effectiveBatchTargetIds(boolean includeHiddenConfirmed) {
            return (hasHiddenSelected() && !includeHiddenConfirmed) ? visibleSelectedIds() : allSelectedIds();
        }

        public Set<UUID> hiddenSelectedIds() {
            Set<UUID> ids = new LinkedHashSet<>();
            for (PointLight l : hiddenSelected) ids.add(l.id());
            return ids;
        }
    }

    /**
     * Phase 2.10-E.3 (E2-R01): Scoped authorization for including search-hidden selected lights in a batch operation.
     * Binds authorization to {@code (TimelineModel, normalizedQuery, allSelectedIds, hiddenSelectedIds)} so any change
     * in project, search query, selection, deletion, or hidden set automatically invalidates stale authorization.
     * Clearing or checking authorization never mutates project data, Dirty state, or Undo history.
     */
    public static final class HiddenTargetAuthorization {
        private TimelineModel model;
        private String query;
        private Set<UUID> selectedIds;
        private Set<UUID> hiddenIds;
        private boolean authorized;

        public boolean isAuthorizedFor(TimelineModel model, SelectionScope scope) {
            if (!authorized) return false;
            if (model == null || scope == null || !scope.hasHiddenSelected()) {
                clear();
                return false;
            }
            if (this.model != model
                    || !java.util.Objects.equals(this.query, scope.normalizedQuery())
                    || !java.util.Objects.equals(this.selectedIds, scope.allSelectedIds())
                    || !java.util.Objects.equals(this.hiddenIds, scope.hiddenSelectedIds())) {
                clear();
                return false;
            }
            return true;
        }

        public void setAuthorized(TimelineModel model, SelectionScope scope, boolean enabled) {
            if (!enabled || model == null || scope == null || !scope.hasHiddenSelected()) {
                clear();
                return;
            }
            this.model = model;
            this.query = scope.normalizedQuery();
            this.selectedIds = Set.copyOf(scope.allSelectedIds());
            this.hiddenIds = Set.copyOf(scope.hiddenSelectedIds());
            this.authorized = true;
        }

        public void clear() {
            this.model = null;
            this.query = null;
            this.selectedIds = null;
            this.hiddenIds = null;
            this.authorized = false;
        }
    }

    private LightSelectionScope() {}

    public static String normalizeQuery(String rawQuery) {
        return rawQuery == null ? "" : rawQuery.strip().toLowerCase(Locale.ROOT);
    }

    public static boolean matchesSearch(PointLight light, String rawQuery) {
        if (light == null) return false;
        String query = normalizeQuery(rawQuery);
        if (query.isEmpty()) return true;
        return (light.name() + " " + light.group()).toLowerCase(Locale.ROOT).contains(query);
    }

    public static SelectionScope resolve(TimelineModel model, Collection<UUID> selectedIds, String rawQuery) {
        String query = normalizeQuery(rawQuery);
        if (model == null || selectedIds == null || selectedIds.isEmpty()) {
            return new SelectionScope(query, List.of(), List.of(), List.of());
        }
        List<PointLight> all = new ArrayList<>();
        List<PointLight> visible = new ArrayList<>();
        List<PointLight> hidden = new ArrayList<>();
        Set<UUID> seen = new LinkedHashSet<>();
        for (UUID id : selectedIds) {
            if (id == null || !seen.add(id)) continue;
            PointLight light = model.getPointLight(id);
            if (light == null) continue;
            all.add(light);
            if (matchesSearch(light, query)) {
                visible.add(light);
            } else {
                hidden.add(light);
            }
        }
        return new SelectionScope(query, List.copyOf(all), List.copyOf(visible), List.copyOf(hidden));
    }

    public static GroupSelectionInfo resolveGroupSelection(TimelineModel model, List<PointLight> selectedLights) {
        if (model == null || selectedLights == null || selectedLights.isEmpty()) {
            return new GroupSelectionInfo(GroupSelectionMode.NONE, "", false, 0, 0);
        }
        if (selectedLights.size() == 1) {
            PointLight only = selectedLights.getFirst();
            if (only.group().isEmpty()) {
                return new GroupSelectionInfo(GroupSelectionMode.SINGLE_UNGROUPED, "", false, 1, 0);
            }
            int members = countGroupMembers(model, only.group());
            boolean locked = LightEditContext.isGroupLocked(model, only.group());
            return new GroupSelectionInfo(GroupSelectionMode.SINGLE_GROUPED, only.group(), locked, 1, members);
        }
        String firstGroup = selectedLights.getFirst().group();
        boolean allSameNonEmpty = !firstGroup.isEmpty();
        if (allSameNonEmpty) {
            for (int i = 1; i < selectedLights.size(); i++) {
                if (!firstGroup.equals(selectedLights.get(i).group())) {
                    allSameNonEmpty = false;
                    break;
                }
            }
        }
        if (allSameNonEmpty) {
            int members = countGroupMembers(model, firstGroup);
            boolean locked = LightEditContext.isGroupLocked(model, firstGroup);
            return new GroupSelectionInfo(
                    GroupSelectionMode.MULTI_SAME_GROUP, firstGroup, locked, selectedLights.size(), members);
        }
        return new GroupSelectionInfo(GroupSelectionMode.MULTI_CROSS_GROUP, "", false, selectedLights.size(), 0);
    }

    public static int countGroupMembers(TimelineModel model, String groupName) {
        if (model == null || groupName == null || groupName.isEmpty()) return 0;
        int count = 0;
        for (PointLight l : model.getPointLights()) {
            if (groupName.equals(l.group())) count++;
        }
        return count;
    }
}
