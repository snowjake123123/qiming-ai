package com.qiming.ai.wecom;

import java.util.List;

/**
 * 报名链接意向判定：强/弱意向关键词 + 一票否决抑制词。
 * 模型返回的 intent / intentScore 优先使用，本类只在模型漏判或解析失败时兜底，
 * 同时负责识别「家长明确索要链接」的重发场景。
 */
public final class AiLinkIntent {

    /** 强意向：命中任意一个即可判定为试听/报名意向 */
    public static final List<String> STRONG = List.of(
            "试听", "试课", "体验课", "免费听", "先上一节", "约课", "预约", "报名", "怎么报", "想报",
            "报个名", "带孩子来", "来看看", "到店", "校区在哪", "地址", "什么时候有班", "最近有班",
            "还有名额吗", "还有位置吗");

    /** 弱意向：需要家长已至少发过 2 轮消息才通过，避免第一句问价就发链接 */
    public static final List<String> WEAK = List.of(
            "多少钱", "价格", "学费", "收费", "贵不贵", "几岁", "能上吗", "合适吗", "学多久", "有效果吗");

    /** 抑制词：命中即一票否决本次发链接 */
    public static final List<String> SUPPRESS = List.of(
            "退费", "退钱", "退款", "投诉", "转班", "休学", "请假", "补课", "作业", "成绩",
            "发票", "合同", "密码", "登录");

    /** 家长明确索要链接：允许走重发例外，但仍受重发冷却限制 */
    public static final List<String> RESEND = List.of(
            "再发", "重发", "重新发", "没收到", "打不开", "链接过期", "过期了",
            "发下", "发一下", "发我", "发给我", "给我发", "发过来", "发个链接", "发份", "发呀",
            "发链接", "要链接", "要报名链接", "要试听链接", "来个链接", "给个链接", "需要链接");

    private AiLinkIntent() {
    }

    public static boolean suppressed(String text) {
        return hit(text, SUPPRESS);
    }

    public static boolean strong(String text) {
        return !suppressed(text) && hit(text, STRONG);
    }

    public static boolean weak(String text) {
        return !suppressed(text) && hit(text, WEAK);
    }

    /**
     * 关键词兜底：强意向直接通过；弱意向要求家长已至少发过 2 轮消息。
     * 单条重载保留给调用方传最后一条消息的场景，正式链路使用最近消息窗口。
     */
    public static boolean byKeywords(String lastParent, int parentTurns) {
        return byKeywords(List.of(lastParent == null ? "" : lastParent), parentTurns);
    }

    /**
     * 最近消息窗口判定：避免只看最后一句漏掉前一轮的「价格 / 试听」。
     * 窗口内任一抑制词一票否决；强意向命中任一消息即通过；弱意向需窗口内家长消息 ≥2 条。
     */
    public static boolean byKeywords(List<String> recentParents, int parentTurns) {
        if (recentParents == null || recentParents.isEmpty()) {
            return false;
        }
        boolean strong = false;
        boolean weak = false;
        for (String text : recentParents) {
            if (suppressed(text)) {
                return false;
            }
            strong = strong || hit(text, STRONG);
            weak = weak || hit(text, WEAK);
        }
        return strong || (weak && parentTurns >= 2);
    }

    /** 最近窗口判定：窗口大小即家长消息轮数 */
    public static boolean byKeywords(List<String> recentParents) {
        return byKeywords(recentParents, recentParents == null ? 0 : recentParents.size());
    }

    /**
     * 正式发送与试聊预览共用的触发判定：抑制词一票否决；
     * 模型意向达到阈值，或关键词窗口命中，任一成立即触发。
     */
    public static boolean triggered(List<String> recentParents, String intent, int intentScore, int threshold) {
        if (recentParents != null) {
            for (String text : recentParents) {
                if (suppressed(text)) {
                    return false;
                }
            }
        }
        boolean modelIntent = "TRIAL".equalsIgnoreCase(intent == null ? "" : intent.trim())
                && intentScore >= threshold;
        return modelIntent || byKeywords(recentParents);
    }

    /**
     * 链接类型拆解：BOTH 必须同时下发试听与商城两条链接，不能静默降级成单一类型。
     */
    public static List<String> linkKinds(String type) {
        String normalized = type == null ? "" : type.trim().toUpperCase();
        if ("SHOP".equals(normalized)) {
            return List.of("SHOP");
        }
        if ("BOTH".equals(normalized)) {
            return List.of("TRIAL", "SHOP");
        }
        return List.of("TRIAL");
    }

    /** 家长是否明确在要链接 / 反馈没收到 */
    public static boolean resendRequested(String text) {
        return hit(text, RESEND);
    }

    private static boolean hit(String text, List<String> words) {
        if (text == null || text.isBlank()) {
            return false;
        }
        for (String word : words) {
            if (text.contains(word)) {
                return true;
            }
        }
        return false;
    }
}
