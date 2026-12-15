package com.qiming.ai.org;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.ai.AiGateway;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.AiCallLog;
import com.qiming.ai.entity.AiQuota;
import com.qiming.ai.entity.OrgAiConfig;
import com.qiming.ai.mapper.AiCallLogMapper;
import com.qiming.ai.mapper.AiQuotaMapper;
import com.qiming.ai.mapper.OrgAiConfigMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 企业级 AI 模型与积分管理
 */
@RestController
@RequestMapping("/api/orgs/{orgId}/ai")
@RequiredArgsConstructor
public class OrgAiController {

    private final OrgAiConfigMapper configMapper;
    private final AiQuotaMapper quotaMapper;
    private final AiCallLogMapper callLogMapper;
    private final AiGateway gateway;

    private void requirePlatformAdmin() {
        if (!"PLATFORM_ADMIN".equals(UserContext.get().role())) {
            throw new BizException(403, "仅平台管理员可操作");
        }
    }

    @GetMapping
    public Result<Map<String, Object>> detail(@PathVariable Long orgId) {
        requirePlatformAdmin();
        OrgAiConfig own = configMapper.selectOne(new LambdaQueryWrapper<OrgAiConfig>()
                .eq(OrgAiConfig::getOrgId, orgId).last("limit 1"));
        AiQuota quota = quotaMapper.selectOne(new LambdaQueryWrapper<AiQuota>()
                .eq(AiQuota::getOrgId, orgId).last("limit 1"));
        AiGateway.AiSettings fallback = gateway.settings(0L);

        Map<String, Object> view = new LinkedHashMap<>();
        boolean useOwn = own != null && own.getApiKey() != null && !own.getApiKey().isBlank();
        view.put("mode", useOwn ? "ORG" : "PLATFORM");
        view.put("baseUrl", useOwn ? own.getBaseUrl() : fallback.baseUrl());
        view.put("model", useOwn ? own.getModel() : fallback.model());
        view.put("apiKey", useOwn && own.getApiKey() != null
                ? mask(own.getApiKey()) : "");
        view.put("temperature", own != null && own.getTemperature() != null
                ? own.getTemperature() : fallback.temperature());
        view.put("maxTokens", own != null && own.getMaxTokens() != null
                ? own.getMaxTokens() : fallback.maxTokens());
        view.put("platformBaseUrl", fallback.baseUrl());
        view.put("platformModel", fallback.model());
        view.put("platformConfigured", fallback.configured());

        int total = quota == null ? 0 : quota.getTotal();
        int used = quota == null ? 0 : quota.getUsed();
        view.put("quotaTotal", total);
        view.put("quotaUsed", used);
        view.put("quotaRemaining", Math.max(0, total - used));
        view.put("resetDate", quota == null ? null : quota.getResetDate());
        List<Map<String, Object>> logs = callLogMapper.selectList(new LambdaQueryWrapper<AiCallLog>()
                        .eq(AiCallLog::getOrgId, orgId).orderByDesc(AiCallLog::getId).last("limit 15"))
                .stream().map(log -> {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("id", log.getId());
                    item.put("scene", log.getScene());
                    item.put("model", log.getModel());
                    item.put("tokens", (log.getPromptTokens() == null ? 0 : log.getPromptTokens())
                            + (log.getCompletionTokens() == null ? 0 : log.getCompletionTokens()));
                    item.put("success", log.getSuccess());
                    item.put("errorMsg", log.getErrorMsg());
                    item.put("createdAt", log.getCreatedAt());
                    return item;
                }).toList();
        view.put("logs", logs);
        return Result.ok(view);
    }

    public record SaveRequest(String mode, String baseUrl, String apiKey, String model,
                              Double temperature, Integer maxTokens, Integer quotaTotal, Integer quotaDelta) {
    }

    @PutMapping
    public Result<Map<String, Object>> save(@PathVariable Long orgId, @RequestBody SaveRequest request) {
        requirePlatformAdmin();
        OrgAiConfig own = configMapper.selectOne(new LambdaQueryWrapper<OrgAiConfig>()
                .eq(OrgAiConfig::getOrgId, orgId).last("limit 1"));
        boolean isNew = own == null;
        if (isNew) {
            own = new OrgAiConfig();
            own.setOrgId(orgId);
        }
        String mode = request.mode() == null ? "ORG" : request.mode();
        if (request.baseUrl() != null && !request.baseUrl().isBlank()) {
            own.setBaseUrl(request.baseUrl().trim());
        }
        if (request.apiKey() != null && !request.apiKey().isBlank() && !request.apiKey().contains("****")) {
            own.setApiKey(request.apiKey().trim());
        }
        if (request.model() != null && !request.model().isBlank()) {
            own.setModel(request.model().trim());
        }
        if (request.temperature() != null) {
            own.setTemperature(request.temperature());
        }
        if (request.maxTokens() != null) {
            own.setMaxTokens(request.maxTokens());
        }
        own.setEnabled("PLATFORM".equalsIgnoreCase(mode) ? 0 : 1);
        if (isNew) {
            configMapper.insert(own);
        } else {
            configMapper.updateById(own);
        }

        AiQuota quota = quotaMapper.selectOne(new LambdaQueryWrapper<AiQuota>()
                .eq(AiQuota::getOrgId, orgId).last("limit 1"));
        if (quota == null) {
            quota = new AiQuota();
            quota.setOrgId(orgId);
            quota.setTotal(10000);
            quota.setUsed(0);
            quota.setResetDate(LocalDate.now().plusDays(30));
            quotaMapper.insert(quota);
        }
        if (request.quotaTotal() != null) {
            int total = Math.max(0, request.quotaTotal());
            quota.setTotal(total);
            if (quota.getUsed() > total) {
                quota.setUsed(total);
            }
        }
        if (request.quotaDelta() != null && request.quotaDelta() != 0) {
            int total = Math.max(0, quota.getTotal() + request.quotaDelta());
            quota.setTotal(total);
            if (quota.getUsed() > total) {
                quota.setUsed(total);
            }
        }
        quotaMapper.updateById(quota);
        return detail(orgId);
    }

    @PostMapping("/quota/reset")
    public Result<Map<String, Object>> resetUsage(@PathVariable Long orgId) {
        requirePlatformAdmin();
        AiQuota quota = quotaMapper.selectOne(new LambdaQueryWrapper<AiQuota>()
                .eq(AiQuota::getOrgId, orgId).last("limit 1"));
        if (quota == null) {
            throw new BizException("该企业还没有额度记录");
        }
        quota.setUsed(0);
        quota.setResetDate(LocalDate.now().plusDays(30));
        quotaMapper.updateById(quota);
        return detail(orgId);
    }

    @PostMapping("/test")
    public Result<Map<String, Object>> test(@PathVariable Long orgId) {
        requirePlatformAdmin();
        AiGateway.AiSettings settings = gateway.settings(orgId);
        AiGateway.AiText text = gateway.chatAs(orgId, "connectivity_test",
                "你是助手，只回复 ok", "回复 ok", "ok");
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("ok", true);
        view.put("model", settings.model());
        view.put("origin", settings.origin());
        view.put("reply", text.content());
        return Result.ok(view);
    }

    private String mask(String value) {
        if (value == null || value.length() <= 6) {
            return "******";
        }
        return value.substring(0, 3) + "****" + value.substring(value.length() - 4);
    }
}
