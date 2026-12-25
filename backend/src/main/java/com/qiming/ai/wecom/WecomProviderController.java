package com.qiming.ai.wecom;

import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;

import java.util.Map;
import java.util.Objects;

/**
 * 微信客服独立版服务商（帮助其他企业管理微信客服）配置、授权与回调
 */
@Slf4j
@RestController
@RequestMapping("/api/wecom/provider")
@RequiredArgsConstructor
public class WecomProviderController {

    private final WecomProviderService providerService;
    private final ScopeService scopeService;

    @Value("${qiming.public-base-url:https://www.doudouteng.com/qiming}")
    private String publicBaseUrl;

    @GetMapping("/config")
    public Result<Map<String, Object>> config(HttpServletRequest request) {
        requirePlatformAdmin("读取服务商配置");
        return Result.ok(providerService.configView(
                callbackUrl(request, "data-callback"), callbackUrl(request, "command-callback")));
    }

    @PutMapping("/config")
    public Result<Map<String, Object>> save(@RequestBody Map<String, Object> body, HttpServletRequest request) {
        requirePlatformAdmin("修改服务商配置");
        log.info("audit provider_config_save operator={} org={}", UserContext.userId(), UserContext.orgId());
        return Result.ok(providerService.saveConfig(body,
                callbackUrl(request, "data-callback"), callbackUrl(request, "command-callback")));
    }

    /** 服务商配置状态 + 当前机构授权绑定状态（机构侧只能查看自己机构） */
    @GetMapping("/status")
    public Result<Map<String, Object>> status(@RequestParam(required = false) Long orgId) {
        Long targetOrgId = scopeService.isPlatformAdmin() && orgId != null ? orgId : UserContext.orgId();
        return Result.ok(providerService.status(targetOrgId));
    }

    /** 当前机构被授权企业的授权范围信息（来自 get_auth_info，用于排查权限/可见范围） */
    @GetMapping("/auth-info")
    public Result<Map<String, Object>> authInfo() {
        return Result.ok(providerService.authInfo(UserContext.orgId()));
    }

    /** 生成授权链接（state 服务端映射机构，20 分钟内有效；机构侧强制当前登录机构） */
    @PostMapping("/auth-link")
    public Result<Map<String, Object>> authLink(@RequestBody(required = false) Map<String, Object> body) {
        Long orgId = UserContext.orgId();
        if (scopeService.isPlatformAdmin() && body != null && body.get("orgId") != null) {
            try {
                orgId = Long.valueOf(String.valueOf(body.get("orgId")));
            } catch (NumberFormatException ignored) {
                // 保持当前登录机构
            }
        }
        log.info("audit provider_auth_link operator={} org={}", UserContext.userId(), orgId);
        return Result.ok(providerService.createAuthLink(orgId, UserContext.userId()));
    }

    /** 重新拉取当前机构被授权企业的客服账号 */
    @PostMapping("/sync-accounts")
    public Result<java.util.List<Map<String, Object>>> syncAccounts(
            @RequestBody(required = false) Map<String, Object> body, HttpServletRequest request) {
        Long orgId = UserContext.orgId();
        String reason = reasonOf(body);
        log.info("audit provider_sync_accounts operator={} org={} reason={}", UserContext.userId(), orgId, reason);
        audit(request, "同步服务商客服账号（机构 #" + orgId + "）" + reasonSuffix(reason));
        return Result.ok(providerService.syncKfAccountsForOrg(orgId));
    }

    /** 显式切换机构接入方式：PROVIDER 服务商代管 / SELF 自营模式（机构侧强制当前登录机构） */
    @PostMapping("/switch")
    public Result<Map<String, Object>> switchMode(@RequestBody Map<String, Object> body, HttpServletRequest request) {
        Long orgId = UserContext.orgId();
        String target = Objects.toString(body.get("accessMode"), "");
        String reason = reasonOf(body);
        log.info("audit provider_switch operator={} org={} target={} reason={}", UserContext.userId(), orgId, target, reason);
        audit(request, "切换接入方式为 " + ("PROVIDER".equalsIgnoreCase(target) ? "服务商代管" : "自营模式")
                + "（机构 #" + orgId + "）" + reasonSuffix(reason));
        return Result.ok(providerService.switchAccessMode(orgId, target));
    }

    /** 平台管理员：手动强制刷新服务商 suite_access_token */
    @PostMapping("/refresh-suite-token")
    public Result<Map<String, Object>> refreshSuiteToken(HttpServletRequest request) {
        requirePlatformAdmin("刷新服务商 token");
        log.info("audit provider_suite_token_refresh operator={}", UserContext.userId());
        audit(request, "手动刷新微信客服服务商 suite_access_token");
        return Result.ok(providerService.refreshSuiteToken());
    }

    /** 平台管理员：服务商配置 / 回调事件 / token 监控告警 */
    @GetMapping("/monitor")
    public Result<Map<String, Object>> monitor(@RequestParam(required = false) Long orgId) {
        requirePlatformAdmin("查看服务商监控");
        return Result.ok(providerService.monitor(orgId));
    }

    /** 平台管理员批量运维：全部服务商授权绑定列表 */
    @GetMapping("/auths")
    public Result<java.util.List<Map<String, Object>>> auths() {
        requirePlatformAdmin("查看全部服务商授权");
        return Result.ok(providerService.listAuths());
    }

    @PostMapping("/auths/{id}/disable")
    public Result<Map<String, Object>> disableAuth(@PathVariable Long id,
                                                   @RequestBody(required = false) Map<String, Object> body,
                                                   HttpServletRequest request) {
        requirePlatformAdmin("停用服务商授权");
        String reason = reasonOf(body);
        log.info("audit provider_auth_disable operator={} authId={} reason={}", UserContext.userId(), id, reason);
        audit(request, "停用服务商授权（授权 #" + id + "）" + reasonSuffix(reason));
        return Result.ok(providerService.adminDisableAuth(id));
    }

    @PostMapping("/auths/{id}/sync-accounts")
    public Result<java.util.List<Map<String, Object>>> syncAuthAccounts(@PathVariable Long id,
                                                                         @RequestBody(required = false) Map<String, Object> body,
                                                                         HttpServletRequest request) {
        requirePlatformAdmin("同步服务商客服账号");
        String reason = reasonOf(body);
        log.info("audit provider_auth_sync operator={} authId={} reason={}", UserContext.userId(), id, reason);
        audit(request, "批量同步服务商客服账号（授权 #" + id + "）" + reasonSuffix(reason));
        return Result.ok(providerService.adminSyncAccounts(id));
    }

    /** 平台管理员：取消授权后数据清理任务（按策略删除/脱敏/停用保留） */
    @PostMapping("/auths/{id}/cleanup")
    public Result<Map<String, Object>> cleanupAuth(@PathVariable Long id,
                                                   @RequestBody(required = false) Map<String, Object> body,
                                                   HttpServletRequest request) {
        requirePlatformAdmin("执行授权数据清理");
        String policy = body == null ? null : Objects.toString(body.get("policy"), null);
        String reason = reasonOf(body);
        log.info("audit provider_auth_cleanup operator={} authId={} policy={} reason={}",
                UserContext.userId(), id, policy, reason);
        audit(request, "执行取消授权数据清理（授权 #" + id + "）" + reasonSuffix(reason));
        return Result.ok(providerService.adminCleanupAuth(id, policy));
    }

    /** 平台管理员：指令回调事件列表（含失败/忽略/死信，可重放） */
    @GetMapping("/events")
    public Result<java.util.List<Map<String, Object>>> events(@RequestParam(required = false) String status,
                                                              @RequestParam(required = false) Integer limit) {
        requirePlatformAdmin("查看服务商回调事件");
        return Result.ok(providerService.listEvents(status, limit));
    }

    /** 平台管理员：手动重放失败/忽略的指令回调事件 */
    @PostMapping("/events/{id}/replay")
    public Result<Map<String, Object>> replayEvent(@PathVariable Long id,
                                                   @RequestBody(required = false) Map<String, Object> body,
                                                   HttpServletRequest request) {
        requirePlatformAdmin("重放服务商回调事件");
        String reason = reasonOf(body);
        log.info("audit provider_event_replay operator={} eventId={} reason={}", UserContext.userId(), id, reason);
        audit(request, "重放服务商回调事件 #" + id + reasonSuffix(reason));
        return Result.ok(providerService.replayEvent(id));
    }

    /** 机构侧：确认已完成企业侧取消第三方授权/重新开启内部接入等操作 */
    @PostMapping("/enterprise-side-done")
    public Result<Map<String, Object>> enterpriseSideDone(
            @RequestBody(required = false) Map<String, Object> body, HttpServletRequest request) {
        Long orgId = UserContext.orgId();
        String reason = reasonOf(body);
        log.info("audit provider_enterprise_side_done operator={} org={} reason={}", UserContext.userId(), orgId, reason);
        audit(request, "确认企业侧处理完成（机构 #" + orgId + "）" + reasonSuffix(reason));
        return Result.ok(providerService.markEnterpriseSideDone(orgId));
    }

    private String reasonOf(Map<String, Object> body) {
        return body == null ? "" : Objects.toString(body.get("reason"), "").trim();
    }

    private String reasonSuffix(String reason) {
        return reason == null || reason.isBlank() ? "" : "；事由：" + reason;
    }

    private void audit(HttpServletRequest request, String text) {
        request.setAttribute(com.qiming.ai.config.OperationLogInterceptor.AUDIT_DETAIL_ATTR, text);
    }

    private void requirePlatformAdmin(String action) {
        if (!scopeService.isPlatformAdmin()) {
            throw new BizException(403, "仅平台管理员可" + action);
        }
    }

    @GetMapping(value = "/command-callback", produces = "text/plain;charset=UTF-8")
    public String verifyCommandCallback(@RequestParam(value = "msg_signature", required = false) String signature,
                                        @RequestParam(value = "timestamp", required = false) String timestamp,
                                        @RequestParam(value = "nonce", required = false) String nonce,
                                        @RequestParam(value = "echostr", required = false) String echostr) {
        return providerService.verifyCallback(signature, timestamp, nonce, echostr);
    }

    @PostMapping(value = "/command-callback", produces = "text/plain;charset=UTF-8")
    public String commandCallback(@RequestParam(value = "msg_signature", required = false) String signature,
                                  @RequestParam(value = "timestamp", required = false) String timestamp,
                                  @RequestParam(value = "nonce", required = false) String nonce,
                                  @RequestBody String body) {
        return providerService.handleCommandCallback(signature, timestamp, nonce, body);
    }

    @GetMapping(value = "/data-callback", produces = "text/plain;charset=UTF-8")
    public String verifyDataCallback(@RequestParam(value = "msg_signature", required = false) String signature,
                                     @RequestParam(value = "timestamp", required = false) String timestamp,
                                     @RequestParam(value = "nonce", required = false) String nonce,
                                     @RequestParam(value = "echostr", required = false) String echostr) {
        return providerService.verifyCallback(signature, timestamp, nonce, echostr);
    }

    @PostMapping(value = "/data-callback", produces = "text/plain;charset=UTF-8")
    public String dataCallback(@RequestParam(value = "msg_signature", required = false) String signature,
                               @RequestParam(value = "timestamp", required = false) String timestamp,
                               @RequestParam(value = "nonce", required = false) String nonce,
                               @RequestBody String body) {
        return providerService.handleDataCallback(signature, timestamp, nonce, body);
    }

    private String callbackUrl(HttpServletRequest request, String suffix) {
        // 线上前端与 API 都在 /qiming 前缀下（nginx 反代 /qiming/api 到后端 /api），优先用公网基础地址
        String base = publicBaseUrl == null ? "" : publicBaseUrl.trim();
        if (!base.isEmpty()) {
            while (base.endsWith("/")) {
                base = base.substring(0, base.length() - 1);
            }
            return base + "/api/wecom/provider/" + suffix;
        }
        String scheme = header(request, "X-Forwarded-Proto", request.getScheme());
        String host = header(request, "X-Forwarded-Host", request.getHeader("Host"));
        if (host == null || host.isBlank()) {
            host = request.getServerName();
        }
        int idx = host.lastIndexOf(':');
        if (idx > 0 && host.indexOf(']') < 0) {
            host = host.substring(0, idx);
        }
        if (host.contains(":") || host.startsWith("127.0.0.1") || host.startsWith("localhost")) {
            String port = request.getHeader("X-Forwarded-Port");
            String extra = port != null && !port.isBlank() ? ":" + port
                    : (request.getServerPort() == 80 || request.getServerPort() == 443
                    ? "" : ":" + request.getServerPort());
            host = host + extra;
        }
        return scheme + "://" + host + "/api/wecom/provider/" + suffix;
    }

    private String header(HttpServletRequest request, String name, String fallback) {
        String value = request.getHeader(name);
        return value == null || value.isBlank() ? fallback : value;
    }
}
