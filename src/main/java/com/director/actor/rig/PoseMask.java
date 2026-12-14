package com.director.actor.rig;

/**
 * PoseMask v1.0
 *
 * <p>姿态控制权掩码，声明谁有控制权。
 *
 * <p>用于 Animation 和 RigProfile 混合时，决定哪些部位由哪个系统控制。
 *
 * @author Director Team
 * @version 1.0
 */
public final class PoseMask {

    /** 身体控制权 */
    public boolean body = false;

    /** 头部控制权 */
    public boolean head = false;

    /** 手臂控制权 */
    public boolean arms = false;

    /** 腿部控制权 */
    public boolean legs = false;

    // Manually constructed legacy masks use the paired switches for both sides.
    private boolean leftArm = true, rightArm = true, leftLeg = true, rightLeg = true;

    public static PoseMask forBones(java.util.Set<String> bones) {
        PoseMask mask = none();
        mask.body = bones.contains("body");
        mask.head = bones.contains("head");
        mask.leftArm = bones.contains("left_arm");
        mask.rightArm = bones.contains("right_arm");
        mask.leftLeg = bones.contains("left_leg");
        mask.rightLeg = bones.contains("right_leg");
        mask.arms = mask.leftArm || mask.rightArm;
        mask.legs = mask.leftLeg || mask.rightLeg;
        return mask;
    }

    public boolean controlsLeftArm() { return arms && leftArm; }
    public boolean controlsRightArm() { return arms && rightArm; }
    public boolean controlsLeftLeg() { return legs && leftLeg; }
    public boolean controlsRightLeg() { return legs && rightLeg; }

    /**
     * 创建完全控制掩码（所有部位）。
     *
     * @return 完全控制掩码
     */
    public static PoseMask full() {
        PoseMask m = new PoseMask();
        m.body = true;
        m.head = true;
        m.arms = true;
        m.legs = true;
        return m;
    }

    /**
     * 创建无控制掩码（所有部位都不控制）。
     *
     * @return 无控制掩码
     */
    public static PoseMask none() {
        return new PoseMask();
    }
}
