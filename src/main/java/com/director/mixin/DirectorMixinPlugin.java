package com.director.mixin;

import com.director.compat.SodiumRenderCompatState;
import net.fabricmc.loader.api.FabricLoader;
import org.objectweb.asm.tree.ClassNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Set;

/**
 * Mixin configuration plugin that gates optional third-party compatibility mixins
 * (e.g. {@code com.director.mixin.sodium.*}) behind runtime mod presence checks so
 * Vanilla clients and CI builds never require Sodium on the classpath.
 */
public class DirectorMixinPlugin implements IMixinConfigPlugin {
    private static final Logger LOGGER = LoggerFactory.getLogger(DirectorMixinPlugin.class);
    private static final String SODIUM_MIXIN_PREFIX = "com.director.mixin.sodium.";

    @Override
    public void onLoad(String mixinPackage) {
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
        if (mixinClassName.endsWith(".SodiumBlockRendererMixin")) {
            SodiumRenderCompatState.markBlockRendererApplied();
        } else if (mixinClassName.endsWith(".SodiumBlockOcclusionCacheMixin")) {
            SodiumRenderCompatState.markOcclusionCacheApplied();
        } else if (mixinClassName.endsWith(".SodiumDefaultFluidRendererMixin")) {
            SodiumRenderCompatState.markFluidRendererApplied();
        } else if (mixinClassName.endsWith(".SodiumLightDataAccessMixin")) {
            SodiumRenderCompatState.markLightDataAccessApplied();
        }
        LOGGER.info("[SodiumRenderCompat] Applied {} -> {} (active={})",
                mixinClassName.substring(SODIUM_MIXIN_PREFIX.length()),
                targetClassName,
                SodiumRenderCompatState.adapterSummary());
    }
}
