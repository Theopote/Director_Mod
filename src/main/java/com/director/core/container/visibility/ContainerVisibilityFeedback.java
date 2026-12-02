package com.director.core.container.visibility;

import com.director.i18n.DirectorI18n;
import com.director.i18n.DirectorLang;

import java.util.UUID;

/**
 * 容器可见性批量操作的瞬时 UI 反馈（供状态栏读取）。
 */
public final class ContainerVisibilityFeedback {

  private static final long COMPLETE_DISPLAY_MS = 2500L;
  private static final int FEEDBACK_BLOCK_THRESHOLD = 256;

  private record Message(UUID containerId, String name, String action, int total, int remaining,
                         boolean inProgress, boolean started, long completeUntilMs) {}

  private static volatile Message message;

  private ContainerVisibilityFeedback() {}

  public static int getFeedbackBlockThreshold() {
    return FEEDBACK_BLOCK_THRESHOLD;
  }

  public static void onTaskQueued(UUID containerId, String name, String action, int blockCount) {
    if (blockCount < FEEDBACK_BLOCK_THRESHOLD) {
      return;
    }
    message = new Message(containerId, name, action, blockCount, blockCount, true, false, 0L);
  }

  public static void onTaskProgress(UUID containerId, int remaining) {
    Message current = message;
    if (current == null || !current.inProgress || !current.containerId.equals(containerId)) {
      return;
    }
    message = new Message(current.containerId, current.name, current.action,
        current.total, Math.max(0, remaining), true, true, 0L);
  }

  public static void onTaskComplete(UUID containerId) {
    Message current = message;
    if (current == null || !current.inProgress || !current.containerId.equals(containerId)) {
      return;
    }
    message = new Message(current.containerId, current.name, current.action, current.total, 0,
        false, true, System.currentTimeMillis() + COMPLETE_DISPLAY_MS);
  }

  public static boolean hasMessage() {
    Message current = message;
    return current != null && (current.inProgress || current.completeUntilMs > System.currentTimeMillis());
  }

  public static String getStatusMessage() {
    Message current = message;
    if (current == null) {
      return null;
    }
    if (current.inProgress) {
      if (!current.started) {
        return DirectorI18n.translate(
            DirectorLang.Status.VISIBILITY_QUEUED,
            current.name != null ? current.name : "?",
            current.action != null ? current.action : "",
            current.total);
      }
      return DirectorI18n.translate(
          DirectorLang.Status.VISIBILITY_PROGRESS,
          current.name != null ? current.name : "?",
          current.action != null ? current.action : "",
          current.remaining,
          current.total);
    }
    if (current.completeUntilMs > System.currentTimeMillis() && current.name != null) {
      return DirectorI18n.translate(
          DirectorLang.Status.VISIBILITY_COMPLETE,
          current.name,
          current.action != null ? current.action : "");
    }
    return null;
  }

  public static void resetFor(UUID containerId) {
    Message current = message;
    if (current != null && current.containerId.equals(containerId)) {
      reset();
    }
  }

  public static void reset() {
    message = null;
  }
}
