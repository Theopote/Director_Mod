package com.director.core.voxel;

import com.director.timeline.model.*;
import com.director.ui.timeline.commands.SplitClipCommand;
import com.google.gson.Gson;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static com.director.core.voxel.VoxelEffects.*;
import static com.director.core.voxel.VoxelGraphic.*;
import static com.director.core.voxel.VoxelLayers.Axis;

class VoxelFlowTest {
    private final Pose pose=new Pose(0,0,0,0,1);
    private final List<VoxelStructure.State> colors=List.of(new VoxelStructure.State("test:a",Map.of()),
            new VoxelStructure.State("test:b",Map.of()));

    private VoxelEffects flow(boolean backwards,VoxelPaint paint) {
        return new VoxelEffects(OFF,OFF,1,Morph.OFF,1,paint,Map.of(),new VoxelFlow(4,backwards,0));
    }

    private VoxelClip clip(VoxelGraphic g) {
        var clip=new VoxelClip("test",2,10,g);
        clip.setEffects(flow(false,null));
        return clip;
    }

    private VoxelGraphic box(Axis axis) {
        return new VoxelGeometry(VoxelGeometry.Kind.BOX,5,5,5,1,1,1)
                .generate("box",Material.WHITE,pose,pose,Anchor.CENTER).withPalette(colors)
                .withLayers(new VoxelLayers(Map.of(),axis,false,9,2));
    }

    @Test void noiseLoopsAndSeeksWithoutDependingOnPlaybackHistory() {
        var clip=clip(box(Axis.NOISE));
        var initial=VoxelPlacement.raster(clip,2,true);
        var later=VoxelPlacement.raster(clip,3,true);
        assertNotEquals(initial,later);
        assertEquals(initial,VoxelPlacement.raster(clip,6,true));
        assertEquals(later,VoxelPlacement.raster(clip,7,true));
        clip.setEffects(flow(true,null));
        assertEquals(later,VoxelPlacement.raster(clip,5,true));
        assertThrows(IllegalArgumentException.class,()->new VoxelFlow(Float.NaN,false,0));
        assertThrows(IllegalArgumentException.class,()->new VoxelFlow(4,false,-1));
    }

    @Test void splitKeepsPhaseThroughUndoAndRedo() {
        var c=clip(box(Axis.RADIAL));
        var model=new TimelineModel(new TimelineViewportState());
        model.setSuppressPersistenceWrites(true);
        var track=new TimelineTrack("test",TrackType.VOXEL);
        model.addTrack(track);
        track.addClip(c);
        var expected=VoxelPlacement.raster(c,4,true);
        var split=new SplitClipCommand(model,track,c,3);
        for (int i=0;i<2;i++) {
            split.execute();
            var right=(VoxelClip)split.rightClip();
            assertEquals(1,right.effects().flow().offset());
            assertEquals(expected,VoxelPlacement.raster(right,4,true));
            var gson=new Gson();
            assertEquals(right.effects(),gson.fromJson(gson.toJson(right.effects()),VoxelEffects.class));
            split.undo();
            assertEquals(0,c.effects().flow().offset());
        }
    }

    @Test void layerOverridesAndPaintTakePrecedence() {
        var text=new VoxelGraphic("A",2,4,"Aw==",2,Material.WHITE,pose,pose,Anchor.CENTER,null,null,"")
                .withPalette(colors).withLayers(new VoxelLayers(Map.of(VoxelLayers.Slot.FRONT,
                        new VoxelLayers.Mix(List.of(colors.getFirst()),null)),Axis.X));
        var c=clip(text);
        var frame=c.effects().paintAt(c,4);
        assertEquals(colors.getLast(),frame.at(0,0));
        assertNull(frame.at(0,1));
        assertEquals(colors.getFirst(),c.layerMaterial(0,1));
        c.setEffects(flow(false,new VoxelPaint(VoxelPaint.Mode.FLASH,Material.RED,4,0)));
        assertEquals(Material.RED,c.effects().paintAt(c,5).at(0,0));
        c.setGraphic(text.withLayers(null));
        assertFalse(flow(false,null).hasPaint(c.graphic()));
    }

    @Test void reliefUsesOneMaterialForEntireColumn() {
        var src=new VoxelImage.Source(2,1,Base64.getEncoder().encodeToString(
                java.nio.ByteBuffer.allocate(8).putInt(0xff000000).putInt(0xffffffff).array()));
        var swatches=colors.stream().map(s->new VoxelImage.Swatch(s,0)).toList();
        var c=clip(src.generate("image",2,1,false,VoxelImage.Mode.RELIEF,4,1,1,pose,pose,Anchor.CENTER,
                swatches,false,new VoxelPattern(Axis.Z,false,0,8)));
        var frame=c.effects().paintAt(c,4);
        assertEquals(colors.getLast(),frame.at(0,0));
        for(int z=0;z<4;z++) assertEquals(colors.getFirst(),frame.at(1,z));
        assertEquals(4,Collections.frequency(VoxelPlacement.raster(c,4,true).values(),colors.getFirst()));
    }

    @Test void signedRatesHoldAndRestartWithoutFrameHistory() {
        var flow=new VoxelFlow(4,false,0,1,List.of(new VoxelFlow.Key(1,0,false),
                new VoxelFlow.Key(3,-2,false),new VoxelFlow.Key(5,.5f,true)));
        assertEquals(1,flow.traveled(2.5));
        assertEquals(-1,flow.traveled(4));
        assertEquals(0,flow.traveled(5));
        assertEquals(.5,flow.traveled(6));
        assertEquals(1,flow.traveled(3));
        var g=box(Axis.NOISE);
        assertEquals(flow.sample(g,1),flow.sample(g,2.75));
        assertNull(flow.sample(g,5));
        for (double cut:List.of(1d,2d,3d,4d,5d,5.5)) {
            var right=flow.shifted(cut);
            assertEquals(flow.keys().size(),flow.before(cut).keys().size()+right.keys().size());
            for (double time=cut;time<8;time+=.25)
                assertEquals(flow.sample(g,time),right.sample(g,time-cut));
        }
    }

    @Test void keyedSplitUndoAndPersistence() {
        var c=clip(box(Axis.X));
        var flow=new VoxelFlow(4,false,0,1,List.of(new VoxelFlow.Key(1,0,false),
                new VoxelFlow.Key(2,-1,true),new VoxelFlow.Key(3,2,false)));
        var effects=new VoxelEffects(OFF,OFF,1,Morph.OFF,1,null,Map.of(),flow);
        c.setEffects(effects);
        var model=new TimelineModel(new TimelineViewportState());
        model.setSuppressPersistenceWrites(true);
        var track=new TimelineTrack("test",TrackType.VOXEL);
        model.addTrack(track);
        track.addClip(c);
        var expected=VoxelPlacement.raster(c,5.5f,true);
        var split=new SplitClipCommand(model,track,c,4);
        split.execute();
        var right=(VoxelClip)split.rightClip();
        assertEquals(1,c.effects().flow().keys().size());
        assertEquals(new VoxelFlow.Key(0,-1,true),right.effects().flow().keys().getFirst());
        assertEquals(expected,VoxelPlacement.raster(right,5.5f,true));
        var gson=new Gson();
        assertEquals(right.effects(),gson.fromJson(gson.toJson(right.effects()),VoxelEffects.class));
        split.undo();
        assertEquals(effects,c.effects());
    }

    @Test void invalidKeysRejected() {
        var key=new VoxelFlow.Key(1,1,false);
        assertThrows(IllegalArgumentException.class,()->new VoxelFlow.Key(-1,1,false));
        assertThrows(IllegalArgumentException.class,()->new VoxelFlow.Key(1,Float.NaN,false));
        assertThrows(IllegalArgumentException.class,()->new VoxelFlow(4,false,0,1,List.of(key,key)));
        assertThrows(IllegalArgumentException.class,()->new VoxelFlow(4,false,0,1,
                List.of(key,new VoxelFlow.Key(0,1,false))));
    }

    @Test void mutedFlowKeepsKeysThroughSplitAndReload() {
        var flow=new VoxelFlow(4,true,1,1,List.of(new VoxelFlow.Key(2,-2,true)),true);
        var g=box(Axis.NOISE);
        assertFalse(new VoxelEffects(OFF,OFF,1,Morph.OFF,1,null,Map.of(),flow).hasPaint(g));
        assertNull(flow.sample(g,2.5));
        assertTrue(flow.before(1).muted());
        var right=flow.shifted(1);
        assertTrue(right.muted());
        assertEquals(new VoxelFlow.Key(1,-2,true),right.keys().getFirst());
        var gson=new Gson();
        assertEquals(flow,gson.fromJson(gson.toJson(flow),VoxelFlow.class));
    }

    @Test void moveAndCopyKeepOrderAndRejectCollisions() {
        var keys=List.of(new VoxelFlow.Key(1,0,false),new VoxelFlow.Key(2,-2,true));
        var moved=VoxelFlow.relocate(keys,1,.5,false);
        assertEquals(new VoxelFlow.Key(.5,-2,true),moved.getFirst());
        assertEquals(keys.getFirst(),moved.getLast());
        var copy=VoxelFlow.relocate(keys,0,3,true);
        assertEquals(3,copy.size());
        assertEquals(new VoxelFlow.Key(3,0,false),copy.getLast());
        assertThrows(IllegalArgumentException.class,()->VoxelFlow.relocate(keys,1,1,false));
        assertThrows(IllegalArgumentException.class,()->VoxelFlow.relocate(keys,1,2,true));
        assertEquals(2,keys.size());
    }

    @Test void rampIntegratesSignedSpeedAndSurvivesCuts() {
        var flow=new VoxelFlow(4,false,0,1,List.of(new VoxelFlow.Key(1,-1,false,4),
                new VoxelFlow.Key(4,2,false,2),new VoxelFlow.Key(7,0,true,1)));
        assertEquals(1.75,flow.traveled(2));
        assertEquals(2,flow.traveled(3));
        assertEquals(1.75,flow.traveled(4));
        // At t=4 rate is -0.5. At t=5 it reaches 0.75, so distance grows by 0.125.
        assertEquals(1.875,flow.traveled(5));
        assertEquals(0,flow.traveled(7));
        assertEquals(1,flow.traveled(9));
        for (double cut:List.of(1d,1.5,3d,4d,4.5,6d,7d,7.5)) {
            var right=flow.shifted(cut);
            for(double time=cut;time<=9;time+=.125)
                assertEquals(flow.traveled(time),right.traveled(time-cut),1e-7);
        }
        assertEquals(4,VoxelFlow.relocate(flow.keys(),0,2,true).get(1).ramp());
        assertThrows(IllegalArgumentException.class,()->new VoxelFlow.Key(0,1,false,-1));
    }

    @Test void curveSplitsAtZeroAndTracksInterruptedRampsAndJumps() {
        var flow=new VoxelFlow(4,false,0,1,List.of(new VoxelFlow.Key(1,-1,false,4),
                new VoxelFlow.Key(4,0,false),new VoxelFlow.Key(5,2,true,1),
                new VoxelFlow.Key(8,-8,false)));
        var spans=new ArrayList<List<Double>>();
        flow.visitRates(8,(a,b,from,to)->spans.add(List.of(a,b,from,to)));
        assertEquals(List.of(List.of(0d,1d,1d,1d),List.of(1d,3d,1d,0d),
                List.of(3d,4d,0d,-.5),List.of(4d,4d,-.5,0d),List.of(4d,5d,0d,0d),
                List.of(5d,6d,0d,2d),List.of(6d,8d,2d,2d)),spans);
        assertEquals(0,flow.rateAt(4));
        assertEquals(1,flow.rateAt(5.5));
        assertEquals(-.25,flow.rateAt(3.5));
    }

    @Test void reversedCurveAgreesWithPlaybackAndSplit() {
        var flow=new VoxelFlow(4,true,0,1,List.of(new VoxelFlow.Key(0,2,false),
                new VoxelFlow.Key(2,-2,false,2),new VoxelFlow.Key(5,0,false)));
        var right=flow.shifted(2.5);
        assertEquals(-2,flow.rateAt(0));
        flow.visitRates(6,(start,end,a,b)->{
            if (start==end) return;
            double t=(start+end)/2;
            assertEquals((a+b)/2,flow.rateAt(t),1e-8);
            assertEquals(-flow.rateAt(t),(flow.traveled(t+.0001)-flow.traveled(t-.0001))/.0002,1e-7);
            if (t>=2.5) assertEquals(flow.rateAt(t),right.rateAt(t-2.5),1e-7);
        });
        var muted=new VoxelFlow(4,true,0,1,flow.keys(),true);
        muted.visitRates(6,(a,b,c,d)->fail("muted curve"));
        assertEquals(0,muted.rateAt(1));
    }

    @Test void easedRampsIntegrateAndRetainShapeAfterRepeatedCuts() {
        double[] mid={.5,.25,.75,.5}, total={.5,1d/3,2d/3,.5};
        for (var curve:VoxelPaint.Easing.values()) {
            var flow=new VoxelFlow(4,false,0,0,List.of(new VoxelFlow.Key(0,1,false,4,curve,0)));
            assertEquals(mid[curve.ordinal()],flow.rateAt(2),1e-10);
            assertEquals(4*total[curve.ordinal()],flow.traveled(4),1e-10);
            var cut=flow.shifted(1).shifted(.75);
            for (double t=0;t<=3;t+=.125) {
                assertEquals(flow.rateAt(t+1.75),cut.rateAt(t),1e-7);
                assertEquals(flow.traveled(t+1.75),cut.traveled(t),1e-7);
            }
            flow.visitRates(4,(a,b,from,to)->{
                assertEquals(flow.rateAt(a),from,1e-8);
                assertEquals(flow.rateAt(b),to,1e-8);
            });
        }
    }

    @Test void interruptionUsesActualEasedSpeed() {
        var flow=new VoxelFlow(4,false,0,0,List.of(
                new VoxelFlow.Key(0,4,false,4,VoxelPaint.Easing.IN,0),
                new VoxelFlow.Key(2,-1,false,2,VoxelPaint.Easing.SMOOTH,0)));
        assertEquals(1,flow.rateAt(2));
        assertEquals(0,flow.rateAt(3));
        assertEquals(2d/3,flow.traveled(4),1e-8);
        assertEquals(-1,flow.rateAt(4));
    }

    @Test void easedReverseChangesColorAtActualZero() {
        var flow=new VoxelFlow(4,false,0,1,List.of(new VoxelFlow.Key(0,-1,false,4,VoxelPaint.Easing.IN,0)));
        var zeros=new ArrayList<Double>();
        flow.visitRates(4,(a,b,from,to)->{
            if (to==0) zeros.add(b);
            assertTrue(from*to>=0);
        });
        assertEquals(1,zeros.size());
        assertEquals(Math.sqrt(8),zeros.getFirst(),1e-9);
    }
}
