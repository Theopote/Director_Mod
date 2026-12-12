package com.director.persistence;

import com.director.i18n.DirectorI18n;
import com.director.i18n.DirectorLang;
import net.minecraft.client.MinecraftClient;
import org.jetbrains.annotations.Nullable;

/**
 * 将持久化保存结果即时通知给玩家（聊天栏）。
 */
public final class PersistenceUserNotifier {

    private PersistenceUserNotifier() {
    }

    public static void notifySaveFailureIfNeeded(@Nullable MinecraftClient client) {
        if (client == null || client.player == null || !PersistenceSaveStatus.hasSaveFailure()) {
            return;
        }
        var reasons = PersistenceSaveStatus.failures().stream()
                .map(failure -> DirectorI18n.translate(domainKey(failure.domain())) + " "
                        + shownDetail(failure.detail()))
                .toList();
        if (!reasons.isEmpty()) {
            String message = DirectorI18n.translate(DirectorLang.Status.SAVE_FAILED_ADVISORY, String.join(" ", reasons));
            client.player.sendMessage(net.minecraft.text.Text.literal(message), false);
        }
    }

    private static String domainKey(PersistenceSaveStatus.Domain domain) {
        return switch (domain) {
            case TIMELINE -> DirectorLang.Status.SAVE_LAMP_TIMELINE;
            case ACTOR -> DirectorLang.Status.SAVE_LAMP_ACTOR;
            case CONTAINER -> DirectorLang.Status.SAVE_LAMP_CONTAINER;
            case ANIMATION -> DirectorLang.Status.SAVE_LAMP_ANIMATION;
        };
    }

    private static String shownDetail(String detail) {
        if (detail == null || detail.isBlank()) return "";
        return detail.startsWith("gui.") ? DirectorI18n.translate(detail) : detail;
    }
}
