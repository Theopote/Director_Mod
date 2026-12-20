package com.director.mixin;

import com.director.compat.SodiumRenderCompatState;
import net.fabricmc.loader.api.FabricLoader;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Set;

/**
 * Mixin configuration plugin that gates optional third-party compatibility mixins
 * (e.g. {@code com.director.mixin.sodium.*}) behind runtime mod presence checks so
 * Vanilla clients and CI builds never require Sodium on the classpath (DIR-061-01).
 *
 * <p>Verifies that injected handler methods are actually present in the transformed
 * {@link ClassNode} inside {@link #postApply} instead of blindly assuming {@code require = 0}
 * succeeded.</p>
 */
public class DirectorMixinPlugin implements IMixinConfigPlugin {
    private static final Logger LOGGER = LoggerFactory.getLogger(DirectorMixinPlugin.class);
    private static final String SODIUM_MIXIN_PREFIX = "com.director.mixin.sodium.";
    private static boolean versionLogged;

    @Override
    public void onLoad(String mixinPackage) {
        if (!versionLogged && isSodiumLoaded()) {
            versionLogged = true;
            String ver = SodiumRenderCompatState.sodiumVersion();
            if (SodiumRenderCompatState.isSupportedSodiumVersion()) {
                LOGGER.info("[SodiumRenderCompat] Detected Sodium {} (validated contract: {}x); optional mixins enabled.",
                        ver, SodiumRenderCompatState.SUPPORTED_SODIUM_VERSION_PREFIX);
            } else {
                LOGGER.warn("[SodiumRenderCompat] Detected unverified Sodium version {} (validated contract: {}x); "
                                + "optional mixins will attempt safe best-effort injection and degrade gracefully if signatures changed.",
                        ver, SodiumRenderCompatState.SUPPORTED_SODIUM_VERSION_PREFIX);
            }
        }
    }

    @Override
    public String getRefMapperConfig() {
        return null;
    }

    @Override
    public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
        return shouldApplyMixin(mixinClassName, isSodiumLoaded());
    }

    /** Package-visible pure helper for deterministic unit testing. */
    static boolean shouldApplyMixin(String mixinClassName, boolean sodiumLoaded) {
        if (mixinClassName != null && mixinClassName.startsWith(SODIUM_MIXIN_PREFIX)) {
            return sodiumLoaded;
        }
        return true;
    }

    /** Package-visible helper verifying an expected injected method exists in the transformed class. */
    static boolean hasMethodPrefix(ClassNode targetClass, String methodPrefix) {
        if (targetClass == null || targetClass.methods == null || methodPrefix == null) {
            return false;
        }
        for (MethodNode m : targetClass.methods) {
            if (m != null && m.name != null && m.name.contains(methodPrefix)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isSodiumLoaded() {
        try {
            return FabricLoader.getInstance().isModLoaded("sodium");
        } catch (Throwable ignored) {
            return false;
        }
    }

    @Override
    public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
    }

    @Override
    public List<String> getMixins() {
        return null;
    }

    @Override
    public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
    }

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
        if (mixinClassName == null || !mixinClassName.startsWith(SODIUM_MIXIN_PREFIX)) {
            return;
        }
        String shortName = mixinClassName.substring(SODIUM_MIXIN_PREFIX.length());
        boolean verified = false;
        if (mixinClassName.endsWith(".SodiumBlockRendererMixin")) {
            verified = hasMethodPrefix(targetClass, "director$onSodiumRenderModel");
            if (verified) SodiumRenderCompatState.markBlockRendererApplied();
        } else if (mixinClassName.endsWith(".SodiumBlockOcclusionCacheMixin")) {
            verified = hasMethodPrefix(targetClass, "director$onSodiumShouldDrawSide");
            if (verified) SodiumRenderCompatState.markOcclusionCacheApplied();
        } else if (mixinClassName.endsWith(".SodiumDefaultFluidRendererMixin")) {
            verified = hasMethodPrefix(targetClass, "director$onSodiumRenderFluid");
            if (verified) SodiumRenderCompatState.markFluidRendererApplied();
        } else if (mixinClassName.endsWith(".SodiumLightDataAccessMixin")) {
            verified = hasMethodPrefix(targetClass, "director$onSodiumComputeLight");
            if (verified) SodiumRenderCompatState.markLightDataAccessApplied();
        } else if (mixinClassName.endsWith(".SodiumLevelSliceMixin")) {
            verified = hasMethodPrefix(targetClass, "director$getClientWorld");
            if (verified) SodiumRenderCompatState.markLevelSliceApplied();
        } else if (mixinClassName.endsWith(".SodiumRenderSectionManagerMixin")) {
            verified = hasMethodPrefix(targetClass, "director$onSodiumCreateRebuildTask");
            if (verified) SodiumRenderCompatState.markSectionManagerApplied();
        } else if (mixinClassName.endsWith(".SodiumRenderSectionMixin")) {
            verified = hasMethodPrefix(targetClass, "director$onSodiumSetLastUploadFrame");
            if (verified) SodiumRenderCompatState.markUploadAckApplied();
        }

        if (verified) {
            LOGGER.info("[SodiumRenderCompat] Verified injection {} -> {} (status={} applied={})",
                    shortName, targetClassName,
                    SodiumRenderCompatState.status(), SodiumRenderCompatState.adapterSummary());
        } else {
            SodiumRenderCompatState.markHookInjectionFailed();
            LOGGER.warn("[SodiumRenderCompat] Mixin {} did NOT inject expected handler into {} (Sodium version={}); "
                            + "status={}.",
                    shortName, targetClassName, SodiumRenderCompatState.sodiumVersion(),
                    SodiumRenderCompatState.status());
        }
    }
}
