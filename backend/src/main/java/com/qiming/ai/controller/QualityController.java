package com.qiming.ai.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.WecomConversation;
import com.qiming.ai.entity.WecomQualityCheck;
import com.qiming.ai.mapper.WecomConversationMapper;
import com.qiming.ai.mapper.WecomQualityCheckMapper;
import com.qiming.ai.service.FeatureService;
import com.qiming.ai.service.QualityService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 企微 AI 质检：会话评分、风险词、质检统计与跟进待办
 */
@RestController
@RequestMapping("/api/wecom/quality")
@RequiredArgsConstructor
public class QualityController {

    private final QualityService qualityService;
    private final FeatureService featureService;
    private final WecomConversationMapper conversationMapper;
    private final WecomQualityCheckMapper checkMapper;
    private final ScopeService scopeService;

    @GetMapping("/list")
    public Result<List<Map<String, Object>>> list() {
        featureService.require(UserContext.orgId(), "ai_quality");
        return Result.ok(qualityService.list());
    }

    @GetMapping("/stats")
    public Result<Map<String, Object>> stats() {
        featureService.require(UserContext.orgId(), "ai_quality");
        return Result.ok(qualityService.stats());
    }

    public record CheckRequest(String externalUserId, String openKfId, Boolean useAi) {
    }

    @PostMapping("/check")
    public Result<Map<String, Object>> check(@RequestBody CheckRequest request) {
        featureService.require(UserContext.orgId(), "ai_quality");
        return Result.ok(qualityService.check(UserContext.orgId(), UserContext.userId(),
                request.externalUserId(), request.openKfId(), request.useAi() == null || request.useAi()));
    }

    public record BatchRequest(Integer limit, Boolean useAi) {
    }

    @PostMapping("/batch-check")
    public Result<Map<String, Object>> batchCheck(@RequestBody(required = false) BatchRequest request) {
        featureService.require(UserContext.orgId(), "ai_quality");
        Long orgId = UserContext.orgId();
        int limit = request == null || request.limit() == null ? 5 : Math.max(1, Math.min(request.limit(), 8));
        boolean useAi = request == null || request.useAi() == null || request.useAi();
        // 与质检列表、统计同一口径：招生顾问只批量质检自己负责的客户
        Set<String> visible = scopeService.visibleWecomExternalUserIds();
        List<WecomConversation> conversations = conversationMapper.selectList(
                        new LambdaQueryWrapper<WecomConversation>()
                                .eq(WecomConversation::getOrgId, orgId)
                                .isNotNull(WecomConversation::getExternalUserId)
                                .ne(WecomConversation::getExternalUserId, "")
                                .orderByDesc(WecomConversation::getLastMessageTime)
                                .last("limit 30")).stream()
                .filter(conversation -> visible == null || visible.contains(conversation.getExternalUserId()))
                .toList();
        List<Map<String, Object>> checked = new ArrayList<>();
        List<Map<String, Object>> skipped = new ArrayList<>();
        int done = 0;
        int skippedRecent = 0;
        for (WecomConversation conversation : conversations) {
            if (done >= limit) {
                break;
            }
            WecomQualityCheck recent = checkMapper.selectOne(new LambdaQueryWrapper<WecomQualityCheck>()
                    .eq(WecomQualityCheck::getOrgId, orgId)
                    .eq(WecomQualityCheck::getExternalUserId, conversation.getExternalUserId())
                    .ge(WecomQualityCheck::getCheckedAt, LocalDateTime.now().minusHours(24))
                    .orderByDesc(WecomQualityCheck::getId)
                    .last("limit 1"));
            // 24 小时内质检过且有新消息进来时允许重检，只看「质检时间是否已覆盖最后一条消息」
            if (recent != null && !hasNewMessageAfter(recent, conversation.getLastMessageTime())) {
                skippedRecent++;
                continue;
            }
            try {
                checked.add(qualityService.check(orgId, UserContext.userId(),
                        conversation.getExternalUserId(), conversation.getOpenKfId(), useAi));
                done++;
            } catch (BizException e) {
                Map<String, Object> skip = new LinkedHashMap<>();
                skip.put("externalUserId", conversation.getExternalUserId());
                skip.put("reason", e.getMessage());
                skipped.add(skip);
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("checked", checked);
        result.put("skipped", skipped);
        result.put("checkedCount", checked.size());
        result.put("skippedRecent", skippedRecent);
        String message = "";
        if (visible != null && conversations.isEmpty()) {
            message = "暂无可质检会话（仅显示你负责的客户）";
        } else if (checked.isEmpty() && skippedRecent > 0) {
            message = "最近 24 小时已质检且没有新消息的会话已跳过，暂无可质检的新会话";
        }
        result.put("message", message);
        return Result.ok(result);
    }

    /**
     * 家长在我方质检之后又发了新消息：最后消息时间晚于上次质检时间即可重检
     */
    private boolean hasNewMessageAfter(WecomQualityCheck check, LocalDateTime lastMessageTime) {
        return lastMessageTime != null && check.getCheckedAt() != null
                && lastMessageTime.isAfter(check.getCheckedAt());
    }

    public record PrecheckRequest(String content) {
    }

    /**
     * 发送前风险词预检：不看套餐，保证任何机构发出的消息都先过合规
     */
    @PostMapping("/precheck")
    public Result<Map<String, Object>> precheck(@RequestBody(required = false) PrecheckRequest request) {
        return Result.ok(qualityService.precheck(UserContext.orgId(),
                request == null ? null : request.content()));
    }

    @GetMapping("/{id}")
    public Result<Map<String, Object>> detail(@PathVariable Long id) {
        featureService.require(UserContext.orgId(), "ai_quality");
        return Result.ok(qualityService.detail(id));
    }

    public record TodoRequest(String content) {
    }

    @PostMapping("/{id}/todo")
    public Result<Map<String, Object>> todo(@PathVariable Long id,
                                            @RequestBody(required = false) TodoRequest request) {
        featureService.require(UserContext.orgId(), "ai_quality");
        return Result.ok(qualityService.createTodo(id, request == null ? null : request.content()));
    }

    /**
     * 结合本次会话与质检结论，由 AI 生成针对性推荐话术
     */
    @PostMapping("/{id}/suggest-replies")
    public Result<Map<String, Object>> suggestReplies(@PathVariable Long id) {
        featureService.require(UserContext.orgId(), "ai_quality");
        return Result.ok(qualityService.suggestReplies(id));
    }

    // ---------------- 风险词 ----------------

    @GetMapping("/risk-words")
    public Result<List<Map<String, Object>>> riskWords() {
        featureService.require(UserContext.orgId(), "ai_quality");
        return Result.ok(qualityService.riskWords());
    }

    @PostMapping("/risk-words")
    public Result<Map<String, Object>> saveRiskWord(@RequestBody Map<String, Object> body) {
        featureService.require(UserContext.orgId(), "ai_quality");
        return Result.ok(qualityService.saveRiskWord(body));
    }

    @DeleteMapping("/risk-words/{id}")
    public Result<Void> deleteRiskWord(@PathVariable Long id) {
        featureService.require(UserContext.orgId(), "ai_quality");
        qualityService.deleteRiskWord(id);
        return Result.ok();
    }
}
