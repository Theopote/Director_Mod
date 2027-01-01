package com.director.ui.actor.pose;

import com.director.actor.*;
import com.director.actor.runtime.ActorPerformanceMetrics;
import com.director.actor.runtime.ActorRehearsalFrame;
import com.director.timeline.model.*;
import com.director.timeline.model.entity.EntitySpawnClip;
import com.director.timeline.model.entity.EntityTimelineClip;

import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

/** Standalone CPU benchmark. No Minecraft world, rendering or frame-rate cap. */
public final class ActorCrowdBenchmark {
    private static final int WARMUP=180, FRAMES=600;
    private static volatile ActorRehearsalFrame sink;
    private enum Mode { PLAY, HOLD, SEEK }

    public static void main(String[] args) throws Exception {
        var report=new ArrayList<String>();
        report.add("actors,mode,frames,p50_ms,p95_ms,p99_ms,thread_bytes_per_frame,samples,held_hits");
        var paired=new ArrayList<String>();
        paired.add("round,order,write,copy,"+report.getFirst());
        var metrics=ActorPerformanceMetrics.get();
        metrics.setEnabled(true);
        try {
            for (int count:new int[]{8,32,64,128}) run(count,report,paired);
        } finally {
            metrics.setEnabled(false);
            metrics.reset();
            ActorRegistryManager.setRegistry(null);
            sink=null;
        }
        var path=Path.of(args[0]);
        Files.createDirectories(path.getParent());
        Files.write(path,report);
        Files.write(path.resolveSibling("actor-crowd-paired.csv"),paired);
        report.forEach(System.out::println);
    }

    private static void run(int count,List<String> report,List<String> paired) {
        var registry=new ActorRegistry();
        ActorRegistryManager.setRegistry(registry);
        var model=new TimelineModel(new TimelineViewportState());
        var tracks=new ArrayList<TimelineTrack>();
        for (int i=0;i<count;i++) {
            var actor=new Actor(new UUID(42,i+1),"Extra "+i,ActorType.PLAYER);
            registry.registerActor(actor);
            var track=new TimelineTrack(actor.getName(),TrackType.ACTOR);
            var payload=track.getOrCreateActorTrackPayload();
            payload.setActorRef(ActorRef.of(actor));
            model.addTrack(track);
            var spawn=new EntitySpawnClip("Spawn",0,120);
            payload.addClip(spawn);
            track.addClip(new EntityTimelineClip(spawn,0));
            tracks.add(track);
        }
        var parts=ActorCrowd.plan(tracks,0,new ActorCrowd.Settings(ActorCrowd.Scene.PARTY,42,0,.2f,1,2,true));
        var clock=new AtomicLong();
        var session=new EnsembleRehearsal(model,new EnsembleRehearsal.Crowd(parts,null),clock::get);
        // Keep all performers active throughout the measured window.
        float window=parts.stream().map(ActorCrowd.Part::end).min(Float::compare).orElseThrow()*.95f;
        for (var mode:Mode.values())
            report.add(measure(count,model,clock,session,window,mode,false));
        if (count!=128) return;
        var eager=new EnsembleRehearsal(model,session.cast,clock::get,true);
        for (boolean write:new boolean[]{false,true}) {
            // Warm both code paths before collecting counterbalanced pairs.
            for (int round=0;round<=8;round++) {
                for (int order=0;order<2;order++) {
                    boolean direct=(round+order)%2==0;
                    String row=measure(count,model,clock,direct?eager:session,window,Mode.SEEK,write);
                    if (round>0) paired.add(round+","+order+","+write+","+(direct?"eager":"cow")+","+row);
                }
            }
        }
    }

    private static String measure(int count,TimelineModel model,AtomicLong clock,EnsembleRehearsal session,
                                  float window,Mode mode,boolean write) {
        var metrics=ActorPerformanceMetrics.get();
        clock.set(0);
        session.seek(mode==Mode.HOLD?window/2:0,mode!=Mode.PLAY);
        var times=new long[FRAMES];
        long before=-1;
        for (int i=0;i<WARMUP+FRAMES;i++) {
            if (i==WARMUP) {
                metrics.reset();
                before=allocated();
            }
            if (mode==Mode.PLAY) clock.set((long)((i/60d%window)*1e9));
            long start=System.nanoTime();
            if (mode==Mode.SEEK) session.seek(window*((i*73)%101)/101,true);
            sink=session.sample(model);
            if (write) {
                for (var layer:sink.layers().values()) {
                    var pose=layer.pose().authoredPose();
                    pose.setLocalTransform(0,pose.localTransform(0));
                }
            }
            long elapsed=System.nanoTime()-start;
            if (sink==null || sink.layers().size()!=count) throw new AssertionError("Incomplete cast");
            if (i>=WARMUP) times[i-WARMUP]=elapsed;
        }
        long after=allocated();
        long hits=metrics.rehearsalHits.get(), samples=metrics.rehearsalSamples.get();
        long total=(long)count*FRAMES;
        if (hits+samples!=total || hits!=(mode==Mode.HOLD?total:0))
            throw new AssertionError("Unexpected sample counts for "+mode);
        Arrays.sort(times);
        return String.format(Locale.ROOT,"%d,%s,%d,%.4f,%.4f,%.4f,%s,%d,%d",
                count,mode,FRAMES,times[FRAMES/2-1]/1e6,times[FRAMES*95/100-1]/1e6,
                times[FRAMES*99/100-1]/1e6,before<0 || after<before?"NA":Long.toString((after-before)/FRAMES),
                samples,hits);
    }

    private static long allocated() {
        if (ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean bean
                && bean.isThreadAllocatedMemorySupported() && bean.isThreadAllocatedMemoryEnabled())
            return bean.getCurrentThreadAllocatedBytes();
        return -1;
    }
}
