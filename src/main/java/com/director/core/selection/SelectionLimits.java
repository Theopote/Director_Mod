package com.director.core.selection;

import com.director.config.DirectorConfig;

public final class SelectionLimits {
    public static final int DEFAULT_MAX_BLOCKS = 100_000;
    public static final int ABSOLUTE_MAX_BLOCKS = 200_000;

    private SelectionLimits() {}

    public static int maxBlocks() {
        int configured = DirectorConfig.getConfig().performance.maxSelectedBlocks;
        return Math.max(1, Math.min(configured, ABSOLUTE_MAX_BLOCKS));
    }

    public static int remaining(int currentSize) {
        return Math.max(0, maxBlocks() - Math.max(0, currentSize));
    }
}
