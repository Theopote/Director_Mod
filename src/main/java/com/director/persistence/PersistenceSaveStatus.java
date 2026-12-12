package com.director.persistence;

import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Latched save results for the status bar.
 * A skipped save must not call either report method. A success clears only the same source.
 */
public final class PersistenceSaveStatus {
    public enum Domain { TIMELINE, ACTOR, CONTAINER, ANIMATION }

    public static final String SOURCE_TIMELINE = "timeline";
    public static final String SOURCE_ACTOR_REGISTRY = "actor-registry";
    public static final String SOURCE_ACTOR_PATHS = "actor-paths";
    public static final String SOURCE_CONTAINER = "container";
    public static final String SOURCE_ANIMATION = "animation-assets";
    public static final String SOURCE_RIG = "custom-rigs";
    public static final String SOURCE_MODEL = "custom-models";

    public record Failure(Domain domain, String source, String detail, String path, Instant failedAt) {}

    private static final class Cell {
        final ConcurrentHashMap<String, Failure> latched = new ConcurrentHashMap<>();
        final AtomicReference<Instant> lastSuccess = new AtomicReference<>();
    }

    private static final ConcurrentHashMap<Domain, Cell> CELLS = new ConcurrentHashMap<>();

    private PersistenceSaveStatus() {}

    public static void reportSuccess(Domain domain, String source) {
        if (domain == null || source == null || source.isBlank()) return;
        Cell cell = cell(domain);
        cell.latched.remove(source);
        cell.lastSuccess.set(Instant.now());
    }

    public static void reportFailure(Domain domain, String source, String detail, Path path) {
        if (domain == null || source == null || source.isBlank()) return;
        String shownPath = path == null ? null : path.toAbsolutePath().normalize().toString();
        cell(domain).latched.put(source, new Failure(domain, source, detail, shownPath, Instant.now()));
    }

    /** Clears the red latch for one cell. It does not count as a successful save. */
    public static void dismiss(Domain domain) {
        if (domain != null) cell(domain).latched.clear();
    }

    public static boolean hasFailure(Domain domain) {
        return domain != null && !cell(domain).latched.isEmpty();
    }

    public static boolean hasSaveFailure() {
        for (Domain domain : Domain.values()) {
            if (hasFailure(domain)) return true;
        }
        return false;
    }

    public static List<Failure> failures(Domain domain) {
        if (domain == null) return List.of();
        return List.copyOf(cell(domain).latched.values());
    }

    public static List<Failure> failures() {
        List<Failure> all = new ArrayList<>();
        for (Domain domain : Domain.values()) all.addAll(failures(domain));
        return all;
    }

    public static Instant lastSuccess(Domain domain) {
        return domain == null ? null : cell(domain).lastSuccess.get();
    }

    public static void resetForTests() {
        CELLS.clear();
    }

    private static Cell cell(Domain domain) {
        return CELLS.computeIfAbsent(domain, ignored -> new Cell());
    }
}
