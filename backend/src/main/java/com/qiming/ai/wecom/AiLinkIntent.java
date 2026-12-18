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
            "再发", "没收到", "打不开", "链接过期", "过期了", "重发", "再发一次", "重新发");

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
     */
    public static boolean byKeywords(String lastParent, int parentTurns) {
        if (suppressed(lastParent)) {
            return false;
        }
        if (hit(lastParent, STRONG)) {
            return true;
        }
        return hit(lastParent, WEAK) && parentTurns >= 2;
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
