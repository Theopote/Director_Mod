package com.director.actor.prop;

import com.director.timeline.model.entity.*;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** A repeatable workload and correctness check; timings are observations, never pass/fail thresholds. */
class ActorPropReplayScalingTest {
    @Test void interleavedActorsKeepIndependentHistoryAndReplayCorrectlyAfterRewind() {
        for (int count : new int[]{1,20,100}) {
            var tracks=new ArrayList<ActorTrack>();
            for(int actor=0;actor<count;actor++) {
                var track=new ActorTrack();
                for(int key=0;key<500;key++) {
                    var event=new EntityActionClip("Equip",key,key+.1f);
                    event.setActionType(EntityActionClip.ActionType.ATTACH_PROP);
                    event.setParams(Map.of("slot","MAIN_HAND","propId",key%2==0?"stone":"dirt"));
                    track.addClip(event);
                }
                tracks.add(track);
            }
            long cold=System.nanoTime();
            for(var track:tracks) assertEquals("dirt",ActorPropTimelineSampler.sample(track,501,t->Vec3d.ZERO).held().get(ActorPropSlot.MAIN_HAND).propId());
            long warm=System.nanoTime();
            for(int frame=0;frame<60;frame++) for(var track:tracks)
                assertEquals("dirt",ActorPropTimelineSampler.sample(track,501+frame/60f,t->Vec3d.ZERO).held().get(ActorPropSlot.MAIN_HAND).propId());
            long finished=System.nanoTime();
            System.out.printf(Locale.ROOT,"Actor prop workload actors=%d eventsPerActor=500 coldMs=%.3f warm60FramesMs=%.3f%n",
                    count,(warm-cold)/1e6,(finished-warm)/1e6);
            for(var track:tracks) assertEquals("stone",ActorPropTimelineSampler.sample(track,250.5f,t->Vec3d.ZERO).held().get(ActorPropSlot.MAIN_HAND).propId());
        }
    }
}
