package com.qiming.ai.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.qiming.ai.common.LoginUser;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.SysOperationLog;
import com.qiming.ai.mapper.SysOperationLogMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.MethodParameter;
import org.springframework.http.MediaType;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpRequest;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 操作审计：所有写操作（POST / PUT / DELETE）都留痕，记录谁、什么时候、对哪个接口做了什么、成功还是失败
 */
@Slf4j
@RestControllerAdvice
@RequiredArgsConstructor
public class OperationLogAdvice implements ResponseBodyAdvice<Object> {

    private final SysOperationLogMapper logMapper;
    private final ObjectMapper objectMapper;

    @Override
    public boolean supports(MethodParameter returnType, Class converterType) {
        return true;
    }

    @Override
    public Object beforeBodyWrite(Object body, MethodParameter returnType, MediaType selectedContentType,
                                  Class selectedConverterType, ServerHttpRequest request,
                                  ServerHttpResponse response) {
        try {
            record(body, request);
        } catch (Exception e) {
            log.debug("operation log skipped: {}", e.getMessage());
        }
        return body;
    }

    private void record(Object body, ServerHttpRequest serverRequest) {
        if (!(body instanceof Result<?> result) || !(serverRequest instanceof ServletServerHttpRequest servlet)) {
            return;
        }
        var http = servlet.getServletRequest();
        String method = http.getMethod() == null ? "" : http.getMethod().toUpperCase();
        if (List.of("GET", "HEAD", "OPTIONS").contains(method)) {
            return;
        }
        String path = http.getRequestURI() == null ? "" : http.getRequestURI();
        if (!path.startsWith("/api") || path.startsWith("/api/public/")
                || path.startsWith("/api/tts") || path.startsWith("/api/files")
                || path.startsWith("/api/wecom/callback")) {
            return;
        }
        if (path.endsWith("/audit-logs")) {
            return;
        }
        // 高频只读 / AI 建议类 POST 不写入审计库，降低噪音（必要时看应用 debug 日志）
        if (isLowValueRequest(method, path)) {
            log.debug("low-value audit skipped method={} path={}", method, path);
            return;
        }

        SysOperationLog record = new SysOperationLog();
        record.setMethod(method);
        record.setPath(path.length() > 250 ? path.substring(0, 250) : path);
        record.setAction(actionLabel(method, path));
        record.setStatus(result.getCode());
        record.setDetail(result.getCode() == 0 ? detailOf(http, result) : trim(result.getMessage(), 480));
        record.setIp(clientIp(http));
        Object start = http.getAttribute(OperationLogInterceptor.START_ATTR);
        record.setDurationMs(start instanceof Long at ? System.currentTimeMillis() - at : 0L);
        record.setCreatedAt(LocalDateTime.now());

        LoginUser user = currentUser();
        if (user != null) {
            record.setOrgId(user.orgId());
            record.setUserId(user.id());
            record.setUserName(user.name());
            record.setRole(user.role());
        } else if ("/api/auth/login".equals(path)) {
            fillLoginUser(record, result);
        }
        // 平台管理员跨企业调整：审计归属目标企业，方便目标企业校长按企业查到这次操作
        Object auditOrg = http.getAttribute(OperationLogInterceptor.AUDIT_ORG_ATTR);
        if (auditOrg instanceof Long targetOrgId) {
            record.setOrgId(targetOrgId);
        }
        logMapper.insert(record);
    }

    /**
     * 成功操作的详情：业务接口写了补充说明（如代登录事由）就用它，否则记「成功」
     */
    private String detailOf(jakarta.servlet.http.HttpServletRequest http, Result<?> result) {
        Object extra = http.getAttribute(OperationLogInterceptor.AUDIT_DETAIL_ATTR);
        if (extra instanceof String text && !text.isBlank()) {
            return trim(text, 480);
        }
        return "成功";
    }

    /**
     * 登录时的用户信息还在响应体里：成功登录顺手记下是谁登录的
     */
    @SuppressWarnings("unchecked")
    private void fillLoginUser(SysOperationLog record, Result<?> result) {
        record.setAction(result.getCode() == 0 ? "登录系统" : "登录失败");
        if (result.getCode() != 0 || !(result.getData() instanceof Map<?, ?> data)) {
            return;
        }
        Object userNode = data.get("user");
        if (!(userNode instanceof Map<?, ?> raw)) {
            return;
        }
        Map<String, Object> user = (Map<String, Object>) raw;
        record.setUserId(toLong(user.get("id")));
        record.setOrgId(toLong(user.get("orgId")));
        record.setUserName(trim(String.valueOf(user.getOrDefault("name", "")), 60));
        record.setRole(trim(String.valueOf(user.getOrDefault("role", "")), 30));
    }

    private LoginUser currentUser() {
        try {
            return UserContext.get();
        } catch (Exception e) {
            return null;
        }
    }

    private String clientIp(jakarta.servlet.http.HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return trim(forwarded.split(",")[0].trim(), 60);
        }
        String real = request.getHeader("X-Real-IP");
        return real != null && !real.isBlank() ? trim(real, 60) : trim(request.getRemoteAddr(), 60);
    }

    /**
     * 动作名称：优先用常见业务动作字典，其余按「资源 + 增删改」兜底
     */
    private String actionLabel(String method, String path) {
        Map<String, String> dict = new LinkedHashMap<>();
        dict.put("POST /api/auth/login", "登录系统");
        dict.put("PUT /api/auth/password", "修改密码");
        dict.put("POST /api/notices/generate", "生成上课提醒");
        dict.put("POST /api/notices/send", "推送企微提醒");
        dict.put("POST /api/wechat-mp/send-notices", "推送微信模板消息");
        dict.put("POST /api/wechat-mp/test", "测试家校触达");
        dict.put("POST /api/trials", "新增试听");
        dict.put("POST /api/trial-invites", "生成试听邀约链接");
        dict.put("POST /api/albums", "上传课堂相册");
        dict.put("POST /api/surveys", "发起满意度调查");
        dict.put("POST /api/parent-meetings", "记录家长会");
        dict.put("POST /api/students", "新增学员");
        dict.put("POST /api/orders", "开收费单");
        dict.put("POST /api/lessons", "排课");
        dict.put("POST /api/one-on-one/lessons", "1对1 排课");
        dict.put("POST /api/checkins", "提交打卡");
        dict.put("POST /api/feedbacks", "生成课后反馈");
        dict.put("POST /api/makeups", "新建补课单");
        dict.put("POST /api/student-changes", "提交学员异动");
        dict.put("POST /api/credits/recharge", "积分充值");
        dict.put("POST /api/points/adjust", "调整学员积分");
        dict.put("POST /api/points/redeem", "积分兑换礼品");
        dict.put("POST /api/parent/points/redeem", "积分兑换礼品");
        dict.put("PUT /api/points/rules", "保存积分规则");
        dict.put("POST /api/packages/activate", "切换套餐");
        dict.put("POST /api/wecom/quality/precheck", "风险词预检");
        dict.put("POST /api/wecom/quality/batch-check", "批量质检");
        dict.put("POST /api/wecom/quality/check", "AI 质检会话");
        dict.put("PUT /api/permissions", "保存角色权限");
        dict.put("PUT /api/wecom/kf-accounts/ai", "修改客服 AI 配置");
        dict.put("PUT /api/wecom/config", "修改企微配置");
        dict.put("POST /api/wecom/test", "测试企微连接");
        dict.put("POST /api/wecom/sync", "同步微信客服账号");
        dict.put("POST /api/wecom/send", "发送企微消息");
        dict.put("POST /api/wecom/send-media", "发送企微图片/文件");
        dict.put("POST /api/wecom/analyze", "AI 分析会话");
        dict.put("POST /api/wecom/read", "标记会话已读");
        dict.put("POST /api/wecom/read-all", "全部标记已读");
        dict.put("POST /api/wecom/ai-preview", "AI 试聊预览");
        dict.put("POST /api/wecom/service-state", "查询会话状态");
        dict.put("POST /api/wecom/transfer", "转接接待人员");
        dict.put("POST /api/wecom/kf-accounts", "新增客服账号");
        dict.put("PUT /api/wecom/kf-accounts", "修改客服账号");
        dict.put("POST /api/wecom/kf-accounts/link", "生成客服链接");
        dict.put("PUT /api/wecom/provider/config", "修改服务商配置");
        dict.put("POST /api/wecom/provider/auth-link", "生成服务商授权链接");
        dict.put("POST /api/wecom/provider/sync-accounts", "同步服务商客服账号");
        dict.put("POST /api/wecom/provider/switch", "切换接入方式");
        dict.put("POST /api/wecom/provider/enterprise-side-done", "确认企业侧处理完成");
        dict.put("POST /api/wecom/provider/refresh-suite-token", "刷新服务商 token");
        dict.put("PUT /api/parent/active-child", "切换当前孩子");
        dict.put("POST /api/parent/bind-refresh", "刷新家长绑定");
        dict.put("POST /api/parent/checkins", "家长提交打卡");
        dict.put("POST /api/parent/quizzes/generate", "生成学习测验");
        String key = method + " " + path;
        if (dict.containsKey(key)) {
            return dict.get(key);
        }
        if (path.matches(".*/api/wecom/kf-accounts/[^/]+/servicers") && "POST".equals(method)) return "添加客服接待人员";
        if (path.matches(".*/api/wecom/kf-accounts/[^/]+/servicers") && "DELETE".equals(method)) return "移除客服接待人员";
        if (path.matches(".*/api/wecom/kf-accounts/[^/]+") && "DELETE".equals(method)) return "删除客服账号";
        if (path.matches(".*/api/wecom/conversations/[^/]+/ai-suggestions")) return "生成 AI 建议";
        if (path.matches(".*/api/wecom/conversations/[^/]+/memory")) return "刷新 AI 客户记忆";
        if (path.matches(".*/api/wecom/conversations/[^/]+/bind")) return "关联线索";
        if (path.matches(".*/api/wecom/conversations/[^/]+/business-card")) return "发送企业微信名片";
        if (path.matches(".*/api/wecom/conversations/[^/]+/handoff/claim")) return "认领会话";
        if (path.matches(".*/api/wecom/conversations/[^/]+/handoff/assign")) return "分配或转交人工";
        if (path.matches(".*/api/wecom/conversations/[^/]+/handoff/close")) return "结束人工接待";
        if (path.matches(".*/api/wecom/conversations/[^/]+/handoff/resume")) return "交回 AI 接待";
        if (path.matches(".*/api/wecom/students/[^/]+/push-reminder")) return "推送学员提醒";
        if (path.matches(".*/api/wecom/students/[^/]+/bind")) return "关联学员";
        if (path.matches(".*/api/wecom/students/[^/]+/binding")) return "解绑学员";
        if (path.matches(".*/api/wecom/provider/auths/\\d+/disable")) return "停用服务商授权";
        if (path.matches(".*/api/wecom/provider/auths/\\d+/sync-accounts")) return "批量同步客服账号";
        if (path.matches(".*/api/wecom/provider/auths/\\d+/cleanup")) return "清理授权数据";
        if (path.matches(".*/api/wecom/provider/events/\\d+/replay")) return "重放回调事件";
        if (path.matches(".*/api/wecom/quality/\\d+/todo")) return "生成质检跟进待办";
        if (path.matches(".*/api/wecom/quality/\\d+/suggest-replies")) return "生成质检推荐话术";
        if (path.matches(".*/api/students/\\d+/communications/sync")) return "同步学员沟通记录";
        if (path.matches(".*/api/students/\\d+/communications") && "POST".equals(method)) return "补录学员沟通记录";
        if (path.matches(".*/api/students/\\d+/communications/\\d+") && "DELETE".equals(method)) return "删除学员沟通记录";
        if (path.matches(".*/api/parent/orders/\\d+/cancel")) return "家长取消未开课订单";
        if (path.matches(".*/api/parent/quizzes/\\d+/voice-score(-audio)?")) return "测验语音评分";
        if (path.matches(".*/api/parent/quizzes/\\d+/submit")) return "提交学习测验";
        if (path.matches(".*/api/parent/messages/\\d+/read")) return "标记家长消息已读";
        if (path.matches(".*/api/parent/messages/read-all")) return "全部标记家长消息已读";
        if (path.matches(".*/makeups/\\d+/done")) return "补课核销";
        if (path.matches(".*/one-on-one/lessons/\\d+")) return "维护 1对1 课次";
        if (path.matches(".*/permissions/roles/[^/]+")) return "删除角色权限";
        if (path.matches(".*/makeups/\\d+/schedule")) return "排补课";
        if (path.matches(".*/makeups/\\d+/cancel")) return "取消补课";
        if (path.matches(".*/purchase/\\d+/submit")) return "提交采购单";
        if (path.matches(".*/purchase/\\d+/receive")) return "采购单入库";
        if (path.matches(".*/purchase/\\d+/cancel")) return "取消采购单";
        if (path.matches(".*/purchase/suppliers")) return "维护供应商";
        if (path.matches(".*/orgs/\\d+/switch-access")) return "代企业登录";
        if (path.matches(".*/student-changes/\\d+/review")) return "学员异动审批";
        if (path.matches(".*/credits/rules/[^/]+")) return "修改扣分规则";
        if (path.matches(".*/features/[^/]+")) return "切换功能开关";
        if (path.matches(".*/orders/\\d+/pay")) return "订单收款";
        if (path.matches(".*/promotions/\\d+/review")) return "审批优惠方案";
        if (path.matches(".*/promotions/\\d+/stop")) return "停用优惠方案";
        if (path.matches(".*/refunds/\\d+/review")) return "审批退费";
        if (path.matches(".*/orders/\\d+/refund")) return "申请退费";
        if (path.matches(".*/leaves/\\d+")) return "审批请假";
        if (path.matches(".*/trials/\\d+/convert")) return "试听转报名";
        if (path.matches(".*/notices/\\d+/sent")) return "标记提醒已发送";
        if (path.matches(".*/albums/\\d+/share")) return "分享课堂相册";
        String resource = resourceOf(path);
        String verb = switch (method) {
            case "POST" -> "新增";
            case "PUT", "PATCH" -> "修改";
            case "DELETE" -> "删除";
            default -> "操作";
        };
        return verb + resource;
    }

    /** 高频只读 / AI 建议类 POST 不进审计库（标记已读、AI 建议、试聊预览、状态查询、发送前风险词预检） */
    private boolean isLowValueRequest(String method, String path) {
        if (!"POST".equals(method)) {
            return false;
        }
        return "/api/wecom/read".equals(path)
                || "/api/wecom/read-all".equals(path)
                || "/api/wecom/ai-preview".equals(path)
                || "/api/wecom/service-state".equals(path)
                || "/api/wecom/quality/precheck".equals(path)
                || path.matches(".*/api/wecom/conversations/[^/]+/ai-suggestions");
    }

    private String resourceOf(String path) {
        String cleaned = path.replaceFirst("^/api/", "");
        int slash = cleaned.indexOf('/');
        String head = slash >= 0 ? cleaned.substring(0, slash) : cleaned;
        Map<String, String> names = Map.ofEntries(
                Map.entry("leads", "线索"), Map.entry("students", "学员"), Map.entry("classes", "班级"),
                Map.entry("courses", "课程"), Map.entry("staff", "员工"), Map.entry("campuses", "校区"),
                Map.entry("orders", "收费单"), Map.entry("renewals", "续费任务"), Map.entry("trials", "试听"),
                Map.entry("trial-invites", "试听邀约"), Map.entry("notices", "提醒"), Map.entry("albums", "相册"),
                Map.entry("surveys", "满意度调查"), Map.entry("parent-meetings", "家长会"),
                Map.entry("wechat-mp", "家校触达"), Map.entry("wecom", "微信客服"), Map.entry("marketing", "营销"),
                Map.entry("feedback", "课后反馈"), Map.entry("checkin", "打卡"), Map.entry("checkins", "打卡"),
                Map.entry("leaves", "请假"), Map.entry("lesson-hours", "课时"), Map.entry("settings", "设置"),
                Map.entry("platform", "平台"), Map.entry("subjects", "学科"), Map.entry("classrooms", "教室"),
                Map.entry("referrals", "转介绍"), Map.entry("materials", "教材"), Map.entry("assessment", "测评"),
                Map.entry("points", "积分"), Map.entry("purchase", "采购单"),
                Map.entry("promotions", "优惠方案"), Map.entry("parent", "家长端"));
        return names.getOrDefault(head, "数据");
    }

    private static Long toLong(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return Long.valueOf(String.valueOf(value));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String trim(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() > max ? value.substring(0, max) : value;
    }
}
