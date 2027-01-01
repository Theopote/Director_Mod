package com.director.i18n;

import com.director.timeline.model.TrackType;

/**
 * 时间线轨道类型名称/描述的 lang 键解析（{@code gui.director.timeline.track.{type}.*}）。
 */
public final class TrackI18n {

    private static final String PREFIX = "gui.director.timeline.track.";

    private TrackI18n() {
    }

    public static String nameKey(TrackType type) {
        return PREFIX + type.name().toLowerCase() + ".name";
    }

    public static String descKey(TrackType type) {
        return PREFIX + type.name().toLowerCase() + ".desc";
    }

    public static String name(TrackType type) {
        String key = nameKey(type);
        String translated = DirectorI18n.translate(key);
        if (type == TrackType.PARTICLE && key.equals(translated)) {
            return "粒子特效";
        }
        return translated;
    }

    public static String description(TrackType type) {
        String key = descKey(type);
        String translated = DirectorI18n.translate(key);
        if (type == TrackType.PARTICLE && key.equals(translated)) {
            return "在指定时间点与世界坐标触发烟花、喷泉、爆炸尘等确定性粒子效果";
        }
        return translated;
    }

    public static String iconAndName(TrackType type) {
        return type.getIcon() + " " + name(type);
    }
}
