package com.director.timeline.model.entity;

import com.director.dialogue.DialogueConfig;
import com.director.dialogue.SpeechBubbleStyle;

import java.util.UUID;

/**
 * 演员头顶对话气泡子片段（隶属于 {@link EntitySpawnClip}，通过演员轨道 {@code +} 按钮创建）。
 */
public class EntityDialogueClip extends EntityClip {

    private DialogueConfig config;

    public EntityDialogueClip(String name, float startTime, float endTime) {
        this(name, startTime, endTime,
                DialogueConfig.defaults(null, "你好！", SpeechBubbleStyle.SPEECH, 0, 64, 0));
    }

    public EntityDialogueClip(String name, float startTime, float endTime, DialogueConfig config) {
        super(resolveName(name, config), startTime, endTime);
        this.config = config != null
                ? config
                : DialogueConfig.defaults(null, "你好！", SpeechBubbleStyle.SPEECH, 0, 64, 0);
    }

    public EntityDialogueClip(UUID id, String name, float startTime, float endTime) {
        super(id, name, startTime, endTime);
        this.config = DialogueConfig.defaults(null, "你好！", SpeechBubbleStyle.SPEECH, 0, 64, 0);
    }

    private static String resolveName(String name, DialogueConfig cfg) {
        if (name != null && !name.isBlank()) return name;
        return DialogueConfig.summarizeText(cfg != null ? cfg.text() : null,
                cfg != null ? cfg.style() : SpeechBubbleStyle.SPEECH);
    }

    @Override
    public EntityClipType getClipType() {
        return EntityClipType.DIALOGUE;
    }

    public DialogueConfig getConfig() {
        return config;
    }

    public void setConfig(DialogueConfig config) {
        if (config != null) {
            this.config = config;
        }
    }
}
