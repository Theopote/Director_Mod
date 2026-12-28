package com.director.lighting;

import com.director.actor.preview.ActorPreviewManager;
import com.director.actor.runtime.ActorRuntimeController;
import com.director.timeline.model.TimelineModel;
import com.director.timeline.playback.camera.TimelineCameraController;
import net.minecraft.util.math.Vec3d;
import java.util.UUID;

public final class LightAttachments {
    public static final UUID CAMERA = new UUID(0,0);
    private LightAttachments() {}

    /** Returns null when the attachment has no current sample. x/y/z are local offsets. */
    public static PointLight resolve(TimelineModel model, PointLight light) {
        UUID target=light.rig().actorId();
        if(target==null) return light;
        Vec3d position;
        float yaw,pitch;
        if(target.equals(CAMERA)) {
            var cameraController = TimelineCameraController.getInstance();
            boolean useExportCoverage = com.director.timeline.playback.TimelineSamplingContext.current().mode()
                    == com.director.timeline.playback.TimelineSamplingContext.Mode.EXPORT
                    || cameraController.isProgramPreviewMode();
            var sample = (useExportCoverage
                    ? cameraController.resolveExportSample(model.getCurrentTime())
                    : cameraController.sampleSnapshot(model.getCurrentTime())).orElse(null);
            if(sample==null) return null;
            position=sample.position();yaw=-sample.yaw();pitch=sample.pitch();
        } else {
            if(ActorRuntimeController.getInstance().poseFeedback(model,target)==null) return null;
            var entity=ActorPreviewManager.getInstance().getPreview(target);
            if(entity==null || entity.isRemoved() || entity.isInvisible()) return null;
            position=entity.getEntityPos();yaw=-entity.getYaw();pitch=entity.getPitch();
        }
        return transform(light,position,yaw,pitch);
    }

    public static PointLight transform(PointLight light,Vec3d position,float yaw,float pitch) {
        double y=Math.toRadians(yaw),p=Math.toRadians(pitch);
        double py=light.y()*Math.cos(p)-light.z()*Math.sin(p);
        double pz=light.y()*Math.sin(p)+light.z()*Math.cos(p);
        var transformed=light.at(position.x+light.x()*Math.cos(y)+pz*Math.sin(y),position.y+py,
                position.z-light.x()*Math.sin(y)+pz*Math.cos(y))
                .area(light.width(),light.height(),light.yaw()+yaw,light.pitch()+pitch);
        if(light.type()==LightType.LINE) {
            for(int i=0;i<light.anchors().size();i++) {
                var anchor=light.anchors().get(i);
                double ay=anchor.y()*Math.cos(p)-anchor.z()*Math.sin(p);
                double az=anchor.y()*Math.sin(p)+anchor.z()*Math.cos(p);
                transformed=transformed.withAnchor(i,new LightPoint(
                        transformed.x()+anchor.x()*Math.cos(y)+az*Math.sin(y),transformed.y()+ay,
                        transformed.z()-anchor.x()*Math.sin(y)+az*Math.cos(y)));
            }
        }
        return transformed;
    }
}
