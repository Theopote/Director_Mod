package com.director.export.video;

import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ExportCameraChunkStreamerTest {

    private static final class FakeHost implements ExportCameraChunkStreamer.StreamHost {
        boolean singleplayer = true;
        Object world = new Object();
        int viewDistance = 12;
        final Deque<Runnable> serverQueue = new ArrayDeque<>();
        final List<String> ops = new ArrayList<>();

        @Override public boolean isSingleplayerAvailable() { return singleplayer; }
        @Override public void executeOnServer(Runnable task) { serverQueue.add(task); }
        @Override public Object resolvePlayerWorld() { return world; }
        @Override public int resolveViewDistance() { return viewDistance; }
        @Override public void addTicket(Object w, ExportCameraChunkStreamer.ChunkCoord center, int radius) {
            ops.add("add:" + center.x() + "," + center.z() + ":" + radius);
        }
        @Override public void removeTicket(Object w, ExportCameraChunkStreamer.ChunkCoord center, int radius) {
            ops.add("remove:" + center.x() + "," + center.z() + ":" + radius);
        }
        @Override public void streamWatchFilter(Object w, ExportCameraChunkStreamer.ChunkCoord center, int radius) {
            ops.add("watch:" + center.x() + "," + center.z() + ":" + radius);
        }
        @Override public void restorePlayerWatchFilter(Object w) {
            ops.add("restore");
        }

        void drainServer() {
            while (!serverQueue.isEmpty()) {
                serverQueue.poll().run();
            }
        }
    }

    @Test
    void addsNewTicketBeforeRemovingOldAndRestoresOnRelease() {
        var host = new FakeHost();
        var streamer = new ExportCameraChunkStreamer(host);

        streamer.updateForCamera(new Vec3d(8.0, 70.0, 8.0));
        // Same chunk -> deduplicated
        streamer.updateForCamera(new Vec3d(12.5, 72.0, 14.0));
        assertEquals(1, host.serverQueue.size());
        assertTrue(streamer.isActive());

        host.drainServer();
        assertEquals(List.of("add:0,0:12", "watch:0,0:12"), host.ops);

        // Move to chunk (5, -2): new ticket added BEFORE old ticket removed
        host.ops.clear();
        streamer.updateForCamera(new Vec3d(84.0, 80.0, -20.0));
        host.drainServer();
        assertEquals(List.of("add:5,-2:12", "remove:0,0:12", "watch:5,-2:12"), host.ops);

        // Release removes active ticket, restores player watch filter, and is idempotent
        host.ops.clear();
        streamer.release();
        streamer.release();
        assertFalse(streamer.isActive());
        assertEquals(1, host.serverQueue.size());
        host.drainServer();
        assertEquals(List.of("remove:5,-2:12", "restore"), host.ops);
    }

    @Test
    void multiplayerIsNoOpAndReleaseDropsStaleQueuedCameraTask() {
        var host = new FakeHost();
        host.singleplayer = false;
        var streamer = new ExportCameraChunkStreamer(host);

        streamer.updateForCamera(new Vec3d(100.0, 64.0, 100.0));
        assertFalse(streamer.isActive());
        assertTrue(host.serverQueue.isEmpty());

        // Singleplayer: queued camera update followed immediately by release -> stale add skipped
        host.singleplayer = true;
        streamer.updateForCamera(new Vec3d(100.0, 64.0, 100.0));
        streamer.release();
        host.drainServer();
        assertEquals(List.of("restore"), host.ops);
        assertFalse(streamer.isActive());
    }
}
