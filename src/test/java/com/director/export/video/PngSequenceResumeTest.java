package com.director.export.video;
import net.minecraft.client.texture.NativeImage;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import static org.junit.jupiter.api.Assertions.*;

class PngSequenceResumeTest {
    @Test void validationOfLongSequencesCanBeCanceledWithoutDeletingOutput() throws Exception {
        var canceled=new java.util.concurrent.atomic.AtomicBoolean();
        var encoder=new PngSequenceEncoder(()->{if(canceled.get())throw new java.util.concurrent.CancellationException();});
        encoder.init(settings(),10000);canceled.set(true);
        assertThrows(java.util.concurrent.CancellationException.class,encoder::remainingFrames);
        encoder.abort();assertTrue(Files.exists(temp.resolve("clip/export.json")));
    }
    @TempDir Path temp;
    VideoExportSettings settings() {
        var s=new VideoExportSettings();s.width=16;s.height=16;s.format=VideoExportSettings.FORMAT_PNG_SEQUENCE;
        s.outputPath=temp.resolve("clip.png").toString();s.exportIdentity="scene-v1";return s;
    }
    @Test void cancelPreservesPublishedFramesAndRestartSkipsOnlyValidatedOnes() throws Exception {
        var s=settings();s.rangeMode=VideoExportSettings.RANGE_CUSTOM;s.customEndTime=.1f;
        var first=new PngSequenceEncoder();first.init(s,3);
        try(var image=new NativeImage(16,16,true)) { image.fillRect(0,0,16,16,0x80552211);first.encodeFrame(image,0); }
        first.abort();
        Path png=temp.resolve("clip/frame_00001.png");assertTrue(Files.exists(png));
        s.resumeSequence=true;var resumed=new PngSequenceEncoder();resumed.init(s,3);
        assertEquals(2,resumed.remainingFrames());assertTrue(resumed.skipCompletedFrame(0));assertFalse(resumed.skipCompletedFrame(1));
        try(var image=new NativeImage(16,16,true)){resumed.encodeFrame(image,1);resumed.encodeFrame(image,2);}
        resumed.finish();assertTrue(Files.readString(temp.resolve("clip/export.json")).contains("\"complete\":true"));
        try(var input=Files.newInputStream(png);var image=NativeImage.read(input)){assertEquals(0x80552211,image.getColorArgb(0,0));}
    }
    @Test void corruptFramesAndMissingDepthAreRebuiltAndMismatchedProjectsAreRejected() throws Exception {
        var s=settings();s.exportDepth=true;var first=new PngSequenceEncoder();first.init(s,1);
        try(var image=new NativeImage(16,16,true)){first.encodeFrame(image,new float[256],0);}
        first.abort();Files.delete(temp.resolve("clip/frame_00001.exr"));s.resumeSequence=true;
        var resumed=new PngSequenceEncoder();resumed.init(s,1);assertFalse(resumed.skipCompletedFrame(0));resumed.abort();
        s.exportIdentity="other";assertThrows(java.io.IOException.class,()->new PngSequenceEncoder().init(s,1));
    }
    @Test void newExportArchivesOldFramesAndNeverAcceptsUnrelatedFiles() throws Exception {
        var s=settings();var first=new PngSequenceEncoder();first.init(s,1);first.abort();
        var next=new PngSequenceEncoder();next.init(s,1);next.abort();
        try(var files=Files.list(temp)){assertTrue(files.anyMatch(p->p.getFileName().toString().startsWith("clip.previous-")));}
        Files.writeString(temp.resolve("clip/notes.txt"),"keep");
        assertThrows(java.io.IOException.class,()->new PngSequenceEncoder().init(s,1));
        assertEquals("keep",Files.readString(temp.resolve("clip/notes.txt")));
    }
}
