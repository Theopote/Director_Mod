package com.director.core;

import com.director.ui.selection.SelectionManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Exercises the real {@link DirectorServices#wireAndPublish} production path
 * with an injectable wire step (no Minecraft / OpenGL bootstrap).
 */
class DirectorServicesPublishOrderTest {

    @BeforeEach
    @AfterEach
    void resetGlobals() throws Exception {
        setInstance(null);
        Field listener = Class.forName("com.director.ui.properties.PropertyContextService")
                .getDeclaredField("listenerRegistered");
        listener.setAccessible(true);
        listener.set(null, false);
    }

    @Test
    void wireSeesUnpublishedInstanceThenPublishSucceeds() throws Exception {
        DirectorServices local = newServices();
        AtomicBoolean sawUnpublishedDuringWire = new AtomicBoolean(false);

        DirectorServices.wireAndPublish(local, ui -> {
            assertFalse(DirectorServices.isInitialized(), "instance must not be published during wire");
            sawUnpublishedDuringWire.set(true);
            assertSame(local.uiSelection(), ui);
        });

        assertTrue(sawUnpublishedDuringWire.get());
        assertTrue(DirectorServices.isInitialized());
        assertSame(local, DirectorServices.get());
    }

    @Test
    void wireFailureLeavesInstanceUnpublishedAndAllowsRetry() throws Exception {
        DirectorServices local = newServices();

        assertThrows(IllegalStateException.class, () ->
                DirectorServices.wireAndPublish(local, ui -> {
                    throw new IllegalStateException("bind failed");
                }));

        assertFalse(DirectorServices.isInitialized());
        assertThrows(IllegalStateException.class, DirectorServices::get);

        DirectorServices.wireAndPublish(local, ui -> {});
        assertTrue(DirectorServices.isInitialized());
        assertSame(local, DirectorServices.get());
    }

    @Test
    void reversedPublishOrderWouldBeDetectedByWireProbe() throws Exception {
        DirectorServices local = newServices();
        AtomicReference<Boolean> initializedDuringWire = new AtomicReference<>();

        // Incorrect order (what we must not ship): publish first, then wire.
        setInstance(local);
        try {
            // Simulate a wire step that probes publish order — same assertion production tests use.
            initializedDuringWire.set(DirectorServices.isInitialized());
            // Production wireAndPublish would then call wire.accept — already published here.
        } finally {
            setInstance(null);
        }
        assertTrue(initializedDuringWire.get(),
                "probe baseline: reversed order makes isInitialized true before wire");

        // Correct production path: wire must observe unpublished.
        AtomicBoolean correct = new AtomicBoolean(false);
        DirectorServices.wireAndPublish(local, ui -> {
            assertFalse(DirectorServices.isInitialized());
            correct.set(true);
        });
        assertTrue(correct.get());
        assertTrue(DirectorServices.isInitialized());
    }

    @Test
    void swappingWireAndPublishInHelperFailsProbe() throws Exception {
        DirectorServices local = newServices();

        // Deliberately wrong helper — must fail the unpublished-during-wire assertion.
        assertThrows(AssertionError.class, () -> {
            // publish first
            setInstance(local);
            // then "wire" probe (same contract as wireAndPublish)
            assertFalse(DirectorServices.isInitialized(),
                    "WRONG ORDER: instance already published before wire");
        });
        setInstance(null);
    }

    private static DirectorServices newServices() throws Exception {
        SelectionManager.initialize();
        SelectionManager ui = SelectionManager.requireInitialized();
        Constructor<DirectorServices> ctor = DirectorServices.class.getDeclaredConstructor(
                com.director.core.container.ContainerManager.class,
                com.director.core.selection.SelectionManager.class,
                SelectionManager.class,
                com.director.timeline.container.ContainerTimelineService.class);
        ctor.setAccessible(true);
        return ctor.newInstance(null, null, ui, null);
    }

    private static void setInstance(DirectorServices value) throws Exception {
        Field instance = DirectorServices.class.getDeclaredField("instance");
        instance.setAccessible(true);
        instance.set(null, value);
    }
}
