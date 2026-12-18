package com.qiming.ai.wecom;

import com.qiming.ai.entity.Lead;

/**
 * 报名链接的归属解析：已归属线索不抢单，再按策略补人，最后进公海。
 * 纯函数便于单测，手机号线索的查询由调用方完成，避免在这里耦合 Mapper。
 */
public final class AiLinkOwner {

    private AiLinkOwner() {
    }

    /**
     * @param boundLead        按 external_user_id 命中的会话线索
     * @param phoneLead        PHONE_FIRST 策略下按手机号命中的历史线索，可为空
     * @param strategy         LEAD_FIRST / PHONE_FIRST / KF_DEFAULT / CAMPUS_PRINCIPAL
     * @param defaultOwnerId   客服默认顾问
     * @param campusPrincipalId 校区负责人
     */
    public static Long resolve(Lead boundLead, Lead phoneLead, String strategy,
                               Long defaultOwnerId, Long campusPrincipalId) {
        // 1. 已归属的会话线索保持不变，任何策略都不抢单
        if (boundLead != null && boundLead.getOwnerId() != null) {
            return boundLead.getOwnerId();
        }
        String mode = strategy == null ? "" : strategy.trim().toUpperCase();
        // 2. PHONE_FIRST：同手机号历史线索的负责人优先
        if ("PHONE_FIRST".equals(mode) && phoneLead != null && phoneLead.getOwnerId() != null) {
            return phoneLead.getOwnerId();
        }
        // 3. 客服默认顾问；CAMPUS_PRINCIPAL 策略故意跳过，优先用校区负责人
        if (!"CAMPUS_PRINCIPAL".equals(mode) && defaultOwnerId != null) {
            return defaultOwnerId;
        }
        // 4. 校区负责人兜底
        if (campusPrincipalId != null) {
            return campusPrincipalId;
        }
        // 5. 仍为空：CAMPUS_PRINCIPAL 策略下再用客服默认顾问收口，最后才进公海
        return defaultOwnerId;
    }
}
