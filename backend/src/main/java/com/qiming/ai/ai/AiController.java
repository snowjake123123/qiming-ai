package com.qiming.ai.ai;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.AiCallLog;
import com.qiming.ai.entity.AiQuota;
import com.qiming.ai.mapper.AiCallLogMapper;
import com.qiming.ai.mapper.AiQuotaMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/ai")
@RequiredArgsConstructor
public class AiController {

    private final AiQuotaMapper quotaMapper;
    private final AiCallLogMapper logMapper;
    private final AiGateway gateway;
    private final AiService aiService;
    private final ScopeService scopeService;
    private final com.qiming.ai.service.CreditService creditService;

    public record AskRequest(String question) {
    }

    public record LeadRequest(Long leadId) {
    }

    public record BatchCheckinRequest(List<Long> checkinIds) {
    }

    public record StudentReportRequest(Long studentId) {
    }

    public record AnnouncementRequest(String topic, String audience, String tone) {
    }

    public record MinutesRequest(String title, String text) {
    }

    @GetMapping("/quota")
    public Result<Map<String, Object>> quota() {
        Long orgId = UserContext.orgId();
        AiGateway.AiSettings settings = gateway.settings(orgId);
        Map<String, Object> view = creditService.overview(orgId);
        view.remove("rules");
        view.remove("logs");
        view.remove("recharges");
        view.put("model", settings.model());
        view.put("baseUrl", settings.baseUrl());
        view.put("modelConfigured", settings.configured());
        view.put("modelOrigin", settings.origin());
        return Result.ok(view);
    }

    @GetMapping("/logs")
    public Result<List<AiCallLog>> logs(@RequestParam(defaultValue = "30") int limit) {
        int size = Math.max(1, Math.min(limit, 200));
        return Result.ok(logMapper.selectList(new LambdaQueryWrapper<AiCallLog>()
                .eq(AiCallLog::getOrgId, UserContext.orgId())
                .orderByDesc(AiCallLog::getId).last("limit " + size)));
    }

    /**
     * AI 经营问数：校长 / 平台管理员用自然语言查经营数据
     */
    @PostMapping("/ask")
    public Result<Map<String, Object>> ask(@RequestBody AskRequest request) {
        if (!scopeService.isBoss() && !scopeService.isPlatformAdmin()) {
            throw new BizException(403, "仅校长或平台管理员可以查询经营数据");
        }
        return Result.ok(aiService.businessAsk(request.question()));
    }

    /**
     * AI 线索洞察：意向分 + 判断 + 下一步 + 话术
     */
    @PostMapping("/lead-insight")
    public Result<Map<String, Object>> leadInsight(@RequestBody LeadRequest request) {
        scopeService.requireNotTeacher();
        return Result.ok(aiService.leadInsight(request.leadId()));
    }

    /**
     * 批量生成打卡点评：一次最多 10 条
     */
    @PostMapping("/checkin-comment/batch")
    public Result<List<Map<String, Object>>> batchCheckinComment(@RequestBody BatchCheckinRequest request) {
        if (scopeService.isParent()) {
            throw new BizException(403, "家长账号不能批量生成点评");
        }
        return Result.ok(aiService.batchCheckinComment(request.checkinIds()));
    }

    /**
     * AI 学情报告：老师 / 校长可按权限查看
     */
    @PostMapping("/student-report")
    public Result<Map<String, Object>> studentReport(@RequestBody StudentReportRequest request) {
        return Result.ok(aiService.studentReport(request.studentId()));
    }

    /**
     * AI 风险预警：流失、低分、课时不足、即将到期
     */
    @GetMapping("/risk-alerts")
    public Result<Map<String, Object>> riskAlerts() {
        if (scopeService.isSales() || scopeService.isParent()) {
            throw new BizException(403, "招生顾问与家长账号不使用学员风险预警");
        }
        return Result.ok(aiService.riskAlerts());
    }

    /**
     * AI 沟通纪要：粘贴转写文本，生成纪要、待办与下一步
     */
    @PostMapping("/minutes")
    public Result<Map<String, Object>> minutes(@RequestBody MinutesRequest request) {
        if (scopeService.isParent()) {
            throw new BizException(403, "家长账号不能生成沟通纪要");
        }
        return Result.ok(aiService.minutes(request.title(), request.text()));
    }

    /**
     * AI 通知公告：正式版 / 群短版 / 朋友圈
     */
    @PostMapping("/announcement")
    public Result<Map<String, Object>> announcement(@RequestBody AnnouncementRequest request) {
        if (scopeService.isTeacher() || scopeService.isParent()) {
            throw new BizException(403, "通知公告由校长或招生顾问生成");
        }
        return Result.ok(aiService.announcement(request.topic(), request.audience(), request.tone()));
    }
}
