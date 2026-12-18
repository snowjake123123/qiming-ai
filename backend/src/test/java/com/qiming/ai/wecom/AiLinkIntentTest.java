package com.qiming.ai.wecom;

import org.junit.jupiter.api.Test;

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
}
