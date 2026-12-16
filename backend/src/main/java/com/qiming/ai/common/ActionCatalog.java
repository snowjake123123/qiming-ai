package com.qiming.ai.common;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 操作级权限的动作字典（46 个）。
 *
 * <p>字典是系统内置的：随版本升级按 {@code action_code} upsert，不删除旧动作，
 * 避免历史日志里的动作编码变成孤儿。{@code defaultRoles} 只用于首次初始化与
 * 「角色基线」判断（角色本身是否可能拥有该动作），机构可以在
 * {@code sys_action_perm} 里把它关掉，但不能把动作授予基线之外的角色。</p>
 */
public final class ActionCatalog {

    /** 可由机构配置的角色（平台管理员只在平台侧配置，不进入机构矩阵编辑） */
    public static final List<String> CONFIG_ROLES = List.of("BOSS", "SALES", "TEACHER", "FINANCE");

    public record Action(String code, String name, String module, String riskLevel,
                         List<String> defaultRoles, boolean needReason) {
    }

    public static final List<Action> ACTIONS = List.of(
            // 线索
            new Action("lead.assign", "分配/改派线索", "线索", "MID", List.of("BOSS", "SALES"), false),
            new Action("lead.release", "释放/回收线索", "线索", "MID", List.of("BOSS", "SALES"), true),
            new Action("lead.export", "导出线索", "线索", "HIGH", List.of("BOSS"), false),
            // 订单
            new Action("order.create", "开单", "订单", "MID", List.of("BOSS", "SALES"), false),
            new Action("order.discount", "超阈值优惠", "订单", "HIGH", List.of("BOSS"), true),
            new Action("order.editAmount", "改金额/改课时", "订单", "HIGH", List.of("BOSS", "FINANCE"), true),
            new Action("order.backfill", "待定价补录", "订单", "HIGH", List.of("BOSS", "FINANCE"), true),
            new Action("order.cancel", "取消订单", "订单", "HIGH", List.of("BOSS", "FINANCE"), true),
            // 顾问只导出本人负责学员的订单（数据范围在导出接口里收窄），便于顾问自查跟单
            new Action("order.export", "导出订单", "订单", "MID", List.of("BOSS", "FINANCE", "SALES"), false),
            // 退费
            new Action("refund.apply", "发起退费", "退费", "MID", List.of("BOSS", "SALES", "FINANCE"), true),
            new Action("refund.approve", "退费审批", "退费", "CRITICAL", List.of("BOSS", "FINANCE", "PLATFORM_ADMIN"), true),
            new Action("refund.backfill", "退费凭证补录", "退费", "HIGH", List.of("BOSS", "FINANCE"), true),
            // 赠课
            new Action("gift.apply", "赠课申请", "赠课", "MID", List.of("BOSS", "SALES"), true),
            new Action("gift.approve", "赠课审批", "赠课", "HIGH", List.of("BOSS", "FINANCE", "PLATFORM_ADMIN"), true),
            new Action("gift.revoke", "赠课撤销申请", "赠课", "MID", List.of("BOSS", "SALES", "FINANCE"), true),
            new Action("gift.revokeApprove", "赠课撤销审批", "赠课", "HIGH", List.of("BOSS", "FINANCE", "PLATFORM_ADMIN"), true),
            // 合同
            new Action("contract.generate", "生成合同", "合同", "MID", List.of("BOSS", "SALES"), false),
            new Action("contract.submit", "提交签署", "合同", "MID", List.of("BOSS", "SALES"), false),
            new Action("contract.sign", "代签/登记签署", "合同", "HIGH", List.of("BOSS"), true),
            new Action("contract.void", "作废合同", "合同", "CRITICAL", List.of("BOSS", "FINANCE", "PLATFORM_ADMIN"), true),
            new Action("contract.resign", "重签合同", "合同", "HIGH", List.of("BOSS", "FINANCE", "PLATFORM_ADMIN"), true),
            new Action("contract.supplement", "生成补充协议", "合同", "HIGH", List.of("BOSS", "FINANCE", "PLATFORM_ADMIN"), true),
            new Action("contract.export", "导出合同", "合同", "HIGH", List.of("BOSS", "FINANCE"), false),
            // 课酬
            new Action("payroll.generate", "生成课酬", "课酬", "HIGH", List.of("BOSS", "FINANCE"), false),
            new Action("payroll.rule", "改课酬规则/单价", "课酬", "CRITICAL", List.of("BOSS", "FINANCE"), true),
            new Action("payroll.confirm", "确认课酬", "课酬", "HIGH", List.of("BOSS", "FINANCE"), false),
            new Action("payroll.pay", "标记发放", "课酬", "CRITICAL", List.of("BOSS", "FINANCE"), true),
            new Action("payroll.void", "作废课酬", "课酬", "HIGH", List.of("BOSS", "FINANCE"), true),
            new Action("payroll.reverse", "冲正", "课酬", "CRITICAL", List.of("BOSS", "FINANCE"), true),
            new Action("payroll.supplement", "跨月补发", "课酬", "HIGH", List.of("BOSS", "FINANCE"), true),
            // 学员
            new Action("student.transfer", "转班/转校区", "学员", "HIGH", List.of("BOSS", "SALES"), true),
            new Action("student.leave", "退班", "学员", "HIGH", List.of("BOSS", "SALES", "FINANCE"), true),
            new Action("student.merge", "合并学员", "学员", "CRITICAL", List.of("BOSS"), true),
            // 教务
            new Action("lesson.cancel", "取消课次", "教务", "HIGH", List.of("BOSS", "TEACHER"), true),
            new Action("lesson.rollcallOverride", "改考勤/补点名", "教务", "HIGH", List.of("BOSS"), true),
            new Action("lesson.finishOverride", "强制结课", "教务", "HIGH", List.of("BOSS"), true),
            // 财务
            new Action("invoice.issue", "开票", "财务", "HIGH", List.of("BOSS", "FINANCE"), false),
            new Action("invoice.void", "红冲发票", "财务", "CRITICAL", List.of("BOSS", "FINANCE"), true),
            new Action("monthClose.lock", "月结锁定", "财务", "CRITICAL", List.of("BOSS", "PLATFORM_ADMIN"), true),
            new Action("monthClose.unlock", "解锁月结", "财务", "CRITICAL", List.of("BOSS", "PLATFORM_ADMIN"), true),
            // 支付对账：补单 / 冲正 / 忽略差异，冲正原因在服务内强制校验
            new Action("pay.reconcile", "支付对账处理", "财务", "HIGH", List.of("BOSS", "FINANCE"), false),
            // 报表
            new Action("report.viewAll", "跨校区看数", "报表", "MID", List.of("BOSS", "FINANCE", "PLATFORM_ADMIN"), false),
            new Action("report.export", "导出报表", "报表", "MID", List.of("BOSS", "FINANCE"), false),
            // 系统
            new Action("staff.create", "新建员工", "系统", "HIGH", List.of("BOSS"), false),
            new Action("staff.role", "改角色", "系统", "CRITICAL", List.of("BOSS"), true),
            new Action("campus.edit", "校区增改", "系统", "HIGH", List.of("BOSS"), false),
            new Action("permission.edit", "改权限配置", "系统", "CRITICAL", List.of("BOSS", "PLATFORM_ADMIN"), true)
    );

    private static final Map<String, Action> BY_CODE = new LinkedHashMap<>();

    static {
        for (Action action : ACTIONS) {
            BY_CODE.put(action.code(), action);
        }
    }

    private ActionCatalog() {
    }

    public static Action get(String code) {
        return code == null ? null : BY_CODE.get(code.trim());
    }

    public static List<String> codes() {
        return List.copyOf(BY_CODE.keySet());
    }
}
