package com.director.actor.group;

import com.director.actor.ActorGroup;
import com.director.actor.action.ActorActionType;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ActorGroupControllerTest {

    private static final float EPS = 0.0001f;

    @Test void gridCentersBothCompleteAndIncompleteRows() {
        for (int count : new int[]{1, 4, 5, 10}) {
            var group = new ActorGroup("Grid");
            for (int i = 0; i < count; i++) group.addActor(UUID.randomUUID());
            group.setFormationType(ActorGroup.FormationType.GRID);
            var points = ActorGroupController.getInstance().calculateFormation(group, new Vec3d(10, 64, 20), 37);
            assertEquals(10, points.stream().mapToDouble(p -> p.position().x).average().orElseThrow(), .0001);
            assertEquals(20, points.stream().mapToDouble(p -> p.position().z).average().orElseThrow(), .0001);
        }
    }
    @Test
    void lineFormationSpreadsAroundCenter() {
        ActorGroup group = new ActorGroup("line");
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        UUID c = UUID.randomUUID();
        group.addActor(a);
        group.addActor(b);
        group.addActor(c);
        group.setFormationType(ActorGroup.FormationType.LINE);
        group.setFormationSpacing(2.0f);

        ActorGroupController controller = ActorGroupController.getInstance();
        List<ActorGroupController.FormationPosition> positions = controller.calculateFormation(
                group,
                new Vec3d(0.0, 64.0, 0.0),
                0.0f
        );

        assertEquals(3, positions.size());
        assertEquals(-2.0, positions.get(0).position().x, EPS);
        assertEquals(0.0, positions.get(1).position().x, EPS);
        assertEquals(2.0, positions.get(2).position().x, EPS);
    }

    @Test
    void followLeaderFormationKeepsSingleFile() {
        ActorGroup group = new ActorGroup("follow");
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        UUID c = UUID.randomUUID();
        group.addActor(a);
        group.addActor(b);
        group.addActor(c);
        group.setFormationType(ActorGroup.FormationType.FOLLOW_LEADER);
        group.setFormationSpacing(1.5f);

        ActorGroupController controller = ActorGroupController.getInstance();
        List<ActorGroupController.FormationPosition> positions = controller.calculateFormation(
                group,
                new Vec3d(10.0, 70.0, 20.0),
                0.0f
        );

        assertEquals(3, positions.size());
        assertEquals(20.0, positions.get(0).position().z, EPS);
        assertEquals(18.5, positions.get(1).position().z, EPS);
        assertEquals(17.0, positions.get(2).position().z, EPS);
    }

    @Test
    void sequentialDelayPolicyOffsetsByStep() {
        ActorGroup group = new ActorGroup("delay-seq");
        UUID a = UUID.randomUUID();
        UUID b = UUID.randomUUID();
        UUID c = UUID.randomUUID();
        group.addActor(a);
        group.addActor(b);
        group.addActor(c);
        group.setDelayPolicy(ActorGroup.DelayPolicy.SEQUENTIAL);
        group.setDelayStepSeconds(0.2f);

        ActorGroupController controller = ActorGroupController.getInstance();
        List<ActorGroupController.ActionTrigger> triggers = controller.applyDelayPolicy(
                group,
                ActorActionType.WALK,
                5.0f
        );

        assertEquals(3, triggers.size());
        assertEquals(5.0f, triggers.get(0).triggerTime(), EPS);
        assertEquals(5.2f, triggers.get(1).triggerTime(), EPS);
        assertEquals(5.4f, triggers.get(2).triggerTime(), EPS);
    }

    @Test
    void noneDelayPolicyUsesSameBaseTime() {
        ActorGroup group = new ActorGroup("delay-none");
        group.addActor(UUID.randomUUID());
        group.addActor(UUID.randomUUID());
        group.setDelayPolicy(ActorGroup.DelayPolicy.NONE);
        group.setDelayStepSeconds(0.5f);

        ActorGroupController controller = ActorGroupController.getInstance();
        List<ActorGroupController.ActionTrigger> triggers = controller.applyDelayPolicy(
                group,
                ActorActionType.IDLE,
                3.0f
        );

        assertEquals(2, triggers.size());
        assertEquals(3.0f, triggers.get(0).triggerTime(), EPS);
        assertEquals(3.0f, triggers.get(1).triggerTime(), EPS);
    }

    @Test
    void circleWithSingleActorStaysAtCenter() {
        ActorGroup group = new ActorGroup("circle-one");
        group.addActor(UUID.randomUUID());
        group.setFormationType(ActorGroup.FormationType.CIRCLE);
        group.setFormationSpacing(3f);
        var positions = ActorGroupController.getInstance()
                .calculateFormation(group, new Vec3d(5, 64, 7), 15f);
        assertEquals(1, positions.size());
        assertEquals(5.0, positions.getFirst().position().x, EPS);
        assertEquals(7.0, positions.getFirst().position().z, EPS);
        assertEquals(15f, positions.getFirst().yaw(), EPS);
    }

    @Test
    void waveDelaySpreadsFromCenterOutward() {
        ActorGroup group = new ActorGroup("wave");
        for (int i = 0; i < 5; i++) group.addActor(UUID.randomUUID());
        group.setDelayPolicy(ActorGroup.DelayPolicy.WAVE);
        group.setDelayStepSeconds(0.1f);
        var triggers = ActorGroupController.getInstance()
                .applyDelayPolicy(group, ActorActionType.IDLE, 1.0f);
        assertEquals(List.of(1.2f, 1.1f, 1.0f, 1.1f, 1.2f),
                triggers.stream().map(ActorGroupController.ActionTrigger::triggerTime).toList());
    }

    @Test
    void circleFormationFacesInwardTowardCenter() {
        ActorGroup group = new ActorGroup("circle-inward");
        for (int i = 0; i < 4; i++) group.addActor(UUID.randomUUID());
        group.setFormationType(ActorGroup.FormationType.CIRCLE);
        group.setFormationSpacing(2.0f);
        Vec3d center = new Vec3d(10, 64, 20);
        var positions = ActorGroupController.getInstance().calculateFormation(group, center, 0f);
        assertEquals(4, positions.size());
        for (var pos : positions) {
            double rad = Math.toRadians(pos.yaw());
            double fx = -Math.sin(rad);
            double fz = Math.cos(rad);
            double dx = center.x - pos.position().x;
            double dz = center.z - pos.position().z;
            double len = Math.hypot(dx, dz);
            assertEquals(dx / len, fx, 0.001);
            assertEquals(dz / len, fz, 0.001);
        }
    }

    @Test
    void randomDelayStaysWithinDelayStepRegardlessOfGroupSize() {
        ActorGroup group = new ActorGroup("random-bounded");
        for (int i = 0; i < 20; i++) group.addActor(UUID.randomUUID());
        group.setDelayPolicy(ActorGroup.DelayPolicy.RANDOM);
        group.setDelayStepSeconds(0.5f);
        var triggers = ActorGroupController.getInstance()
                .applyDelayPolicy(group, ActorActionType.IDLE, 2.0f);
        assertEquals(20, triggers.size());
        for (var trigger : triggers) {
            org.junit.jupiter.api.Assertions.assertTrue(trigger.triggerTime() >= 2.0f - EPS);
            org.junit.jupiter.api.Assertions.assertTrue(trigger.triggerTime() <= 2.5f + EPS);
        }
    }
}
