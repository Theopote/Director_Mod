package com.director.actor.runtime;

import com.director.timeline.model.TimelineTrack;
import com.director.timeline.model.entity.ActorRouteClip;
import com.director.timeline.model.entity.EntityLookAtClip;
import java.util.List;

/** One editor-only actor pass. No temporary clips are attached to the project. */
public record ActorRehearsalFrame(TimelineTrack track,float time,List<ActorRouteClip> routes,
                                   List<EntityLookAtClip> looks,ActorAnimationDraftView pose) {}
