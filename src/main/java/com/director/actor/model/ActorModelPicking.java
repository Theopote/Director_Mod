package com.director.actor.model;

import com.director.actor.rig.skeleton.RigWorldPose;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.Vec3d;
import org.joml.Vector3f;
import java.util.Optional;

/** Ray tests in each cuboid's local space, including bone rotation and nonuniform scale. */
public final class ActorModelPicking {
    private ActorModelPicking() {}
    public static Optional<Vec3d> raycast(CustomModelDefinition model, RigWorldPose pose, Vec3d start, Vec3d end) {
        Vec3d closest=null;
        for (var cuboid:model.cuboids()) {
            int bone=pose.rig().findBoneIndex(cuboid.boneId());
            if (bone<0) continue;
            var matrix=pose.transform(bone);
            if (!matrix.isFinite() || Math.abs(matrix.determinant())<1e-10f) continue;
            var inverse=new org.joml.Matrix4f(matrix).invert();
            var a=inverse.transformPosition(new Vector3f((float)start.x,(float)start.y,(float)start.z));
            var b=inverse.transformPosition(new Vector3f((float)end.x,(float)end.y,(float)end.z));
            var o=cuboid.offset();var s=cuboid.size();
            var box=new Box(o.x,o.y,o.z,o.x+s.x,o.y+s.y,o.z+s.z);
            var localStart=new Vec3d(a.x,a.y,a.z);
            var hit=box.contains(localStart)?Optional.of(localStart):box.raycast(localStart,new Vec3d(b.x,b.y,b.z));
            if (hit.isEmpty()) continue;
            var p=matrix.transformPosition(new Vector3f((float)hit.get().x,(float)hit.get().y,(float)hit.get().z));
            var world=new Vec3d(p.x,p.y,p.z);
            if (closest==null || start.squaredDistanceTo(world)<start.squaredDistanceTo(closest)) closest=world;
        }
        return Optional.ofNullable(closest);
    }
}
