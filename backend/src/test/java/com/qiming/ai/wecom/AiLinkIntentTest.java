package com.qiming.ai.wecom;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 报名链接意向判定：强/弱意向与抑制词的边界，避免误发链接。
 */
class AiLinkIntentTest {

    @Test
    void strongIntentTriggersLink() {
        assertTrue(AiLinkIntent.byKeywords("可以先试听吗", 1));
        assertTrue(AiLinkIntent.byKeywords("怎么报名", 1));
        assertTrue(AiLinkIntent.byKeywords("校区在哪", 1));
    }

    @Test
    void weakIntentNeedsTwoParentTurns() {
        assertFalse(AiLinkIntent.byKeywords("多少钱", 1));
        assertTrue(AiLinkIntent.byKeywords("多少钱", 2));
    }

    @Test
    void suppressWordsVetoEvenStrongIntent() {
        assertFalse(AiLinkIntent.byKeywords("退费怎么算，顺便问下试听", 1));
        assertFalse(AiLinkIntent.byKeywords("投诉，想报名", 2));
        assertTrue(AiLinkIntent.suppressed("能退钱吗"));
    }

    @Test
    void plainQuestionDoesNotTrigger() {
        assertFalse(AiLinkIntent.byKeywords("你们几点下班", 3));
        assertFalse(AiLinkIntent.byKeywords("我们已经在学了", 3));
    }

    @Test
    void resendRequestDetected() {
        assertTrue(AiLinkIntent.resendRequested("链接打不开"));
        assertTrue(AiLinkIntent.resendRequested("没收到，再发一次"));
        assertFalse(AiLinkIntent.resendRequested("可以先试听吗"));
    }

    @Test
    void recentWindowFindsEarlierIntent() {
        // 前一轮问过试听，最后一句只是闲聊，仍应识别
        assertTrue(AiLinkIntent.byKeywords(List.of("可以先试听吗", "你们几点下班")));
        // 弱意向在最近窗口内，且窗口里家长消息 >=2 条
        assertTrue(AiLinkIntent.byKeywords(List.of("多少钱", "孩子五岁")));
        assertFalse(AiLinkIntent.byKeywords(List.of("多少钱")));
    }

    @Test
    void suppressWordAnywhereInWindowVetoes() {
        assertFalse(AiLinkIntent.byKeywords(List.of("退费怎么算", "多少钱")));
        assertFalse(AiLinkIntent.byKeywords(List.of("投诉", "可以先试听吗")));
    }

    @Test
    void bothTypeSendsTwoLinks() {
        assertEquals(List.of("TRIAL", "SHOP"), AiLinkIntent.linkKinds("BOTH"));
        assertEquals(List.of("SHOP"), AiLinkIntent.linkKinds("shop"));
        assertEquals(List.of("TRIAL"), AiLinkIntent.linkKinds("TRIAL"));
        assertEquals(List.of("TRIAL"), AiLinkIntent.linkKinds(null));
    }

    @Test
    void directLinkQuestionTriggersLink() {
        // 家长直接问报名链接：强意向，首句也应命中
        assertTrue(AiLinkIntent.byKeywords("在线报名链接是啥", 1));
        assertTrue(AiLinkIntent.byKeywords(List.of("在线报名链接是啥")));
        assertTrue(AiLinkIntent.byKeywords("试听链接发我一下", 1));
        // 同时提到退费仍一票否决
        assertFalse(AiLinkIntent.byKeywords("报名链接发我，另外退费怎么算", 2));
    }

    @Test
    void previewAndFormalShareTriggerRule() {
        // 模型意向达阈值
        assertTrue(AiLinkIntent.triggered(List.of("你好"), "TRIAL", 80, 70));
        // 模型意向未达阈值时仍可由关键词窗口兜底
        assertTrue(AiLinkIntent.triggered(List.of("在线报名链接是啥"), "TRIAL", 40, 70));
        assertFalse(AiLinkIntent.triggered(List.of("你好"), "TRIAL", 60, 70));
        // 抑制词优先于模型高分
        assertFalse(AiLinkIntent.triggered(List.of("退费怎么算"), "TRIAL", 95, 70));
        // 空窗口不触发
        assertFalse(AiLinkIntent.triggered(List.of(), "OTHER", 0, 70));
    }
}
