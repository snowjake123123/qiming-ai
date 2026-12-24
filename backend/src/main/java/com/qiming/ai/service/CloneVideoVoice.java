package com.qiming.ai.service;

import java.util.List;

/**
 * 克隆人视频预置音色：以免费 TTS 为基底，通过音高/语速整形得到男声、女声、童声等稳定可复现的音色。
 * pitch 为音高倍率（>1 更明亮/幼态，<1 更沉稳），最终成片时长由文案预估秒数控制。
 */
public final class CloneVideoVoice {

    private CloneVideoVoice() {
    }

    public record Voice(String code, String name, String description, double pitch, boolean defaultVoice) {
    }

    private static final List<Voice> VOICES = List.of(
            new Voice("female_warm", "女声 · 亲切", "自然亲切的女声，适合日常口播、家长沟通", 1.00, true),
            new Voice("female_bright", "女声 · 清亮", "更明亮的年轻女声，适合活动通知、课程推荐", 1.06, false),
            new Voice("male_steady", "男声 · 沉稳", "低沉稳重的男声，适合校长 / 机构负责人出镜", 0.86, false),
            new Voice("male_youth", "男声 · 清朗", "清晰年轻的男声，适合老师、顾问口播", 0.93, false),
            new Voice("child_lively", "童声 · 活泼", "轻快童声，适合节日祝福、儿童内容", 1.16, false)
    );

    public static List<Voice> all() {
        return VOICES;
    }

    public static Voice defaultVoice() {
        return VOICES.stream().filter(Voice::defaultVoice).findFirst().orElse(VOICES.get(0));
    }

    public static Voice find(String code) {
        if (code == null || code.isBlank()) {
            return defaultVoice();
        }
        String key = code.trim();
        return VOICES.stream().filter(voice -> voice.code().equalsIgnoreCase(key)).findFirst().orElse(null);
    }
}
