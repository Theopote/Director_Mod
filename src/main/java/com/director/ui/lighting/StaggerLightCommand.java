package com.director.ui.lighting;

import com.director.lighting.LightTimelineClip;
import com.director.lighting.LightTimelineSampler;
import com.director.lighting.LightTurnOn;
import com.director.lighting.PointLight;
import com.director.lighting.PointLightRuntime;
import com.director.timeline.model.TimelineModel;
import com.director.ui.timeline.commands.BaseTimelineCommand;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Random;

/** An undoable set of turn-ons across the clips that currently control a group. */
public final class StaggerLightCommand extends BaseTimelineCommand {
    public enum Order { DISTANCE, SHUFFLE, HEIGHT }

    public record Target(LightTimelineClip clip, PointLight light) {}
    private record Edit(LightTimelineClip clip, LightTurnOn before, LightTurnOn after) {}

    private final List<Edit> edits;

    private StaggerLightCommand(TimelineModel model, List<Edit> edits) {
        super(model, "stagger_lights");
        this.edits = edits.stream().filter(edit -> !java.util.Objects.equals(edit.before(), edit.after())).toList();
    }

    public static List<Target> targetsAt(TimelineModel model, String group, float time) {
        if (group.isBlank() || !Float.isFinite(time)) return List.of();
        var targets = new ArrayList<Target>();
        for (var clip : LightTimelineSampler.activeClips(model, time)) {
            var light = model.getPointLight(clip.lightId());
            if (light != null && light.group().equals(group) && !model.findTrackForClip(clip).isLocked()) {
                targets.add(new Target(clip, light));
            }
        }
        return List.copyOf(targets);
    }

    public static boolean fits(List<Target> targets, float start, float duration) {
        return !targets.isEmpty() && Float.isFinite(start) && Float.isFinite(duration) && duration > 0
                && start + duration > start
                && targets.stream().allMatch(target -> start + duration < target.clip().getEndTime());
    }

    public static StaggerLightCommand apply(TimelineModel model, List<Target> targets, PointLight origin,
                                           float start, float duration, Order order, int seed, boolean smooth) {
        if (!fits(targets, start, duration)) throw new IllegalArgumentException("Turn-on must fit inside the light clips");
        var ordered = new ArrayList<>(targets);
        Comparator<Target> byId = Comparator.comparing(target -> target.light().id());
        switch (order) {
            case DISTANCE -> ordered.sort(Comparator.<Target>comparingDouble(target -> {
                double x = target.light().x() - origin.x();
                double z = target.light().z() - origin.z();
                return x * x + z * z;
            }).thenComparing(target -> !target.light().id().equals(origin.id())).thenComparing(byId));
            case HEIGHT -> ordered.sort(Comparator.<Target>comparingDouble(target -> target.light().y()).thenComparing(byId));
            case SHUFFLE -> {
                ordered.sort(byId);
                Collections.shuffle(ordered, new Random(seed));
            }
        }
        float fade = smooth ? (ordered.size() == 1 ? duration : Math.min(.6f, duration / 3)) : 0;
        var edits = new ArrayList<Edit>();
        for (int i = 0; i < ordered.size(); i++) {
            float fraction = ordered.size() == 1 ? 0 : i / (float) (ordered.size() - 1);
            float end = Math.min(start + duration, start + (duration - fade) * fraction + fade);
            if (i == ordered.size() - 1 && (smooth || ordered.size() > 1)) end = start + duration;
            float begin = Math.max(start, end - fade);
            var clip = ordered.get(i).clip();
            edits.add(new Edit(clip, clip.turnOn(), new LightTurnOn(begin, end)));
        }
        return new StaggerLightCommand(model, edits);
    }

    public static StaggerLightCommand clear(TimelineModel model, List<Target> targets) {
        return new StaggerLightCommand(model, targets.stream()
                .map(target -> new Edit(target.clip(), target.clip().turnOn(), null)).toList());
    }

    @Override protected void doExecute() { applyEdits(true); }
    @Override protected void doUndo() { applyEdits(false); }
    @Override protected void compensateExecute() { applyEdits(false); }
    @Override protected void compensateUndo() { applyEdits(true); }
    @Override public boolean canUndo() { return !edits.isEmpty(); }
    @Override public String getDescription() { return "Edit staggered light turn-on"; }

    private void applyEdits(boolean forward) {
        if (edits.isEmpty()) return;
        edits.forEach(edit -> edit.clip().setTurnOn(forward ? edit.after() : edit.before()));
        PointLightRuntime.invalidateLogicCache();
        PointLightRuntime.update(model);
    }
}
