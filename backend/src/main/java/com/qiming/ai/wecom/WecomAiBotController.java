package com.qiming.ai.wecom;

import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.service.FeatureService;
import com.qiming.ai.service.WecomAiBotService;
import com.qiming.ai.service.WecomAiBotToolRegistry;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 企微 AI 助理管理端接口：配置、状态、绑定、审计与统计。
 * 管理接口仅校长 / 平台管理员可用；/me 接口所有内部员工可查看自己的绑定与使用指南。
 */
@RestController
@RequestMapping("/api/wecom/ai-bot")
@RequiredArgsConstructor
public class WecomAiBotController {

    private final WecomAiBotService botService;
    private final WecomAiBotToolRegistry toolRegistry;
    private final ScopeService scopeService;
    private final FeatureService featureService;

    @GetMapping("/overview")
    public Result<Map<String, Object>> overview() {
        return Result.ok(botService.overview(UserContext.orgId(), UserContext.userId()));
    }

    @GetMapping("/me")
    public Result<Map<String, Object>> me() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("myBinding", botService.myBinding(UserContext.orgId(), UserContext.userId()));
        result.put("commands", botService.commandHelp());
        result.put("featureEnabled", featureService.flags(UserContext.orgId()).getOrDefault("wecom_ai_bot", true));
        return Result.ok(result);
    }

    @PostMapping("/me/bind-code")
    public Result<Map<String, Object>> myBindCode(HttpServletRequest request) {
        requireFeature();
        Long orgId = UserContext.orgId();
        Long userId = UserContext.userId();
        return Result.ok(botService.generateBindCode(orgId, userId, userId, UserContext.get().name(), clientIp(request)));
    }

    @GetMapping("/config")
    public Result<Map<String, Object>> config() {
        requireManage();
        requireFeature();
        Long orgId = UserContext.orgId();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("config", botService.configView(orgId));
        result.put("toolCatalog", toolRegistry.catalog());
        result.put("roleOptions", botService.roleOptions(orgId));
        result.put("campuses", botService.campuses(orgId));
        return Result.ok(result);
    }

    @PutMapping("/config")
    public Result<Map<String, Object>> saveConfig(@RequestBody Map<String, Object> body, HttpServletRequest request) {
        requireManage();
        requireFeature();
        return Result.ok(botService.saveConfig(UserContext.orgId(), UserContext.userId(),
                UserContext.get().name(), body, clientIp(request)));
    }

    @PostMapping("/test")
    public Result<Map<String, Object>> test() {
        requireManage();
        return Result.ok(botService.test(UserContext.orgId()));
    }

    @PostMapping("/reload")
    public Result<Map<String, Object>> reload() {
        requireManage();
        return Result.ok(botService.reload(UserContext.orgId()));
    }

    @GetMapping("/bindings")
    public Result<Map<String, Object>> bindings(@RequestParam(required = false) String keyword,
                                                @RequestParam(required = false) String role,
                                                @RequestParam(defaultValue = "1") int page,
                                                @RequestParam(defaultValue = "20") int size) {
        requireManage();
        requireFeature();
        return Result.ok(botService.listBindings(UserContext.orgId(), keyword, role, page, size));
    }

    @PostMapping("/bind-code")
    public Result<Map<String, Object>> bindCode(@RequestBody Map<String, Object> body, HttpServletRequest request) {
        requireManage();
        requireFeature();
        Long userId = longValue(body == null ? null : body.get("userId"));
        if (userId == null) {
            throw new BizException(400, "请选择要生成配对码的员工");
        }
        return Result.ok(botService.generateBindCode(UserContext.orgId(), userId, UserContext.userId(),
                UserContext.get().name(), clientIp(request)));
    }

    @PostMapping("/unbind")
    public Result<Void> unbind(@RequestBody Map<String, Object> body, HttpServletRequest request) {
        requireManage();
        requireFeature();
        Long userId = longValue(body == null ? null : body.get("userId"));
        if (userId == null) {
            throw new BizException(400, "请选择要解绑的员工");
        }
        botService.adminUnbind(UserContext.orgId(), userId, UserContext.userId(), UserContext.get().name(), clientIp(request));
        return Result.ok();
    }

    @GetMapping("/messages")
    public Result<Map<String, Object>> messages(@RequestParam(required = false) String userId,
                                                @RequestParam(required = false) String role,
                                                @RequestParam(required = false) String chatType,
                                                @RequestParam(required = false) String date,
                                                @RequestParam(required = false) Boolean onlyFailed,
                                                @RequestParam(required = false) Boolean onlyWrite,
                                                @RequestParam(defaultValue = "1") int page,
                                                @RequestParam(defaultValue = "20") int size) {
        requireManage();
        requireFeature();
        return Result.ok(botService.messages(UserContext.orgId(), userId, role, chatType, date,
                onlyFailed, onlyWrite, page, size));
    }

    @GetMapping("/messages/export")
    public org.springframework.http.ResponseEntity<byte[]> exportMessages(@RequestParam(required = false) String userId,
                                                                         @RequestParam(required = false) String role,
                                                                         @RequestParam(required = false) String chatType,
                                                                         @RequestParam(required = false) String date,
                                                                         @RequestParam(required = false) Boolean onlyFailed,
                                                                         @RequestParam(required = false) Boolean onlyWrite) {
        requireManage();
        requireFeature();
        String csv = botService.exportMessagesCsv(UserContext.orgId(), userId, role, chatType, date, onlyFailed, onlyWrite);
        byte[] bytes = ("\uFEFF" + csv).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        return org.springframework.http.ResponseEntity.ok()
                .header(org.springframework.http.HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"wecom-ai-bot-messages.csv\"")
                .contentType(org.springframework.http.MediaType.parseMediaType("text/csv; charset=UTF-8"))
                .body(bytes);
    }

    @GetMapping("/messages/{id}")
    public Result<Map<String, Object>> messageDetail(@PathVariable Long id) {
        requireManage();
        requireFeature();
        return Result.ok(botService.messageDetail(UserContext.orgId(), id));
    }

    @GetMapping("/stats")
    public Result<Map<String, Object>> stats() {
        requireManage();
        requireFeature();
        return Result.ok(botService.stats(UserContext.orgId()));
    }

    private void requireManage() {
        if (!scopeService.canManageWecom()) {
            throw new BizException(403, "仅校长或平台管理员可访问企微 AI 助理管理配置");
        }
    }

    private void requireFeature() {
        featureService.require(UserContext.orgId(), "wecom_ai_bot");
    }

    private String clientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            int comma = forwarded.indexOf(',');
            return comma > 0 ? forwarded.substring(0, comma).trim() : forwarded.trim();
        }
        return request.getRemoteAddr();
    }

    private Long longValue(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number n) {
            return n.longValue();
        }
        try {
            return Long.parseLong(String.valueOf(value).trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
