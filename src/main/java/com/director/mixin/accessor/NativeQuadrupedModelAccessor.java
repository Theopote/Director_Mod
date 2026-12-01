package com.director.mixin.accessor;

import net.minecraft.client.model.ModelPart;
import net.minecraft.client.render.entity.model.QuadrupedEntityModel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(QuadrupedEntityModel.class)
public interface NativeQuadrupedModelAccessor {
    @Accessor("head")
    ModelPart director$getHead();

    @Accessor("body")
    ModelPart director$getBody();

    @Accessor("rightHindLeg")
    ModelPart director$getRightHindLeg();

    @Accessor("leftHindLeg")
    ModelPart director$getLeftHindLeg();

    @Accessor("rightFrontLeg")
    ModelPart director$getRightFrontLeg();

    @Accessor("leftFrontLeg")
    ModelPart director$getLeftFrontLeg();
}
