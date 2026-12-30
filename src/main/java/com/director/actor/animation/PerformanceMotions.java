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
        daily(library);
        emotions(library);
        gestures(library);
        combat(library);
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

    private static void daily(AnimationLibrary library) {
        Pose rest = new Pose();
        Pose inhale = look(.045f, 0, -.07f, 0);
        inhale.leftArmRoll = .055f;
        inhale.rightArmRoll = -.055f;
        add(library, "breathe", "Deep Breath", 3.2f, UPPER, rest, inhale, inhale, rest, rest);

        Pose reach = arms(-2.64f, .29f);
        reach.headPitch = -.29f;
        reach.bodyPitch = -.16f;
        Pose tilt = reach.copy();
        tilt.bodyRoll = -.18f;
        Pose other = reach.copy();
        other.bodyRoll = .18f;
        Pose halfway = arms(-1.42f, .55f);
        add(library, "stretch", "Stretch", 2.8f, UPPER,
                rest, halfway, reach, tilt, reach, other, reach, halfway, rest);

        Pose rub = look(.12f, -.16f, 0, 0);
        rub.rightArmPitch = -2.54f;
        rub.rightArmRoll = .21f;
        Pose scratch = rub.copy();
        scratch.rightArmPitch = -2.78f;
        scratch.headYaw = -.07f;
        add(library, "scratch_head", "Scratch Head", 1.6f, Set.of(HEAD, RIGHT_ARM),
                rest, raisedHand(-1.4f, -.17f), rub, scratch, rub, scratch, rub, raisedHand(-1.4f, -.17f), rest);

        Pose check = look(.51f, .24f, .14f, .15f);
        check.leftArmPitch = -1.1f;
        check.leftArmRoll = -.29f;
        Pose raise = check.copy();
        raise.leftArmPitch = -1.29f;
        raise.headPitch = .38f;
        add(library, "check_wrist", "Check Wrist", 1.5f, Set.of(HEAD, BODY, LEFT_ARM),
                rest, check, raise, raise, check, rest);

        Pose tired = look(.31f, 0, .34f, 0);
        tired.leftArmPitch = tired.rightArmPitch = -.13f;
        Pose pant = tired.copy();
        pant.bodyPitch = .24f;
        pant.headPitch = .19f;
        add(library, "catch_breath", "Catch Breath", 2f, UPPER, rest, tired, pant, tired, pant, tired, rest);
    }

    private static void emotions(AnimationLibrary library) {
        Pose rest = new Pose();
        Pose laugh = look(-.31f, .09f, -.13f, 0);
        laugh.rightArmPitch = -.57f;
        laugh.rightArmRoll = .46f;
        Pose chuckle = laugh.copy();
        chuckle.headPitch = .05f;
        chuckle.bodyPitch = .19f;
        add(library, "laugh", "Laugh", 1.6f, Set.of(HEAD, BODY, RIGHT_ARM),
                rest, laugh, chuckle, laugh, chuckle, laugh, rest);
        Pose slouch = look(.47f, -.07f, .24f, 0);
        Pose slump = slouch.copy();
        slump.bodyRoll = .1f;
        slump.headYaw = .18f;
        add(library, "dejected", "Hang Head", 2f, FACE, rest, slouch, slouch, slump, slump, rest);

        Pose tense = arms(-.22f, .32f);
        tense.bodyPitch = .19f;
        tense.headPitch = -.11f;
        Pose protest = tense.copy();
        protest.rightArmPitch = -1.87f;
        protest.bodyYaw = -.21f;
        add(library, "angry", "Angry Protest", 1.4f, UPPER, rest, tense, protest, tense, protest, tense, rest);

        Pose cower = arms(-1.97f, -.24f);
        cower.headPitch = .33f;
        cower.bodyPitch = .19f;
        Pose flinch = cower.copy();
        flinch.bodyRoll = -.14f;
        flinch.headYaw = .24f;
        add(library, "cower", "Cower", 1.5f, UPPER, rest, cower, flinch, cower, flinch, cower, rest);

        Pose resolve = look(-.23f, 0, -.14f, 0);
        Pose release = look(.18f, 0, .12f, 0);
        add(library, "sigh", "Sigh", 1.9f, FACE, rest, resolve, resolve, release, release, rest);
    }

    private static void gestures(AnimationLibrary library) {
        Pose rest = new Pose();
        Set<String> hand = Set.of(RIGHT_ARM);
        Pose beckon = raisedHand(-1.43f, -.21f);
        Pose curl = raisedHand(-2.07f, .08f);
        add(library, "beckon", "Beckon", 1.4f, hand, rest, beckon, curl, beckon, curl, beckon, rest);
        Pose stop = raisedHand(-1.67f, -.08f);
        stop.bodyYaw = .21f;
        add(library, "halt", "Signal Stop", 1.2f, Set.of(BODY, RIGHT_ARM), rest, stop, stop, stop, rest);
        Pose salute = raisedHand(-2.42f, .28f);
        salute.headPitch = -.08f;
        add(library, "salute", "Salute", 1.5f, Set.of(HEAD, RIGHT_ARM),
                rest, raisedHand(-1.4f, -.35f), salute, salute, salute, raisedHand(-1.4f, -.35f), rest);
        Pose welcome = arms(-1.14f, .94f);
        welcome.bodyPitch = -.12f;
        welcome.headPitch = -.13f;
        add(library, "welcome", "Open Arms", 1.7f, UPPER, rest, arms(-.89f, .21f), welcome, welcome, welcome, rest);
        Pose right = raisedHand(-1.14f, -.97f);
        right.headYaw = .41f;
        right.bodyYaw = .24f;
        add(library, "show_way", "Show the Way", 1.6f, Set.of(HEAD, BODY, RIGHT_ARM),
                rest, beckon, right, right, right, rest);
    }

    private static void combat(AnimationLibrary library) {
        Pose rest = new Pose();
        Pose guard = arms(-1.57f, -.25f);
        guard.leftArmPitch = -1.94f;
        guard.bodyYaw = .27f;
        guard.headYaw = -.23f;
        guard.bodyPitch = .16f;
        Pose brace = guard.copy();
        brace.bodyPitch = .32f;
        brace.headPitch = .17f;
        add(library, "guard", "Guard", 1.2f, UPPER, rest, guard, brace, guard, guard, rest);

        Pose hit = arms(-.47f, .64f);
        hit.bodyPitch = -.39f;
        hit.bodyYaw = -.38f;
        hit.headPitch = -.37f;
        Pose recover = look(.22f, .08f, .25f, -.14f);
        add(library, "recoil", "Hit Reaction", .9f, UPPER, rest, hit, hit, recover, recover, rest);

        Pose dodge = look(.1f, -.31f, .27f, .44f);
        dodge.bodyRoll = -.55f;
        dodge.leftArmRoll = .51f;
        dodge.rightArmPitch = -.89f;
        add(library, "dodge", "Dodge", .85f, UPPER, rest, dodge, dodge, guard, rest);

        Pose wind = raisedHand(-2.26f, -.63f);
        wind.bodyYaw = -.61f;
        wind.headYaw = .48f;
        wind.leftArmPitch = -1.12f;
        Pose swing = raisedHand(-1.21f, .41f);
        swing.bodyYaw = .51f;
        swing.headYaw = -.36f;
        swing.bodyPitch = .28f;
        swing.leftArmPitch = .37f;
        add(library, "power_swing", "Power Swing", 1.3f, UPPER, rest, guard, wind, wind, swing, swing, rest);

        Pose thrust = raisedHand(-1.49f, .08f);
        thrust.bodyPitch = .17f;
        thrust.bodyYaw = .42f;
        thrust.headYaw = -.39f;
        thrust.leftArmPitch = .26f;
        add(library, "jab", "Quick Jab", .6f, UPPER, rest, guard, thrust, guard, rest);
    }

    private static Pose raisedHand(float pitch, float roll) {
        Pose p = new Pose();
        p.rightArmPitch = pitch;
        p.rightArmRoll = roll;
        return p;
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
