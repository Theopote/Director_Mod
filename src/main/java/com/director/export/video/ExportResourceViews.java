package com.director.export.video;

import java.util.Map;

/** Lookup overlay owned by one export session; never replaces the editor's registries. */
public final class ExportResourceViews implements AutoCloseable {
    private static volatile ExportResourceViews active;
    private final Map<Class<?>, Object> resources;

    private ExportResourceViews(Map<Class<?>, Object> resources) {
        this.resources = Map.copyOf(resources);
    }

    public static <T> T resolve(Class<T> type, T editorResource) {
        var view = active;
        Object resource = view == null ? null : view.resources.get(type);
        return resource == null ? editorResource : type.cast(resource);
    }

    static synchronized ExportResourceViews install(Map<Class<?>, Object> resources) {
        if (active != null) throw new IllegalStateException("An export resource view is already installed");
        var view = new ExportResourceViews(resources);
        active = view;
        return view;
    }

    @Override public void close() {
        synchronized (ExportResourceViews.class) {
            if (active == this) active = null;
        }
    }
}
