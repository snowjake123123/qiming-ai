package com.qiming.ai.controller;

import com.qiming.ai.common.Result;
import com.qiming.ai.service.WorkbenchSummaryService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 工作台汇总：待办 / 消息计数的唯一出口。
 *
 * <p>前端所有 badge 与概览卡都读 /api/workbench/summary，不再各自查接口再本地累加。</p>
 */
@RestController
@RequestMapping("/api/workbench")
@RequiredArgsConstructor
public class WorkbenchController {

    private final WorkbenchSummaryService summaryService;

    @GetMapping("/summary")
    public Result<Map<String, Object>> summary() {
        return Result.ok(summaryService.summary());
    }

    /**
     * 阶段 3：把「提醒」变成规则（只读接口，不做配置 UI）。
     *
     * <p>当前规则仍写在代码 / 定时任务里，这里把生效口径集中返回，
     * 后续接配置表时前端不用改协议。</p>
     */
    @GetMapping("/rules")
    public Result<Map<String, Object>> rules() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("note", "规则当前为代码内置口径，阶段 3 接入配置表后按同一份协议下发给前端");
        result.put("todoRules", List.of(
                rule("CONTRACT_SIGN_PENDING", "合同待签发", "家长签署完成后关闭；合同作废 / 重签 5 秒内关闭"),
                rule("LESSON_ROLLCALL_MISSED", "课次未点名", "课程结束仍未点名时生成，点名后关闭"),
                rule("LESSON_FINISH_PENDING", "待结课", "课次到期未结课时生成"),
                rule("MAKEUP_PENDING", "补课待安排", "请假通过且当天无课次时生成"),
                rule("PAY_RECONCILE_DIFF", "对账差异", "T-1 对账出现差异时生成，补单 / 冲正后关闭"),
                rule("PAYROLL_CONFIRM", "课酬待确认", "月度课酬生成后提醒确认"),
                rule("RENEWAL_SUPPORT", "续费支撑", "课后测验完成率低的学员生成续费跟进待办")));
        result.put("messageRules", List.of(
                rule("LESSON_REMIND", "上课提醒", "开课前 1 天 / 2 小时按模板推送，渠道未配置降级站内信"),
                rule("RENEW_EXPIRE", "续费到期提醒", "剩余课时 ≤ 阈值时推送，营销类可退订"),
                rule("CONTRACT_SIGN", "合同待签", "合同生成后推送家长，作废后不再重发"),
                rule("REFUND_DONE", "退费完成", "退费通过并登记退款方式后推送")));
        return Result.ok(result);
    }

    private Map<String, Object> rule(String code, String name, String rule) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("code", code);
        item.put("name", name);
        item.put("rule", rule);
        return item;
    }
}
