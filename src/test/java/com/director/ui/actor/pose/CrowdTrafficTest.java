package com.director.ui.actor.pose;

import com.director.actor.path.*;
import com.director.timeline.model.entity.*;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class CrowdTrafficTest {
    private static final ActorCollisionDimensions SIZE=new ActorCollisionDimensions(.6,1.8);
    private static ActorGroundTerrain ground(Box... walls) {
        var blocks=new ArrayList<>(List.of(walls));
        blocks.add(new Box(-100,-1,-100,100,0,100));
        return new ActorGroundTerrain(new ActorGroundTerrain.CollisionWorld() {
            public boolean loaded(Box box) { return true; }
            public Iterable<Box> collisions(Box box) {
                return blocks.stream().filter(box::intersects).toList();
            }
        },SIZE);
    }

    private EntityTransformClip move(CrowdTraffic traffic,ActorGroundTerrain terrain,float x,float z,float tx,float tz) {
        var spawn=new EntitySpawnClip("A",0,20);
        spawn.setPosition(x,0,z);
        var clip=new EntityTransformClip("Cast",0,12);
        clip.setFromPos(tx,0,tz);
        clip.setToPos(tx,0,tz);
        CrowdTransit.bake(clip,spawn,5,7,0,terrain,"A",traffic);
        return clip;
    }

    @Test void bothDirectionsAvoidWallAndRepeatExactly() {
        var terrain=ground(new Box(-.5,0,-1,.5,3,1));
        assertThrows(IllegalArgumentException.class,()->move(null,terrain,-4,0,4,0));
        var first=move(new CrowdTraffic(),terrain,-4,0,4,0);
        assertEquals(first.currentPosition(),move(new CrowdTraffic(),terrain,-4,0,4,0).currentPosition());
        for (var k:first.getKeyframes()) {
            var p=k.getPosition();
            assertTrue(terrain.clear(new Vec3d(p.x,p.y,p.z)));
        }
        for (boolean entry:List.of(true,false))
            assertTrue(first.getKeyframes().stream().anyMatch(k->(k.getTime()<6)==entry && Math.abs(k.getPosition().z)>1.25));
    }

    @Test void closedPassageIsRejected() {
        var terrain=ground(new Box(-.5,0,-100,.5,3,100));
        assertThrows(IllegalArgumentException.class,()->move(new CrowdTraffic(),terrain,-4,0,4,0));
    }

    @Test void crossingActorsYieldAndSharedOriginsAreRejected() {
        var group=new CrowdTraffic();
        var terrain=ground();
        var first=move(group,terrain,-4,0,4,0);
        var second=move(group,terrain,0,-4,0,4);
        assertTrue(second.getKeyframes().getFirst().getTime()>first.getKeyframes().getFirst().getTime());
        assertThrows(IllegalArgumentException.class,()->move(group,terrain,-4,0,0,6));
    }

    @Test void checksBetweenKeysAndRespectsHeadroom() {
        var left=new CrowdTraffic.Key(0,new Vec3d(-2,0,0),0);
        var right=new CrowdTraffic.Key(1,new Vec3d(2,0,0),0);
        var a=new CrowdTraffic.Reservation(List.of(left,right),SIZE);
        for (int height:List.of(0,3)) {
            var p=new Vec3d(0,height,0);
            var b=new CrowdTraffic.Reservation(List.of(new CrowdTraffic.Key(0,p,0),new CrowdTraffic.Key(1,p,0)),SIZE);
            assertEquals(height==0,CrowdTraffic.overlap(a,b));
        }
    }

    @Test void corridorRequiresFullBodyClearance() {
        var open=ground(new Box(-1,0,-100,1,3,-.4),new Box(-1,0,.4,1,3,100));
        assertNotNull(move(new CrowdTraffic(),open,-4,0,4,0));
        var narrow=ground(new Box(-1,0,-100,1,3,-.25),new Box(-1,0,.25,1,3,100));
        assertThrows(IllegalArgumentException.class,()->move(new CrowdTraffic(),narrow,-4,0,4,0));
    }

    @Test void oppositeTrafficCanPassByTakingDifferentLanes() {
        var traffic=new CrowdTraffic();
        var terrain=ground();
        move(traffic,terrain,-4,0,4,0);
        var alternate=move(traffic,terrain,4,0,-4,0);
        assertTrue(alternate.getKeyframes().stream().anyMatch(k->Math.abs(k.getPosition().z)>1));
    }
}
