package com.director.actor.runtime;

import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/** Root rotation is yaw around world Y, then local pitch X and roll Z, in degrees. */
public final class ActorRootTransform {
    private ActorRootTransform() {}
    public static Matrix4f basis(Vector3f position, float yaw, float pitch, float roll) {
        return new Matrix4f().translate(position).rotateY((float)Math.toRadians(-yaw))
                .rotateX((float)Math.toRadians(pitch)).rotateZ((float)Math.toRadians(roll));
    }
    /** Conjugate the local tilt through the standing LivingEntity model basis (X, -Y, -Z). */
    public static Quaternionf modelTilt(float pitch, float roll) {
        return new Quaternionf().rotateX((float)Math.toRadians(pitch)).rotateZ((float)Math.toRadians(-roll));
    }
}
