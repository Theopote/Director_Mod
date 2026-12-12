package com.director.persistence;

import com.director.timeline.model.TimelineModel;
import com.director.timeline.model.TimelineViewportState;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PersistenceSaveStatusTest {
    @AfterEach
    void reset() {
        PersistenceSaveStatus.resetForTests();
    }

    @Test void anotherDomainsSuccessDoesNotClearALatchedFailure() {
        PersistenceSaveStatus.reportFailure(PersistenceSaveStatus.Domain.ANIMATION,
                PersistenceSaveStatus.SOURCE_ANIMATION, "read only", Path.of("animation.json"));
        PersistenceSaveStatus.reportSuccess(PersistenceSaveStatus.Domain.TIMELINE,
                PersistenceSaveStatus.SOURCE_TIMELINE);
        PersistenceSaveStatus.reportSuccess(PersistenceSaveStatus.Domain.ANIMATION,
                PersistenceSaveStatus.SOURCE_RIG);

        assertTrue(PersistenceSaveStatus.hasFailure(PersistenceSaveStatus.Domain.ANIMATION));
        assertFalse(PersistenceSaveStatus.hasFailure(PersistenceSaveStatus.Domain.TIMELINE));
        assertEquals(1, PersistenceSaveStatus.failures(PersistenceSaveStatus.Domain.ANIMATION).size());
        assertEquals(PersistenceSaveStatus.SOURCE_ANIMATION,
                PersistenceSaveStatus.failures(PersistenceSaveStatus.Domain.ANIMATION).getFirst().source());
    }

    @Test void successClearsOnlyTheSameSource() {
        PersistenceSaveStatus.reportFailure(PersistenceSaveStatus.Domain.ACTOR,
                PersistenceSaveStatus.SOURCE_ACTOR_REGISTRY, "disk", Path.of("actors.json"));
        PersistenceSaveStatus.reportFailure(PersistenceSaveStatus.Domain.ACTOR,
                PersistenceSaveStatus.SOURCE_ACTOR_PATHS, "disk", Path.of("paths.json"));
        PersistenceSaveStatus.reportSuccess(PersistenceSaveStatus.Domain.ACTOR,
                PersistenceSaveStatus.SOURCE_ACTOR_REGISTRY);

        assertTrue(PersistenceSaveStatus.hasFailure(PersistenceSaveStatus.Domain.ACTOR));
        assertEquals(PersistenceSaveStatus.SOURCE_ACTOR_PATHS,
                PersistenceSaveStatus.failures(PersistenceSaveStatus.Domain.ACTOR).getFirst().source());
        assertTrue(PersistenceSaveStatus.lastSuccess(PersistenceSaveStatus.Domain.ACTOR) != null);
    }

    @Test void dismissClearsTheLatchWithoutCountingAsASave() {
        PersistenceSaveStatus.reportFailure(PersistenceSaveStatus.Domain.CONTAINER,
                PersistenceSaveStatus.SOURCE_CONTAINER, "gui.director.status.save_container_locked", Path.of("containers.nbt"));
        PersistenceSaveStatus.dismiss(PersistenceSaveStatus.Domain.CONTAINER);
        assertFalse(PersistenceSaveStatus.hasSaveFailure());
        assertNull(PersistenceSaveStatus.lastSuccess(PersistenceSaveStatus.Domain.CONTAINER));
    }

    @Test void suppressedTimelineSaveDoesNotClearALatchedFailure() {
        PersistenceSaveStatus.reportFailure(PersistenceSaveStatus.Domain.TIMELINE,
                PersistenceSaveStatus.SOURCE_TIMELINE, "locked", Path.of("timeline.json"));
        TimelineModel model = new TimelineModel(new TimelineViewportState(), false);
        model.setSuppressPersistenceWrites(true);
        assertTrue(model.save());
        assertTrue(PersistenceSaveStatus.hasFailure(PersistenceSaveStatus.Domain.TIMELINE));
    }
}
