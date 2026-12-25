package com.qiming.ai.service;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 待办的统一跳转落点：前端只按 target.path 跳，不再各自拼路由。
 *
 * <p>落点原则：
 * 1）审批类落到「能一次办成」的地方——退费直接打开退费台账的审批抽屉（字段完整），
 *    请假 / 异动落到各自审批页，赠课类落到订单页；
 * 2）业务类落到对应业务页，不再把用户丢回工作台。</p>
 */
public final class TodoTargetService {

    private TodoTargetService() {
    }

    /**
     * @return {type, id, path}；无法定位业务对象时返回 null，前端不显示「去处理」
     */
    public static Map<String, Object> target(String type, Long refId) {
        String path = path(type);
        if (path == null) {
            return null;
        }
        Map<String, Object> target = new LinkedHashMap<>();
        target.put("type", targetType(type));
        target.put("id", refId);
        target.put("path", refId == null ? path : path.replace("{id}", String.valueOf(refId)));
        return target;
    }

    private static String targetType(String type) {
        if (type == null) {
            return "BUSINESS";
        }
        if (type.endsWith("_APPROVAL")) {
            return "APPROVAL";
        }
        return switch (type) {
            case "CONTRACT_SIGN_PENDING", "CONTRACT_REGENERATE", "CONTRACT_RENEW" -> "CONTRACT";
            case "LESSON_ROLLCALL_MISSED", "LESSON_FINISH_PENDING", "LESSON_OVERDRAFT",
                 "ATTENDANCE_EXCEPTION" -> "LESSON";
            case "PAY_RECONCILE_DIFF", "PAY_UNCLAIMED", "PAY_REFUND_FAILED", "ORDER_AMOUNT_PENDING",
                 "PAYMENT_LOCKED_MONTH", "PAYROLL_CONFIRM" -> "PAYMENT";
            default -> "BUSINESS";
        };
    }

    private static String path(String type) {
        if (type == null) {
            return null;
        }
        return switch (type) {
            // 审批：退费落到退费台账抽屉，字段完整可一次通过
            case "LEAVE_APPROVAL" -> "/pc/leave";
            case "REFUND_APPROVAL" -> "/pc/orders?tab=refund&refundId={id}";
            case "STUDENT_CHANGE_APPROVAL" -> "/pc/student-changes";
            case "ORDER_GIFT_APPROVAL", "GIFT_REVOKE_APPROVAL" -> "/pc/orders?tab=orders";
            // 合同：合同区在订单页
            case "CONTRACT_SIGN_PENDING", "CONTRACT_REGENERATE", "CONTRACT_RENEW" -> "/pc/orders?tab=orders";
            // 财务
            case "PAY_RECONCILE_DIFF", "PAY_UNCLAIMED" -> "/pc/pay-reconcile";
            case "PAY_REFUND_FAILED" -> "/pc/orders?tab=refunds";
            case "ORDER_AMOUNT_PENDING" -> "/pc/orders?tab=orders";
            case "PAYMENT_LOCKED_MONTH" -> "/pc/month-close";
            case "PAYROLL_CONFIRM" -> "/pc/payroll";
            case "MSG_SEND_ALERT", "NOTICE_SEND_FAILED" -> "/pc/message-center";
            case "AI_CREDIT_ALERT" -> "/pc/credits";
            // 教务
            case "LESSON_ROLLCALL_MISSED", "LESSON_FINISH_PENDING", "LESSON_OVERDRAFT",
                 "ATTENDANCE_EXCEPTION" -> "/pc/classes";
            case "MAKEUP_PENDING" -> "/pc/makeups";
            case "ASSESSMENT_FAILED" -> "/pc/assessments";
            case "PAYMENT_RECEIVED", "MANUAL" -> "/pc/students";
            case "RENEWAL_SUPPORT" -> "/pc/renewals";
            case "SURVEY_FOLLOWUP" -> "/pc/survey";
            case "PARENT_MEETING" -> "/pc/parent-meetings";
            case "DORMANT_WAKE" -> "/pc/dormant";
            case "OUTREACH_HANDOFF", "OUTREACH_REPLY" -> "/pc/outreach";
            case "WECOM_INHERIT_READD", "STAFF_LEAVE_HANDOVER" -> "/pc/staff";
            case "TRIAL_NO_SHOW" -> "/pc/trials";
            case "AI_HANDOFF", "AI_HANDOFF_PARENT", "QUALITY_RISK_ALERT", "QUALITY_FOLLOW" -> "/pc/leads";
            case "HANDOVER" -> "/pc/staff";
            default -> null;
        };
    }
}
