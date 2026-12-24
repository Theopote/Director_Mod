package com.director.actor.asset.project;

import java.util.Objects;

/** Dedup key: kind + id (same id across kinds never collide). */
public record ProjectAssetRef(ProjectAssetKind kind, String id) {
    public ProjectAssetRef {
        Objects.requireNonNull(kind, "kind");
        if (id == null || id.isBlank()) throw new IllegalArgumentException("asset id must not be blank");
        id = id.trim();
    }

    public String stableKey() {
        return kind.name() + ":" + id;
    }
}
