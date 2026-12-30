package com.director.actor.animation;

import com.director.actor.rig.Pose;
import java.util.Set;
import static com.director.actor.rig.skeleton.HumanoidRig.*;

/** Upper-body beats. Keep locomotion channels free when layered over paths. */
final class PerformanceMotions {
    private PerformanceMotions() {}
    private static final Set<String> UPPER = Set.of(BODY, HEAD, LEFT_ARM, RIGHT_ARM);
    private static final Set<String> FACE = Set.of(HEAD, BODY);

    static void register(AnimationLibrary library) {
        Pose rest = new Pose();
        Pose open = arms(-1.34f, .29f);
        Pose contact = arms(-1.45f, -.32f);
        contact.headPitch = .07f;
        Pose rebound = arms(-1.39f, .14f);
        add(library, "clap", "Clap", 1.6f, Set.of(HEAD, LEFT_ARM, RIGHT_ARM),
                rest, open, contact, rebound, contact, open, contact, rebound, rest);

        Pose scanLeft = look(.03f, -.68f, 0, -.13f);
        Pose scanRight = look(-.09f, .59f, 0, .12f);
        add(library, "look_around", "Look Around", 1.8f, FACE,
                rest, scanLeft, scanLeft, rest, scanRight, scanRight, rest);
        Pose lean = look(-.06f, .15f, .15f, .06f);
        lean.bodyRoll = .09f;
        add(library, "listen", "Listen", .9f, FACE, rest, lean, lean, look(.13f, .08f, .09f, 0), rest);

        Pose offer = arms(-1.02f, .32f);
        offer.rightArmPitch = -1.42f;
        offer.bodyYaw = -.18f;
        Pose counter = arms(-1.12f, .22f);
        counter.leftArmPitch = -1.5f;
        counter.bodyYaw = .14f;
        add(library, "explain", "Explain", 1f, UPPER, rest, offer, offer, counter, rest);
        Pose shrug = arms(-.65f, .92f);
        shrug.bodyRoll = .08f;
        shrug.headYaw = -.2f;
        add(library, "shrug", "Shrug", 1.2f, UPPER, rest, shrug, shrug, shrug, rest);
        Pose startle = arms(-1.23f, .52f);
        startle.bodyPitch = -.26f;
        startle.headPitch = -.21f;
        add(library, "startle", "Startle", .9f, UPPER,
                rest, startle, startle, arms(-.7f, .26f), arms(-.25f, .15f), rest);

        Pose inspect = look(.48f, -.12f, .31f, -.16f);
        add(library, "inspect", "Inspect", .9f, FACE, rest, inspect, inspect, look(.41f, .16f, .28f, .1f), rest);
        Pose raised = tool(-2.42f, -.14f, .22f, -.31f);
        Pose strike = tool(-.65f, .37f, .26f, .21f);
        add(library, "hammer", "Hammer", .75f, UPPER,
                rest, tool(-1.35f, 0, .2f, -.14f), raised, raised, strike, tool(-.87f, .25f, .22f, .13f), rest);
        Pose reach = tool(-1.33f, .18f, .32f, -.18f);
        Pose sink = tool(-.48f, .55f, .22f, -.08f);
        Pose scoop = tool(-.91f, .32f, .25f, .14f);
        Pose toss = tool(-1.45f, .06f, .13f, .42f);
        toss.rightArmRoll = -.43f;
        add(library, "shovel", "Shovel", 1.25f, UPPER, rest, reach, sink, sink, scoop, toss, rest);
        Pose low = arms(-.54f, -.06f);
        low.bodyPitch = .57f;
        low.headPitch = .24f;
        Pose hold = arms(-1.18f, -.1f);
        hold.bodyPitch = -.09f;
        hold.headPitch = .15f;
        add(library, "lift_box", "Lift Box", 1.2f, UPPER, rest, low, low, arms(-.92f, -.1f), hold, hold);
        add(library, "set_down", "Set Down", 1.2f, UPPER, hold, arms(-.92f, -.1f), low, low, arms(-.4f, .2f), rest);
        // Wipe with the free arm so a tool in the right hand stays down.
        Pose wipe = look(.16f, .18f, .09f, 0);
        wipe.leftArmPitch = -2.4f;
        wipe.leftArmRoll = -.32f;
        Pose sweep = wipe.copy();
        sweep.leftArmRoll = .12f;
        sweep.headYaw = -.2f;
        add(library, "wipe_brow", "Wipe Brow", 1.1f, Set.of(HEAD, BODY, LEFT_ARM),
                rest, wipe, wipe, sweep, sweep, rest);
    }

    private static Pose look(float pitch, float yaw, float lean, float turn) {
        Pose p = new Pose();
        p.headPitch = pitch;
        p.headYaw = yaw;
        p.bodyPitch = lean;
        p.bodyYaw = turn;
        return p;
    }

    private static Pose arms(float pitch, float spread) {
        Pose p = new Pose();
        p.leftArmPitch = p.rightArmPitch = pitch;
        p.leftArmRoll = spread;
        p.rightArmRoll = -spread;
        return p;
    }

    private static Pose tool(float pitch, float lean, float gaze, float turn) {
        Pose p = look(gaze, -turn * .5f, lean, turn);
        p.rightArmPitch = pitch;
        p.leftArmPitch = -.52f - lean;
        p.leftArmRoll = .23f;
        return p;
    }

    private static void add(AnimationLibrary library, String id, String name, float duration,
                            Set<String> bones, Pose... keys) {
        library.register(BuiltInAnimations.animation(id, name, duration, AnimationData.Purpose.PERFORMANCE, bones, keys));
    }
}
