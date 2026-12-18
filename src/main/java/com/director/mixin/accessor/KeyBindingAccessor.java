package com.director.mixin.accessor;

import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Exposes the currently bound key for a {@link KeyBinding}.
 * Yarn name {@code boundKey} is remapped correctly in production JARs via Mixin.
 */
@Mixin(KeyBinding.class)
public interface KeyBindingAccessor {

    @Accessor("boundKey")
    InputUtil.Key director$getBoundKey();
}
