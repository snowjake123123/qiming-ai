package com.qiming.ai.wecom;

import com.qiming.ai.entity.Lead;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 链接归属策略：不抢已归属线索，PHONE_FIRST / KF_DEFAULT / CAMPUS_PRINCIPAL 各自生效。
 */
class AiLinkOwnerTest {

    private Lead lead(Long ownerId) {
        Lead lead = new Lead();
        lead.setOwnerId(ownerId);
        return lead;
    }

    @Test
    void boundLeadOwnerIsNeverStolen() {
        assertEquals(9L, AiLinkOwner.resolve(lead(9L), lead(2L), "PHONE_FIRST", 3L, 4L));
        assertEquals(9L, AiLinkOwner.resolve(lead(9L), null, "CAMPUS_PRINCIPAL", 3L, 4L));
    }

    @Test
    void phoneFirstUsesPhoneLeadOwnerBeforeDefault() {
        assertEquals(2L, AiLinkOwner.resolve(null, lead(2L), "PHONE_FIRST", 3L, 4L));
        // 没有手机号线索时退回默认顾问
        assertEquals(3L, AiLinkOwner.resolve(null, null, "PHONE_FIRST", 3L, 4L));
    }

    @Test
    void kfDefaultUsesDefaultOwnerThenCampus() {
        assertEquals(3L, AiLinkOwner.resolve(null, lead(2L), "KF_DEFAULT", 3L, 4L));
        assertEquals(4L, AiLinkOwner.resolve(null, null, "KF_DEFAULT", null, 4L));
        assertNull(AiLinkOwner.resolve(null, null, "KF_DEFAULT", null, null));
    }

    @Test
    void campusPrincipalGoesFirstForItsStrategy() {
        assertEquals(4L, AiLinkOwner.resolve(null, null, "CAMPUS_PRINCIPAL", 3L, 4L));
        assertEquals(3L, AiLinkOwner.resolve(null, null, "CAMPUS_PRINCIPAL", 3L, null));
    }

    @Test
    void noOwnerFallsIntoPublicPool() {
        assertNull(AiLinkOwner.resolve(null, null, "LEAD_FIRST", null, null));
    }
}
