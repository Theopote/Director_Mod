package com.director.export.video;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ExportDiskSpaceTest {
    @Test void mp4EstimateGrowsWithDurationAndResolution() {
        var settings = new VideoExportSettings();
        settings.enableAudio = false;
        long shortExport = ExportDiskSpace.estimate(settings, 300, 10);
        long longExport = ExportDiskSpace.estimate(settings, 18000, 600);
        assertTrue(longExport > shortExport * 10);
        assertTrue(longExport > 3_000_000_000L);
        settings.width = 3840;
        settings.height = 2160;
        assertTrue(ExportDiskSpace.estimate(settings, 18000, 600) > longExport * 3);
    }
}
