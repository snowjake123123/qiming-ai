package com.qiming.ai.wecom;

import com.qiming.ai.ai.AiService;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.WecomMessage;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

@RestController
@RequestMapping("/api/wecom")
@RequiredArgsConstructor
public class WecomController {

    private final WecomService service;
    private final AiService aiService;
    private final WecomReadService readService;
    private final com.qiming.ai.common.ScopeService scopeService;
    private final com.qiming.ai.service.LeadCommunicationService communicationService;
    private final com.qiming.ai.service.StudentWecomService studentWecomService;
    private final com.qiming.ai.service.QrCodeService qrCodeService;
    private final WecomAccessCenterService accessCenterService;

    @org.springframework.beans.factory.annotation.Value("${qiming.public-base-url:https://www.doudouteng.com/qiming}")
    private String publicBaseUrl;

    @GetMapping("/config")
    public Result<Map<String, Object>> config(HttpServletRequest request) {
        return Result.ok(service.configView(UserContext.orgId(), callbackUrl(request)));
    }

    @PutMapping("/config")
    public Result<Map<String, Object>> save(@RequestBody Map<String, Object> body, HttpServletRequest request) {
        accessCenterService.assertLegacyCredentialWrite(UserContext.orgId(), body, "wecom");
        String corpId = body == null ? "" : Objects.toString(body.get("corpId"), "").trim();
        if (!corpId.isEmpty()) {
            accessCenterService.assertCorpIdUnique(UserContext.orgId(), corpId);
        }
        service.saveConfig(UserContext.orgId(), body);
        accessCenterService.recordAudit(UserContext.orgId(), "LEGACY_CONFIG_SAVE",
                "旧入口保存企业微信运营配置", "旧入口配置保存");
        return Result.ok(service.configView(UserContext.orgId(), callbackUrl(request)));
    }

    @PostMapping("/test")
    public Result<Map<String, Object>> test() {
        return Result.ok(service.test(UserContext.orgId()));
    }

    @PostMapping("/sync")
    public Result<Map<String, Object>> sync() {
        Long orgId = UserContext.orgId();
        if (!accessCenterService.isCapabilityEnabled(orgId, "WECOM_KF")) {
            throw new BizException(409, "微信客服能力已停用，请先前往「企业微信接入」启用并测试");
        }
        try {
            Map<String, Object> result = service.syncAll(orgId);
            accessCenterService.recordExternalSync(orgId, "KF_ACCOUNT", intValue(result.get("saved")),
                    intValue(result.get("autoFailed")), "", UserContext.userId());
            return Result.ok(result);
        } catch (RuntimeException e) {
            accessCenterService.recordExternalSync(orgId, "KF_ACCOUNT", 0, 1, e.getMessage(), UserContext.userId());
            throw e;
        }
    }

    private int intValue(Object value) {
        return value instanceof Number number ? number.intValue() : 0;
    }

    @GetMapping("/kf-accounts")
    public Result<List<Map<String, Object>>> kfAccounts() {
        return Result.ok(service.kfViews(UserContext.orgId()));
    }

    @GetMapping("/kf-accounts/remote")
    public Result<List<Map<String, Object>>> remoteKfAccounts() {
        return Result.ok(service.remoteKfAccounts(UserContext.orgId()));
    }

    @PostMapping("/kf-accounts")
    public Result<Map<String, Object>> addKfAccount(@RequestBody Map<String, Object> body) {
        String openKfId = service.addKfAccount(UserContext.orgId(), Objects.toString(body.get("name"), ""));
        return Result.ok(Map.of("openKfId", openKfId));
    }

    @PutMapping("/kf-accounts")
    public Result<Void> updateKfAccount(@RequestBody Map<String, Object> body) {
        service.updateKfAccount(UserContext.orgId(),
                Objects.toString(body.get("openKfId"), ""),
                Objects.toString(body.get("name"), ""));
        return Result.ok();
    }

    @PostMapping("/ai-preview")
    public Result<Map<String, Object>> aiPreview(@RequestBody Map<String, Object> body) {
        return Result.ok(service.previewAi(UserContext.orgId(), body));
    }

    @GetMapping("/ai-sources")
    public Result<Map<String, Object>> aiSources() {
        return Result.ok(service.aiSourceStats(UserContext.orgId()));
    }

    @PostMapping("/conversations/{externalUserId}/ai-suggestions")
    public Result<Map<String, Object>> aiSuggestions(@PathVariable String externalUserId,
                                                     @RequestBody(required = false) Map<String, Object> body) {
        String openKfId = body == null ? "" : Objects.toString(body.get("openKfId"), "");
        return Result.ok(service.aiSuggestions(UserContext.orgId(), externalUserId, openKfId));
    }

    @PostMapping("/conversations/{externalUserId}/memory")
    public Result<Map<String, Object>> refreshMemory(@PathVariable String externalUserId,
                                                     @RequestBody(required = false) Map<String, Object> body) {
        String openKfId = body == null ? null : Objects.toString(body.get("openKfId"), null);
        return Result.ok(service.refreshMemory(UserContext.orgId(), externalUserId, openKfId));
    }

    @PutMapping("/kf-accounts/ai")
    public Result<Map<String, Object>> saveKfAi(@RequestBody Map<String, Object> body, HttpServletRequest request) {
        // 知识源与报名链接开关会直接影响对外话术与价格口径，仅校长 / 平台管理员可改
        if (!scopeService.isBoss() && !scopeService.isPlatformAdmin()
                && !scopeService.hasMenu("/pc/wecom-accounts")) {
            throw new com.qiming.ai.common.BizException(403, "当前角色未开通客服账号菜单权限，不能修改 AI 接待配置");
        }
        Map<String, Object> saved = service.saveKfAi(UserContext.orgId(), body);
        Object rawConfig = body.get("aiConfig");
        if (rawConfig instanceof Map<?, ?> config) {
            String link = Boolean.parseBoolean(String.valueOf(config.get("aiLinkEnabled"))) ? "开启" : "关闭";
            String shop = Boolean.parseBoolean(String.valueOf(config.get("includeShop"))) ? "开启" : "关闭";
            request.setAttribute(com.qiming.ai.config.OperationLogInterceptor.AUDIT_DETAIL_ATTR,
                    "AI 报名链接配置：链接" + link + "，商城知识源" + shop
                            + "，类型 " + Objects.toString(config.get("aiLinkType"), "TRIAL")
                            + "，有效期 " + Objects.toString(config.get("aiLinkExpireDays"), "7") + " 天");
        }
        return Result.ok(saved);
    }

    @DeleteMapping("/kf-accounts/{openKfId}")
    public Result<Void> deleteKfAccount(@PathVariable String openKfId) {
        service.deleteKfAccount(UserContext.orgId(), openKfId);
        return Result.ok();
    }

    @PostMapping("/kf-accounts/link")
    public Result<Map<String, Object>> contactWay(@RequestBody Map<String, Object> body) {
        String url = service.contactWay(UserContext.orgId(),
                Objects.toString(body.get("openKfId"), ""),
                Objects.toString(body.get("scene"), "qiming"));
        return Result.ok(Map.of("url", url));
    }

    /**
     * 客服链接二维码：服务端用 ZXing 生成 PNG，避免依赖外网二维码服务导致图片加载失败
     */
    @GetMapping(value = "/kf-accounts/link/qrcode", produces = MediaType.IMAGE_PNG_VALUE)
    public ResponseEntity<byte[]> contactWayQr(@RequestParam("url") String url) {
        String text = url == null ? "" : url.trim();
        if (text.length() > 800) {
            throw new BizException("二维码内容过长");
        }
        if (!text.matches("^https?://[^\\s]+$")) {
            throw new BizException("二维码内容不是合法链接");
        }
        byte[] png = qrCodeService.png(text, 360);
        return ResponseEntity.ok()
                .header("Cache-Control", "no-store")
                .contentType(MediaType.IMAGE_PNG)
                .body(png);
    }

    @GetMapping("/kf-accounts/{openKfId}/servicers")
    public Result<Map<String, Object>> servicers(@PathVariable String openKfId) {
        return Result.ok(service.servicersResult(UserContext.orgId(), openKfId));
    }

    @PostMapping("/kf-accounts/{openKfId}/servicers")
    public Result<Void> addServicer(@PathVariable String openKfId, @RequestBody Map<String, Object> body) {
        service.addServicer(UserContext.orgId(), openKfId, userIds(body));
        return Result.ok();
    }

    @DeleteMapping("/kf-accounts/{openKfId}/servicers")
    public Result<Void> deleteServicer(@PathVariable String openKfId, @RequestBody Map<String, Object> body) {
        service.deleteServicer(UserContext.orgId(), openKfId, userIds(body));
        return Result.ok();
    }

    @GetMapping("/members")
    public Result<Map<String, Object>> members() {
        return Result.ok(service.membersResult(UserContext.orgId()));
    }

    /** 企业微信通讯录成员与平台员工账号同步预览（仅校长 / 平台管理员） */
    @GetMapping("/members/preview")
    public Result<Map<String, Object>> membersPreview() {
        requireMemberSyncManager();
        accessCenterService.assertCapabilityUsable(UserContext.orgId(), "ADDRESS_BOOK");
        return Result.ok(service.membersPreview(UserContext.orgId()));
    }

    /** 应用企业微信通讯录成员同步：自动填充唯一匹配，支持人工指定冲突项 */
    @PostMapping("/members/sync")
    public Result<Map<String, Object>> syncMembers(@RequestBody(required = false) Map<String, Object> body) {
        requireMemberSyncManager();
        List<Map<String, Object>> overrides = new ArrayList<>();
        Object raw = body == null ? null : body.get("overrides");
        if (raw instanceof List<?> list) {
            for (Object entry : list) {
                if (entry instanceof Map<?, ?> map) {
                    Map<String, Object> row = new LinkedHashMap<>();
                    map.forEach((key, value) -> row.put(String.valueOf(key), value));
                    overrides.add(row);
                }
            }
        }
        Long orgId = UserContext.orgId();
        accessCenterService.assertCapabilityUsable(orgId, "ADDRESS_BOOK");
        try {
            Map<String, Object> result = service.syncMembers(orgId, overrides);
            accessCenterService.recordExternalSync(orgId, "STAFF_BIND", intValue(result.get("updated")),
                    0, "", UserContext.userId());
            return Result.ok(result);
        } catch (RuntimeException e) {
            accessCenterService.recordExternalSync(orgId, "STAFF_BIND", 0, 1, e.getMessage(), UserContext.userId());
            throw e;
        }
    }

    /** 按已配置的企微部门→校区映射，批量更新平台员工校区 */
    @PostMapping("/members/apply-campus")
    public Result<Map<String, Object>> applyStaffCampus() {
        requireMemberSyncManager();
        accessCenterService.assertCapabilityUsable(UserContext.orgId(), "ADDRESS_BOOK");
        Map<String, Object> result = service.applyStaffCampus(UserContext.orgId());
        accessCenterService.recordAudit(UserContext.orgId(), "STAFF_CAMPUS_APPLY",
                "按企微部门映射批量更新员工校区：" + result.getOrDefault("message", ""), "成员校区同步");
        return Result.ok(result);
    }

    /** 已同步的企业微信部门树与校区映射 */
    @GetMapping("/departments")
    public Result<Map<String, Object>> departments() {
        requireMemberSyncManager();
        return Result.ok(service.departmentList(UserContext.orgId()));
    }

    /** 从企业微信同步部门树（保留已配置的校区映射） */
    @PostMapping("/departments/sync")
    public Result<Map<String, Object>> syncDepartments() {
        requireMemberSyncManager();
        Long orgId = UserContext.orgId();
        accessCenterService.assertCapabilityUsable(orgId, "ADDRESS_BOOK");
        try {
            Map<String, Object> result = service.syncDepartments(orgId);
            accessCenterService.recordExternalSync(orgId, "DEPARTMENT", intValue(result.get("created"))
                    + intValue(result.get("updated")), 0, "", UserContext.userId());
            accessCenterService.recordAudit(orgId, "DEPARTMENT_SYNC",
                    String.valueOf(result.getOrDefault("message", "同步企微部门")), "部门同步");
            return Result.ok(result);
        } catch (RuntimeException e) {
            accessCenterService.recordExternalSync(orgId, "DEPARTMENT", 0, 1, e.getMessage(), UserContext.userId());
            throw e;
        }
    }

    /** 设置企微部门映射的平台校区；campusId 为空表示取消映射 */
    @PutMapping("/departments/{id}/campus")
    public Result<Map<String, Object>> mapDepartmentCampus(@PathVariable Long id,
                                                           @RequestBody(required = false) Map<String, Object> body) {
        requireMemberSyncManager();
        Long campusId = null;
        Object raw = body == null ? null : body.get("campusId");
        if (raw != null && !String.valueOf(raw).isBlank() && !"null".equals(String.valueOf(raw))) {
            try {
                campusId = Long.valueOf(String.valueOf(raw).trim());
            } catch (NumberFormatException e) {
                throw new BizException("校区参数不合法");
            }
        }
        Map<String, Object> result = service.mapDepartmentCampus(UserContext.orgId(), id, campusId);
        accessCenterService.recordAudit(UserContext.orgId(), "DEPARTMENT_CAMPUS_MAP",
                "设置企微部门 #" + id + " 映射校区为 " + (campusId == null ? "空（取消映射）" : campusId),
                "部门校区映射");
        return Result.ok(result);
    }

    private void requireMemberSyncManager() {
        if (!scopeService.canManageWecom()) {
            throw new BizException(403, "仅校长、平台管理员可同步企业微信组织架构与成员");
        }
    }

    @PostMapping("/service-state")
    public Result<Map<String, Object>> serviceState(@RequestBody Map<String, Object> body) {
        return Result.ok(service.serviceState(UserContext.orgId(),
                Objects.toString(body.get("openKfId"), ""),
                Objects.toString(body.get("externalUserId"), "")));
    }

    @PostMapping("/transfer")
    public Result<Void> transfer(@RequestBody Map<String, Object> body) {
        service.transfer(UserContext.orgId(),
                Objects.toString(body.get("openKfId"), ""),
                Objects.toString(body.get("externalUserId"), ""),
                Objects.toString(body.get("servicerUserId"), ""));
        return Result.ok();
    }

    // ==================== 独立版：平台内转人工 ====================

    /** 可接待的平台坐席列表（本机构在职招生顾问 / 校长 / 老师） */
    @GetMapping("/agents")
    public Result<List<Map<String, Object>>> agents() {
        return Result.ok(service.agents(UserContext.orgId()));
    }

    /** 独立版发名片前校验：48 小时窗口、48 小时名片冷却、5 条额度、可用员工 */
    @GetMapping("/conversations/{externalUserId}/card-options")
    public Result<Map<String, Object>> cardOptions(@PathVariable String externalUserId,
                                                   @RequestParam(required = false) String openKfId,
                                                   @RequestParam(required = false) Long staffId) {
        return Result.ok(service.cardOptions(UserContext.orgId(), externalUserId, openKfId, staffId));
    }

    /** 独立版手动发送企业微信名片 / 员工二维码 */
    @PostMapping("/conversations/{externalUserId}/business-card")
    public Result<Map<String, Object>> sendBusinessCard(@PathVariable String externalUserId,
                                                        @RequestBody(required = false) Map<String, Object> body) {
        String rawStaffId = bodyText(body, "staffId");
        Long staffId = null;
        if (!rawStaffId.isBlank()) {
            try {
                staffId = Long.valueOf(rawStaffId.trim());
            } catch (NumberFormatException e) {
                throw new BizException("员工参数不正确");
            }
        }
        return Result.ok(service.sendBusinessCard(UserContext.orgId(), externalUserId,
                bodyText(body, "openKfId"), staffId, bodyText(body, "mode")));
    }

    @PostMapping("/conversations/{externalUserId}/handoff/claim")
    public Result<Map<String, Object>> handoffClaim(@PathVariable String externalUserId,
                                                    @RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(service.claimHandoff(UserContext.orgId(), externalUserId, bodyText(body, "openKfId")));
    }

    @PostMapping("/conversations/{externalUserId}/handoff/assign")
    public Result<Map<String, Object>> handoffAssign(@PathVariable String externalUserId,
                                                     @RequestBody(required = false) Map<String, Object> body) {
        String rawAgentId = bodyText(body, "agentId");
        Long agentId = null;
        if (!rawAgentId.isBlank()) {
            try {
                agentId = Long.valueOf(rawAgentId.trim());
            } catch (NumberFormatException e) {
                throw new BizException("请选择要分配的坐席");
            }
        }
        return Result.ok(service.assignHandoff(UserContext.orgId(), externalUserId,
                bodyText(body, "openKfId"), agentId));
    }

    @PostMapping("/conversations/{externalUserId}/handoff/close")
    public Result<Map<String, Object>> handoffClose(@PathVariable String externalUserId,
                                                    @RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(service.closeHandoff(UserContext.orgId(), externalUserId, bodyText(body, "openKfId")));
    }

    @PostMapping("/conversations/{externalUserId}/handoff/resume")
    public Result<Map<String, Object>> handoffResume(@PathVariable String externalUserId,
                                                     @RequestBody(required = false) Map<String, Object> body) {
        return Result.ok(service.resumeHandoff(UserContext.orgId(), externalUserId, bodyText(body, "openKfId")));
    }

    private String bodyText(Map<String, Object> body, String key) {
        return body == null ? "" : Objects.toString(body.get(key), "");
    }

    @SuppressWarnings("unchecked")
    private List<String> userIds(Map<String, Object> body) {
        Object value = body.get("userIds");
        if (value instanceof List<?> list) {
            return list.stream().map(String::valueOf).toList();
        }
        String single = Objects.toString(body.get("userId"), "");
        return single.isBlank() ? List.of() : List.of(single);
    }

    @GetMapping("/conversations")
    public Result<List<Map<String, Object>>> conversations(
            @RequestParam(required = false, defaultValue = "current") String scope) {
        return Result.ok(service.conversations(UserContext.orgId(), scope));
    }

    /** 会话个人状态：置顶 / 免打扰 / 重要 / 标记未读 / 软删除 / 备注 */
    @PostMapping("/conversations/state")
    public Result<Map<String, Object>> updateConversationState(@RequestBody Map<String, Object> body) {
        return Result.ok(service.updateConversationState(UserContext.orgId(), UserContext.userId(), body));
    }

    /** 批量会话操作：已读 / 删除 / 恢复 */
    @PostMapping("/conversations/state/batch")
    public Result<Map<String, Object>> batchConversationState(@RequestBody Map<String, Object> body) {
        Long orgId = UserContext.orgId();
        Long userId = UserContext.userId();
        String action = body == null ? "" : Objects.toString(body.get("action"), "").trim().toLowerCase();
        Object rawItems = body == null ? null : body.get("items");
        int affected = 0;
        if (rawItems instanceof List<?> items) {
            for (Object raw : items) {
                if (!(raw instanceof Map<?, ?> item)) {
                    continue;
                }
                String externalUserId = Objects.toString(item.get("externalUserId"), "").trim();
                String openKfId = Objects.toString(item.get("openKfId"), "").trim();
                if (externalUserId.isEmpty()) {
                    continue;
                }
                Map<String, Object> payload = new LinkedHashMap<>();
                payload.put("externalUserId", externalUserId);
                payload.put("openKfId", openKfId);
                if ("delete".equals(action)) {
                    payload.put("hidden", true);
                } else if ("restore".equals(action)) {
                    payload.put("hidden", false);
                } else if ("read".equals(action) || "mark-read".equals(action)) {
                    readService.markRead(orgId, userId, externalUserId, null);
                    service.clearMarkedUnread(orgId, userId, externalUserId, openKfId);
                } else {
                    continue;
                }
                if (!"read".equals(action) && !"mark-read".equals(action)) {
                    service.updateConversationState(orgId, userId, payload);
                }
                affected++;
            }
        }
        return Result.ok(Map.of("affected", affected));
    }

    /**
     * 聊天窗口里给未关联的微信客户挑选线索
     */
    @GetMapping("/conversations/{externalUserId}/lead-candidates")
    public Result<List<Map<String, Object>>> leadCandidates(@PathVariable String externalUserId,
                                                            @RequestParam(required = false) String keyword) {
        return Result.ok(communicationService.unboundLeads(keyword));
    }

    /**
     * 把聊天窗口里的微信客户关联到某条线索，并自动同步历史聊天
     */
    @PostMapping("/conversations/{externalUserId}/bind")
    public Result<Map<String, Object>> bindLead(@PathVariable String externalUserId,
                                                @RequestBody Map<String, Object> body) {
        Object leadId = body.get("leadId");
        if (leadId == null) {
            throw new com.qiming.ai.common.BizException("请选择要关联的线索");
        }
        return Result.ok(communicationService.bind(Long.valueOf(String.valueOf(leadId)), externalUserId));
    }

    @GetMapping("/messages/search")
    public Result<List<Map<String, Object>>> searchMessages(@RequestParam String keyword,
                                                            @RequestParam(required = false, defaultValue = "30") int limit) {
        return Result.ok(service.searchMessages(UserContext.orgId(), keyword, limit));
    }

    @GetMapping("/messages")
    public Result<List<WecomMessage>> messages(@RequestParam String externalUserId,
                                               @RequestParam(required = false) String openKfId,
                                               @RequestParam(required = false) Long beforeId,
                                               @RequestParam(required = false) String corpId) {
        return Result.ok(service.messages(UserContext.orgId(), externalUserId, openKfId, beforeId, corpId));
    }

    /**
     * 单条消息的媒体字节：语音（AMR）/ 图片 / 文件回看。
     * audio 标签带不了 Authorization 头，登录 token 允许走 query（仅 GET，由 AuthInterceptor 放行）
     */
    @GetMapping("/messages/{id}/media")
    public ResponseEntity<byte[]> messageMedia(@PathVariable Long id,
                                               @RequestParam(required = false) String download,
                                               @RequestParam(required = false) String format) {
        WecomService.MediaPayload payload = service.messageMedia(UserContext.orgId(), id, format);
        String encoded = URLEncoder.encode(payload.filename(), StandardCharsets.UTF_8).replace("+", "%20");
        String disposition = (download == null || download.isBlank() ? "inline" : "attachment")
                + "; filename*=UTF-8''" + encoded;
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, "private, max-age=600")
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition)
                .contentType(MediaType.parseMediaType(payload.contentType()))
                .body(payload.bytes());
    }

    // ==================== 学员家长 ↔ 企微客户 ====================

    /**
     * 学员档案里的企微绑定信息
     */
    @GetMapping("/students/{studentId}/binding")
    public Result<Map<String, Object>> studentBinding(@PathVariable Long studentId) {
        return Result.ok(studentWecomService.binding(studentId));
    }

    /**
     * 可关联的微信客户（排除已绑定其他学员的）
     */
    @GetMapping("/students/{studentId}/candidates")
    public Result<List<Map<String, Object>>> studentCandidates(@PathVariable Long studentId,
                                                               @RequestParam(required = false) String keyword) {
        return Result.ok(studentWecomService.candidates(keyword));
    }

    @PostMapping("/students/{studentId}/bind")
    public Result<Map<String, Object>> bindStudent(@PathVariable Long studentId,
                                                    @RequestBody Map<String, Object> body) {
        return Result.ok(studentWecomService.bind(studentId,
                Objects.toString(body.get("externalUserId"), "")));
    }

    @DeleteMapping("/students/{studentId}/binding")
    public Result<Map<String, Object>> unbindStudent(@PathVariable Long studentId) {
        return Result.ok(studentWecomService.unbind(studentId));
    }

    /**
     * 会话窗口里挑还没绑微信的学员家长
     */
    @GetMapping("/conversations/{externalUserId}/student-candidates")
    public Result<List<Map<String, Object>>> conversationStudentCandidates(
            @PathVariable String externalUserId,
            @RequestParam(required = false) String keyword) {
        return Result.ok(studentWecomService.studentCandidates(keyword));
    }

    /**
     * 给家长推送提醒：不传内容时按学员下一节课自动生成上课提醒
     */
    @PostMapping("/students/{studentId}/push-reminder")
    public Result<Map<String, Object>> pushReminder(@PathVariable Long studentId,
                                                    @RequestBody(required = false) Map<String, Object> body) {
        String content = body == null ? null : Objects.toString(body.get("content"), null);
        String type = body == null ? null : Objects.toString(body.get("type"), null);
        return Result.ok(studentWecomService.pushReminder(studentId, content, type));
    }

    @PostMapping("/read")
    public Result<Map<String, Object>> read(@RequestBody Map<String, Object> body) {
        Long orgId = UserContext.orgId();
        Long userId = UserContext.userId();
        String externalUserId = Objects.toString(body.get("externalUserId"), "");
        String openKfId = Objects.toString(body.get("openKfId"), "");
        readService.markRead(orgId, userId, externalUserId, parseId(body.get("lastReadMessageId")));
        service.clearMarkedUnread(orgId, userId, externalUserId, openKfId);
        int unread;
        if (openKfId.isBlank()) {
            unread = readService.unreadForCustomer(orgId, userId, externalUserId);
        } else {
            Map<String, Integer> perConversation = readService.unreadByConversation(orgId, userId, List.of(externalUserId));
            unread = perConversation.getOrDefault(WecomReadService.conversationKey(externalUserId, openKfId), 0);
        }
        long total = readService.totalUnread(orgId, userId, scopeService.visibleWecomExternalUserIds());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("unread", unread);
        result.put("total", total);
        return Result.ok(result);
    }

    /**
     * 企微未读总数：PC 侧栏 / 招生顾问顶栏 / 移动端企微入口统一取这一份
     */
    @GetMapping("/unread-summary")
    public Result<Map<String, Object>> unreadSummary() {
        long total = readService.totalUnread(UserContext.orgId(), UserContext.userId(),
                scopeService.visibleWecomExternalUserIds());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("unread", total);
        result.put("total", total);
        return Result.ok(result);
    }

    /**
     * 当前用户全部已读：只推进本人的水位，不影响其他角色
     */
    @PostMapping("/read-all")
    public Result<Map<String, Object>> readAll() {
        Long orgId = UserContext.orgId();
        Long userId = UserContext.userId();
        Set<String> visible = scopeService.visibleWecomExternalUserIds();
        int cleared = readService.readAll(orgId, userId, visible);
        service.clearAllMarkedUnread(orgId, userId);
        long total = readService.totalUnread(orgId, userId, visible);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("unread", total);
        result.put("total", total);
        result.put("cleared", cleared);
        return Result.ok(result);
    }

    private Long parseId(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return Long.valueOf(String.valueOf(value));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    @PostMapping("/send")
    public Result<WecomMessage> send(@RequestBody Map<String, Object> body) {
        return Result.ok(service.send(UserContext.orgId(),
                Objects.toString(body.get("externalUserId"), ""),
                Objects.toString(body.get("content"), "").trim(),
                Objects.toString(body.get("openKfId"), null)));
    }

    @PostMapping("/send-media")
    public Result<WecomMessage> sendMedia(@RequestParam("file") MultipartFile file,
                                          @RequestParam String externalUserId,
                                          @RequestParam(required = false) String openKfId) {
        return Result.ok(service.sendMedia(UserContext.orgId(), externalUserId, openKfId, file));
    }

    @PostMapping("/analyze")
    public Result<Map<String, Object>> analyze(@RequestBody Map<String, Object> body) {
        String externalUserId = Objects.toString(body.get("externalUserId"), "");
        String openKfId = Objects.toString(body.get("openKfId"), null);
        List<WecomMessage> messages = service.messages(UserContext.orgId(), externalUserId, openKfId);
        List<String> lines = messages.stream()
                .map(m -> ("IN".equals(m.getDirection()) ? "家长：" : "我方：") + m.getContent())
                .toList();
        return Result.ok(aiService.conversationAnalysis(externalUserId, lines));
    }

    @GetMapping(value = "/callback", produces = "text/plain;charset=UTF-8")
    public String verifyCallback(@RequestParam(value = "msg_signature", required = false) String signature,
                                 @RequestParam(value = "timestamp", required = false) String timestamp,
                                 @RequestParam(value = "nonce", required = false) String nonce,
                                 @RequestParam(value = "echostr", required = false) String echostr) {
        return service.verifyCallback(null, signature, timestamp, nonce, echostr);
    }

    @GetMapping(value = "/callback/{orgId}", produces = "text/plain;charset=UTF-8")
    public String verifyCallbackOf(@PathVariable Long orgId,
                                   @RequestParam(value = "msg_signature", required = false) String signature,
                                   @RequestParam(value = "timestamp", required = false) String timestamp,
                                   @RequestParam(value = "nonce", required = false) String nonce,
                                   @RequestParam(value = "echostr", required = false) String echostr) {
        return service.verifyCallback(orgId, signature, timestamp, nonce, echostr);
    }

    @PostMapping(value = "/callback", produces = "text/plain;charset=UTF-8")
    public String callback(@RequestParam(value = "msg_signature", required = false) String signature,
                           @RequestParam(value = "timestamp", required = false) String timestamp,
                           @RequestParam(value = "nonce", required = false) String nonce,
                           @RequestBody String body) {
        return service.handleCallback(null, signature, timestamp, nonce, body);
    }

    @PostMapping(value = "/callback/{orgId}", produces = "text/plain;charset=UTF-8")
    public String callbackOf(@PathVariable Long orgId,
                             @RequestParam(value = "msg_signature", required = false) String signature,
                             @RequestParam(value = "timestamp", required = false) String timestamp,
                             @RequestParam(value = "nonce", required = false) String nonce,
                             @RequestBody String body) {
        return service.handleCallback(orgId, signature, timestamp, nonce, body);
    }

    private String callbackUrl(HttpServletRequest request) {
        // 与公网入口 / 服务商回调保持同一前缀（qiming.public-base-url，默认 https://域名/qiming），
        // 避免自营回调显示为 https://域名/api/... 而实际入口在 /qiming/api/... 导致填错。
        String base = publicBaseUrl == null ? "" : publicBaseUrl.trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base + "/api/wecom/callback";
    }

    private String stripPort(String host) {
        int idx = host.lastIndexOf(':');
        if (idx > 0 && host.indexOf(']') < 0) {
            return host.substring(0, idx);
        }
        return host;
    }

    private String header(HttpServletRequest request, String name, String fallback) {
        String value = request.getHeader(name);
        return value == null || value.isBlank() ? fallback : value;
    }
}
