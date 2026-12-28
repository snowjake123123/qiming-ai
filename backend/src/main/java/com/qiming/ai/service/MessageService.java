package com.qiming.ai.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.Student;
import com.qiming.ai.entity.SysWechatMpConfig;
import com.qiming.ai.mapper.StudentMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 消息触达（规格第二节）：模板 → 服务号模板消息 → 阿里云短信 → 站内信。
 *
 * <p>业务侧只调 {@link #sendByBiz}，渠道不可用一律 SKIPPED 并降级，任何异常都在本类内消化，
 * 绝不把失败抛回支付 / 退费主流程。密钥（短信 AccessKey Secret、公众号 AppSecret）以 AES-GCM
 * 密文写 msg_config，接口只回显掩码与是否已配置。</p>
 *
 * <p>一次性通知按 refType+refId+templateCode 24h 幂等；短信按「手机号+模板」日 1 周 3、
 * 全局每分钟 60 条；静默时段 21:00–08:00 顺延到次日 08:30（强提醒模板除外）；
 * 失败重试 3 次（30s/2min/10min），最终失败生成待办并计入失败告警。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class MessageService {

    public static final String CH_WECHAT = "WECHAT_MP";
    public static final String CH_SMS = "SMS";
    public static final String CH_INBOX = "INBOX";

    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_SENT = "SENT";
    public static final String STATUS_DELIVERED = "DELIVERED";
    public static final String STATUS_FAILED = "FAILED";
    public static final String STATUS_SKIPPED = "SKIPPED";

    public static final String RECEIVER_PARENT = "PARENT";
    public static final String RECEIVER_STAFF = "STAFF";
    public static final String TODO_TYPE = "MSG_SEND_ALERT";

    /** 一次性通知：24 小时内同 ref 同模板只发一次 */
    private static final Set<String> ONE_TIME = Set.of(
            "ENROLL_SUCCESS", "REFUND_DONE", "CONTRACT_SIGN", "PAYROLL_PAID",
            "GIFT_RECEIVED", "REFUND_FAILED", "MAKEUP_NOTICE");

    private static final String CIPHER_PREFIX = "$aes:";
    private static final String DEV_MASTER_KEY = "qiming-local-msg-dev-master-key";
    private static final int[] RETRY_DELAY_SECONDS = {30, 120, 600};
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final StudentMapper studentMapper;
    private final ScopeService scopeService;
    private final TodoService todoService;
    private final WechatMpService wechatMpService;
    private final Environment environment;

    @Value("${qiming.msg.mock-enabled:false}")
    private boolean mockEnabledForEnv;

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(8)).build();
    private final Map<Long, String> tokenCache = new ConcurrentHashMap<>();
    private final Map<Long, Long> tokenExpire = new ConcurrentHashMap<>();

    /** 业务发送请求：变量已渲染前的原始键值 */
    public record SendRequest(Long orgId, String templateCode, String receiverType, Long receiverId,
                              String phone, String openid, String refType, Long refId,
                              Map<String, String> variables) {
    }

    // ==================== 渠道配置 ====================

    public Map<String, Object> configView(Long orgId) {
        Map<String, Object> sms = smsConfig(orgId);
        Map<String, Object> wechat = wechatConfig(orgId);
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("sms", maskView(sms, "accessKeyId", "accessKeySecret", smsReady(orgId)));
        view.put("wechat", maskView(wechat, "appId", "appSecret", wechatReady(orgId)));
        view.put("inbox", Map.of("enabled", true, "ready", true, "tip", "站内信始终可用，无需配置"));
        view.put("mockEnabled", mockAllowed());
        return view;
    }

    private Map<String, Object> maskView(Map<String, Object> cfg, String idKey, String secretKey, boolean ready) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("enabled", bool(cfg.get("enabled")));
        item.put("ready", ready);
        String id = str(cfg.get(idKey));
        item.put(idKey, id == null ? null : mask(id));
        item.put(idKey + "Filled", id != null && !id.isBlank());
        String secret = str(cfg.get(secretKey));
        item.put(secretKey + "Filled", secret != null && !secret.isBlank());
        item.put(secretKey + "Masked", secret == null || secret.isBlank() ? null : "****" + tail(secret));
        item.put("signName", cfg.get("signName"));
        item.put("quietStart", cfg.getOrDefault("quietStart", "21:00"));
        item.put("quietEnd", cfg.getOrDefault("quietEnd", "08:00"));
        item.put("deferTo", cfg.getOrDefault("deferTo", "08:30"));
        item.put("ratePerMinute", cfg.getOrDefault("ratePerMinute", 60));
        item.put("mock", bool(cfg.get("mock")));
        item.put("mockFail", bool(cfg.get("mockFail")));
        return item;
    }

    public Map<String, Object> saveConfig(Long orgId, Long userId, Map<String, Object> body) {
        if (body == null) {
            throw new BizException(400, "配置内容不能为空");
        }
        // 渠道凭据统一保存在「家校触达」配置（sys_wechat_mp_config），这里只做字段映射，避免两套配置各填一半
        Map<String, Object> flat = new LinkedHashMap<>();
        Map<String, Object> smsBody = mapOf(body.get("sms"));
        if (smsBody != null) {
            if (smsBody.containsKey("enabled")) {
                flat.put("smsEnabled", bool(smsBody.get("enabled")));
            }
            if (smsBody.containsKey("accessKeyId")) {
                flat.put("smsAccessKey", str(smsBody.get("accessKeyId")));
            }
            String akSecret = str(smsBody.get("accessKeySecret"));
            if (smsBody.containsKey("accessKeySecret") && akSecret != null && !akSecret.isBlank()
                    && !akSecret.contains("****")) {
                flat.put("smsAccessSecret", akSecret);
            }
            if (smsBody.containsKey("signName")) {
                flat.put("smsSignName", str(smsBody.get("signName")));
            }
            if (bool(smsBody.get("clearAccessKey"))) {
                flat.put("smsAccessKey", "");
                flat.put("smsAccessSecret", "");
            }
        }
        Map<String, Object> wxBody = mapOf(body.get("wechat"));
        if (wxBody != null) {
            if (wxBody.containsKey("enabled")) {
                flat.put("enabled", bool(wxBody.get("enabled")));
            }
            if (wxBody.containsKey("appId")) {
                flat.put("appId", str(wxBody.get("appId")));
            }
            String appSecret = str(wxBody.get("appSecret"));
            if (wxBody.containsKey("appSecret") && appSecret != null && !appSecret.isBlank()
                    && !appSecret.contains("****")) {
                flat.put("appSecret", appSecret);
            }
            if (bool(wxBody.get("clearAppSecret"))) {
                flat.put("appSecret", "");
            }
        }
        if (!flat.isEmpty()) {
            wechatMpService.save(orgId, flat);
            tokenCache.remove(orgId);
            tokenExpire.remove(orgId);
        }
        return configView(orgId);
    }

    private void saveConfigRow(Long orgId, String channel, boolean enabled, Map<String, Object> raw, Long userId) {
        Map<String, Object> stored = new LinkedHashMap<>(raw);
        for (String key : List.of("accessKeyId", "accessKeySecret", "appSecret")) {
            String value = str(stored.get(key));
            if (value != null && !value.isBlank() && !value.startsWith(CIPHER_PREFIX)) {
                stored.put(key, encrypt(orgId, value));
            }
        }
        String json;
        try {
            json = objectMapper.writeValueAsString(stored);
        } catch (Exception e) {
            throw new BizException(500, "消息配置保存失败");
        }
        Integer exists = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM msg_config WHERE org_id = ? AND channel = ?", Integer.class, orgId, channel);
        if (exists != null && exists > 0) {
            jdbcTemplate.update("UPDATE msg_config SET enabled = ?, config_json = ?, updated_by = ?, updated_at = ?"
                            + " WHERE org_id = ? AND channel = ?",
                    enabled ? 1 : 0, json, userId, LocalDateTime.now(), orgId, channel);
        } else {
            jdbcTemplate.update("INSERT INTO msg_config(org_id, channel, enabled, config_json, updated_by, updated_at)"
                            + " VALUES (?, ?, ?, ?, ?, ?)",
                    orgId, channel, enabled ? 1 : 0, json, userId, LocalDateTime.now());
        }
    }

    private Map<String, Object> smsConfig(Long orgId) {
        // 渠道凭据以「家校触达」配置为唯一来源，旧 msg_config 仅保留静默时段 / 限流等运行参数
        Map<String, Object> cfg = new LinkedHashMap<>(loadConfig(orgId, CH_SMS));
        SysWechatMpConfig shared = wechatMpService.config(orgId);
        if (shared != null) {
            if (shared.getSmsEnabled() != null) {
                cfg.put("enabled", shared.getSmsEnabled() == 1);
            }
            if (notBlank(shared.getSmsAccessKey())) {
                cfg.put("accessKeyId", shared.getSmsAccessKey());
            }
            if (notBlank(shared.getSmsAccessSecret())) {
                cfg.put("accessKeySecret", shared.getSmsAccessSecret());
            }
            if (notBlank(shared.getSmsSignName())) {
                cfg.put("signName", shared.getSmsSignName());
            }
        }
        cfg.putIfAbsent("quietStart", "21:00");
        cfg.putIfAbsent("quietEnd", "08:00");
        cfg.putIfAbsent("deferTo", "08:30");
        cfg.putIfAbsent("ratePerMinute", 60);
        return cfg;
    }

    private Map<String, Object> wechatConfig(Long orgId) {
        Map<String, Object> cfg = new LinkedHashMap<>(loadConfig(orgId, CH_WECHAT));
        SysWechatMpConfig shared = wechatMpService.config(orgId);
        if (shared != null) {
            if (shared.getEnabled() != null) {
                cfg.put("enabled", shared.getEnabled() == 1);
            }
            if (notBlank(shared.getAppId())) {
                cfg.put("appId", shared.getAppId());
            }
            if (notBlank(shared.getAppSecret())) {
                cfg.put("appSecret", shared.getAppSecret());
            }
            cfg.put("mpType", shared.getMpType() == null || shared.getMpType().isBlank()
                    ? "SERVICE" : shared.getMpType());
            cfg.put("kfFallback", shared.getKfFallback() != null && shared.getKfFallback() == 1);
        }
        return cfg;
    }

    private Map<String, Object> loadConfig(Long orgId, String channel) {
        List<Map<String, Object>> rows = jdbcTemplate.query(
                "SELECT enabled, config_json FROM msg_config WHERE org_id = ? AND channel = ?",
                (rs, i) -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("enabled", rs.getInt("enabled") == 1);
                    row.put("json", rs.getString("config_json"));
                    return row;
                }, orgId, channel);
        Map<String, Object> cfg = new LinkedHashMap<>();
        if (rows.isEmpty()) {
            cfg.put("enabled", false);
            return cfg;
        }
        Map<String, Object> row = rows.get(0);
        cfg.put("enabled", bool(row.get("enabled")));
        try {
            JsonNode node = objectMapper.readTree(str(row.get("json")) == null ? "{}" : str(row.get("json")));
            node.fields().forEachRemaining(e -> cfg.put(e.getKey(),
                    e.getValue().isBoolean() ? e.getValue().asBoolean() : e.getValue().asText()));
        } catch (Exception e) {
            log.warn("msg config parse failed org={} channel={}: {}", orgId, channel, e.getMessage());
        }
        for (String key : List.of("accessKeyId", "accessKeySecret", "appSecret")) {
            cfg.computeIfPresent(key, (k, v) -> decrypt(orgId, str(v)));
        }
        return cfg;
    }

    public boolean smsReady(Long orgId) {
        Map<String, Object> cfg = smsConfig(orgId);
        return bool(cfg.get("enabled")) && notBlank(str(cfg.get("accessKeyId")))
                && notBlank(str(cfg.get("accessKeySecret"))) && notBlank(str(cfg.get("signName")));
    }

    public boolean wechatReady(Long orgId) {
        Map<String, Object> cfg = wechatConfig(orgId);
        // 订阅号没有模板消息能力，微信侧由「家校触达」的客服消息兜底通道处理，这里按未配置降级短信 / 站内信
        if ("SUBSCRIPTION".equalsIgnoreCase(str(cfg.get("mpType")))) {
            return false;
        }
        return bool(cfg.get("enabled")) && notBlank(str(cfg.get("appId")))
                && notBlank(str(cfg.get("appSecret")));
    }

    public boolean anyChannelReady(Long orgId) {
        return smsReady(orgId) || wechatReady(orgId);
    }

    // ==================== 模板 ====================

    public List<Map<String, Object>> templates(Long orgId) {
        List<Map<String, Object>> rows = jdbcTemplate.query(
                "SELECT id, org_id, code, name, channel, channels, third_code, title, content, variables,"
                        + " enabled, strong, marketing FROM msg_template WHERE org_id = 0 OR org_id = ?"
                        + " ORDER BY code, org_id DESC",
                (rs, i) -> {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("id", rs.getLong("id"));
                    item.put("orgId", rs.getLong("org_id"));
                    item.put("code", rs.getString("code"));
                    item.put("name", rs.getString("name"));
                    item.put("channel", rs.getString("channel"));
                    item.put("channels", rs.getString("channels"));
                    item.put("thirdCode", rs.getString("third_code"));
                    item.put("title", rs.getString("title"));
                    item.put("content", rs.getString("content"));
                    item.put("variables", rs.getString("variables"));
                    item.put("enabled", rs.getInt("enabled") == 1);
                    item.put("strong", rs.getInt("strong") == 1);
                    item.put("marketing", rs.getInt("marketing") == 1);
                    return item;
                }, orgId);
        Map<String, Map<String, Object>> merged = new LinkedHashMap<>();
        for (Map<String, Object> row : rows) {
            String code = str(row.get("code"));
            Map<String, Object> exists = merged.get(code);
            if (exists == null || longOf(row.get("orgId")) > longOf(exists.get("orgId"))) {
                merged.put(code, row);
            }
        }
        return new ArrayList<>(merged.values());
    }

    public Map<String, Object> updateTemplate(Long orgId, Long id, Map<String, Object> body) {
        List<Map<String, Object>> rows = jdbcTemplate.query(
                "SELECT id, org_id, code, channel FROM msg_template WHERE id = ?",
                (rs, i) -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("id", rs.getLong("id"));
                    row.put("orgId", rs.getLong("org_id"));
                    row.put("code", rs.getString("code"));
                    row.put("channel", rs.getString("channel"));
                    return row;
                }, id);
        if (rows.isEmpty()) {
            throw new BizException(404, "模板不存在");
        }
        Map<String, Object> row = rows.get(0);
        Long rowOrg = longOf(row.get("orgId"));
        if (rowOrg != 0L && !rowOrg.equals(orgId)) {
            throw new BizException(403, "不能修改其他机构的模板");
        }
        Map<String, Object> data = body == null ? Map.of() : body;
        Long targetId = id;
        if (rowOrg == 0L) {
            // 平台内置模板被机构修改时，复制一份机构级覆盖行，避免影响其他机构
            Integer exists = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM msg_template WHERE org_id = ?"
                    + " AND code = ? AND channel = ?", Integer.class, orgId, row.get("code"), row.get("channel"));
            if (exists == null || exists == 0) {
                jdbcTemplate.update("INSERT INTO msg_template(org_id, code, name, channel, channels, third_code,"
                                + " title, content, variables, enabled, strong, marketing, created_at)"
                                + " SELECT ?, code, name, channel, channels, third_code, title, content, variables,"
                                + " enabled, strong, marketing, ? FROM msg_template WHERE id = ?",
                        orgId, LocalDateTime.now(), id);
            }
            targetId = jdbcTemplate.queryForObject("SELECT id FROM msg_template WHERE org_id = ? AND code = ?"
                    + " AND channel = ?", Long.class, orgId, row.get("code"), row.get("channel"));
        }
        List<String> sets = new ArrayList<>();
        List<Object> args = new ArrayList<>();
        if (data.containsKey("enabled")) {
            sets.add("enabled = ?");
            args.add(bool(data.get("enabled")) ? 1 : 0);
        }
        if (data.containsKey("thirdCode")) {
            sets.add("third_code = ?");
            args.add(clip(str(data.get("thirdCode")), 64));
        }
        if (data.containsKey("content")) {
            sets.add("content = ?");
            args.add(str(data.get("content")));
        }
        if (data.containsKey("variables")) {
            sets.add("variables = ?");
            args.add(clip(str(data.get("variables")), 500));
        }
        if (!sets.isEmpty()) {
            sets.add("updated_at = ?");
            args.add(LocalDateTime.now());
            args.add(targetId);
            jdbcTemplate.update("UPDATE msg_template SET " + String.join(", ", sets) + " WHERE id = ?",
                    args.toArray());
        }
        return templates(orgId).stream().filter(t -> row.get("code").equals(t.get("code")))
                .findFirst().orElse(Map.of());
    }

    // ==================== 发送 ====================

    /**
     * 业务统一入口：不抛异常、不阻断主流程；内部异常一律落 FAILED / SKIPPED 日志
     */
    public void sendByBiz(String templateCode, String refType, Long refId, String receiverType, Long receiverId,
                          String phone, String openid, Map<String, String> variables) {
        try {
            Long orgId = UserContext.orgId();
            if (orgId == null) {
                return;
            }
            send(new SendRequest(orgId, templateCode, receiverType, receiverId, phone, openid,
                    refType, refId, variables == null ? Map.of() : variables), false);
        } catch (Exception e) {
            log.warn("msg sendByBiz failed code={} ref={}:{} {}", templateCode, refType, refId, e.getMessage());
        }
    }

    /** 业务入口简化版：按学员接收，手机号 / openid / 姓名由学员档案补齐 */
    public void sendToStudent(String templateCode, Long studentId, String refType, Long refId,
                              Map<String, String> variables) {
        sendByBiz(templateCode, refType, refId, RECEIVER_PARENT, studentId, null, null, variables);
    }

    /**
     * 显式指定机构的站内信发送：OAuth 回调等无登录态场景使用（不依赖 UserContext）
     */
    public void sendInboxToStudent(Long orgId, String templateCode, Long studentId, String refType, Long refId,
                                   Map<String, String> variables) {
        if (orgId == null || studentId == null) {
            return;
        }
        try {
            send(new SendRequest(orgId, templateCode, RECEIVER_PARENT, studentId, null, null,
                    refType, refId, variables == null ? Map.of() : variables), false);
        } catch (Exception e) {
            log.warn("msg sendInboxToStudent failed code={} student={}: {}", templateCode, studentId, e.getMessage());
        }
    }

    public Map<String, Object> send(SendRequest req, boolean force) {
        Map<String, Object> result = new LinkedHashMap<>();
        String eventId = "M" + System.currentTimeMillis() + String.format("%04d", new SecureRandom().nextInt(10000));
        Map<String, Object> tpl = template(req.orgId(), req.templateCode());
        if (tpl == null) {
            result.put("status", STATUS_SKIPPED);
            result.put("reason", "TEMPLATE_MISSING");
            return result;
        }
        if (!bool(tpl.get("enabled"))) {
            result.put("status", STATUS_SKIPPED);
            result.put("reason", "TEMPLATE_DISABLED");
            return result;
        }
        Student student = null;
        if (req.receiverId() != null && !RECEIVER_STAFF.equals(req.receiverType())) {
            student = studentMapper.selectById(req.receiverId());
        }
        String phone = firstNonBlank(req.phone(), student == null ? null : student.getParentPhone());
        String openid = firstNonBlank(req.openid(), student == null ? null : student.getWechatOpenid());
        Map<String, String> vars = new LinkedHashMap<>(req.variables() == null ? Map.of() : req.variables());
        if (student != null) {
            vars.putIfAbsent("studentName", student.getName());
            vars.putIfAbsent("campusName", "");
        }
        String content = render(str(tpl.get("content")), vars);
        boolean strong = bool(tpl.get("strong"));
        boolean marketing = bool(tpl.get("marketing"));
        if (marketing && optedOut(req.orgId(), req.receiverType(), req.receiverId())) {
            insertLog(eventId, req, CH_INBOX, phone, openid, content, STATUS_SKIPPED, null, "OPT_OUT",
                    "家长已关闭营销类通知", Map.of());
            result.put("status", STATUS_SKIPPED);
            result.put("reason", "OPT_OUT");
            return result;
        }
        if (!force && ONE_TIME.contains(req.templateCode())
                && existsSent(req.orgId(), req.refType(), req.refId(), req.templateCode(), 24)) {
            insertLog(eventId, req, CH_INBOX, phone, openid, content, STATUS_SKIPPED, null, "IDEMPOTENT",
                    "24 小时内已发送过同类通知", Map.of());
            result.put("status", STATUS_SKIPPED);
            result.put("reason", "IDEMPOTENT");
            return result;
        }
        List<String> chain = chain(str(tpl.get("channels")));
        boolean failed = false;
        String lastReason = null;
        for (String channel : chain) {
            if (overGlobalLimit(req.orgId())) {
                insertLog(eventId, req, channel, phone, openid, content, STATUS_SKIPPED, null,
                        "GLOBAL_RATE_LIMIT", "全机构每分钟发送量已达上限", Map.of());
                lastReason = "GLOBAL_RATE_LIMIT";
                continue;
            }
            if (CH_WECHAT.equals(channel)) {
                if (!wechatReady(req.orgId())) {
                    insertLog(eventId, req, channel, phone, openid, content, STATUS_SKIPPED, null,
                            "NOT_CONFIGURED", "服务号模板消息未配置", Map.of());
                    lastReason = "NOT_CONFIGURED";
                    continue;
                }
                if (!notBlank(openid)) {
                    insertLog(eventId, req, channel, phone, openid, content, STATUS_SKIPPED, null,
                            "NO_OPENID", "接收人没有 openid，降级短信", Map.of());
                    lastReason = "NO_OPENID";
                    continue;
                }
                Map<String, Object> sent = sendWechat(req.orgId(), openid, str(tpl.get("thirdCode")),
                        str(tpl.get("title")), content, str(tpl.get("code")));
                boolean ok = Boolean.TRUE.equals(sent.get("ok"));
                if (!ok && "TEMPLATE_NOT_CONFIGURED".equals(str(sent.get("errorCode")))) {
                    // 模板 ID 未填属于未配置，按跳过降级到短信 / 站内信，不记为发送失败
                    insertLog(eventId, req, channel, phone, openid, content, STATUS_SKIPPED, null,
                            "TEMPLATE_NOT_CONFIGURED", str(sent.get("errorMsg")), Map.of());
                    lastReason = "TEMPLATE_NOT_CONFIGURED";
                    continue;
                }
                Long logId = insertLog(eventId, req, channel, phone, openid, content,
                        ok ? STATUS_SENT : STATUS_FAILED, str(sent.get("providerId")),
                        ok ? null : str(sent.get("errorCode")), ok ? null : str(sent.get("errorMsg")),
                        ok ? Map.of() : Map.of("nextRetryAt", nextRetry(0)));
                if (ok) {
                    result.put("status", STATUS_SENT);
                    result.put("channel", channel);
                    result.put("eventId", eventId);
                    result.put("logId", logId);
                    return result;
                }
                failed = true;
                lastReason = str(sent.get("errorMsg"));
                continue;
            }
            if (CH_SMS.equals(channel)) {
                if (!smsReady(req.orgId())) {
                    insertLog(eventId, req, channel, phone, openid, content, STATUS_SKIPPED, null,
                            "NOT_CONFIGURED", "短信服务未配置，降级站内信", Map.of());
                    lastReason = "NOT_CONFIGURED";
                    continue;
                }
                if (!notBlank(phone)) {
                    insertLog(eventId, req, channel, phone, openid, content, STATUS_SKIPPED, null,
                            "NO_PHONE", "家长缺手机号，降级站内信", Map.of());
                    if (RECEIVER_PARENT.equals(req.receiverType())) {
                        createTodo(req.orgId(), "家长缺手机号，消息降级站内信",
                                "学员 " + (student == null ? req.receiverId() : student.getName())
                                        + " 未填写家长手机号，已改发站内信", "STUDENT", req.receiverId());
                    }
                    lastReason = "NO_PHONE";
                    continue;
                }
                if (smsRateLimited(req.orgId(), req.templateCode(), phone)) {
                    insertLog(eventId, req, channel, phone, openid, content, STATUS_SKIPPED, null,
                            "RATE_LIMIT", "同手机号同模板当日 / 本周发送次数已达上限", Map.of());
                    lastReason = "RATE_LIMIT";
                    continue;
                }
                if (inQuietHours(req.orgId()) && !strong) {
                    LocalDateTime at = nextDeferTime(req.orgId());
                    insertLog(eventId, req, channel, phone, openid, content, STATUS_PENDING, null, "QUIET_HOURS",
                            "静默时段，顺延至 " + at.format(TS), Map.of("scheduledAt", at));
                    result.put("status", STATUS_PENDING);
                    result.put("channel", channel);
                    result.put("scheduledAt", at);
                    result.put("eventId", eventId);
                    return result;
                }
                Map<String, Object> sent = sendSms(req.orgId(), phone, str(tpl.get("code")), vars, content);
                boolean ok = Boolean.TRUE.equals(sent.get("ok"));
                if (!ok && "TEMPLATE_NOT_CONFIGURED".equals(str(sent.get("errorCode")))) {
                    insertLog(eventId, req, channel, phone, openid, content, STATUS_SKIPPED, null,
                            "TEMPLATE_NOT_CONFIGURED", str(sent.get("errorMsg")), Map.of());
                    lastReason = "TEMPLATE_NOT_CONFIGURED";
                    continue;
                }
                Long logId = insertLog(eventId, req, channel, phone, openid, content,
                        ok ? STATUS_SENT : STATUS_FAILED, str(sent.get("providerId")),
                        ok ? null : str(sent.get("errorCode")), ok ? null : str(sent.get("errorMsg")),
                        ok ? Map.of() : Map.of("nextRetryAt", nextRetry(0)));
                if (ok) {
                    result.put("status", STATUS_SENT);
                    result.put("channel", channel);
                    result.put("eventId", eventId);
                    result.put("logId", logId);
                    return result;
                }
                failed = true;
                lastReason = str(sent.get("errorMsg"));
                continue;
            }
            // 站内信始终可用，作为最后兜底
            Long logId = insertLog(eventId, req, CH_INBOX, phone, openid, content, STATUS_SENT, null,
                    null, null, Map.of());
            result.put("status", STATUS_SENT);
            result.put("channel", CH_INBOX);
            result.put("eventId", eventId);
            result.put("logId", logId);
            return result;
        }
        result.put("status", failed ? STATUS_FAILED : STATUS_SKIPPED);
        if (lastReason != null) {
            result.put("reason", lastReason);
        }
        result.put("eventId", eventId);
        return result;
    }

    private Map<String, Object> template(Long orgId, String code) {
        List<Map<String, Object>> rows = jdbcTemplate.query(
                "SELECT id, org_id, code, name, channel, channels, third_code, title, content, variables,"
                        + " enabled, strong, marketing FROM msg_template WHERE code = ? AND (org_id = 0 OR org_id = ?)"
                        + " ORDER BY org_id DESC LIMIT 1",
                (rs, i) -> {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("id", rs.getLong("id"));
                    item.put("orgId", rs.getLong("org_id"));
                    item.put("code", rs.getString("code"));
                    item.put("name", rs.getString("name"));
                    item.put("channel", rs.getString("channel"));
                    item.put("channels", rs.getString("channels"));
                    item.put("thirdCode", rs.getString("third_code"));
                    item.put("title", rs.getString("title"));
                    item.put("content", rs.getString("content"));
                    item.put("variables", rs.getString("variables"));
                    item.put("enabled", rs.getInt("enabled") == 1);
                    item.put("strong", rs.getInt("strong") == 1);
                    item.put("marketing", rs.getInt("marketing") == 1);
                    return item;
                }, code, orgId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    // ==================== 渠道实现 ====================

    private Map<String, Object> sendSms(Long orgId, String phone, String templateCode,
                                        Map<String, String> vars, String content) {
        Map<String, Object> cfg = smsConfig(orgId);
        Map<String, Object> result = new LinkedHashMap<>();
        if (mockAllowed() && bool(cfg.get("mock"))) {
            if (bool(cfg.get("mockFail"))) {
                result.put("ok", false);
                result.put("errorCode", "isv.BUSINESS_LIMIT_CONTROL");
                result.put("errorMsg", "触发号码天级流控（模拟失败）");
                return result;
            }
            result.put("ok", true);
            result.put("providerId", "MOCK" + System.currentTimeMillis());
            return result;
        }
        try {
            String templateId = templateThirdCode(orgId, templateCode, CH_SMS);
            if (!notBlank(templateId)) {
                result.put("ok", false);
                result.put("errorCode", "TEMPLATE_NOT_CONFIGURED");
                result.put("errorMsg", "短信模板未报备，请先在模板管理填写第三方模板 ID");
                return result;
            }
            String params = objectMapper.writeValueAsString(vars);
            Map<String, String> query = new LinkedHashMap<>();
            query.put("AccessKeyId", str(cfg.get("accessKeyId")));
            query.put("Action", "SendSms");
            query.put("Format", "JSON");
            query.put("PhoneNumbers", phone);
            query.put("RegionId", "cn-hangzhou");
            query.put("SignName", str(cfg.get("signName")));
            query.put("SignatureMethod", "HMAC-SHA1");
            query.put("SignatureNonce", UUID.randomUUID().toString());
            query.put("SignatureVersion", "1.0");
            query.put("TemplateCode", templateId);
            query.put("TemplateParam", params);
            query.put("Timestamp", TS.withZone(ZoneOffset.UTC).format(LocalDateTime.now(ZoneOffset.UTC)));
            query.put("Version", "2017-05-25");
            String signature = aliyunSign(query, str(cfg.get("accessKeySecret")));
            query.put("Signature", signature);
            StringBuilder form = new StringBuilder();
            for (Map.Entry<String, String> e : query.entrySet()) {
                if (form.length() > 0) {
                    form.append('&');
                }
                form.append(percent(e.getKey())).append('=').append(percent(e.getValue()));
            }
            HttpRequest request = HttpRequest.newBuilder(URI.create("https://dysmsapi.aliyuncs.com/"))
                    .timeout(Duration.ofSeconds(8))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(form.toString())).build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            JsonNode node = objectMapper.readTree(response.body());
            String code = node.path("Code").asText("");
            if ("OK".equalsIgnoreCase(code)) {
                result.put("ok", true);
                result.put("providerId", node.path("BizId").asText(""));
                return result;
            }
            result.put("ok", false);
            result.put("errorCode", code);
            result.put("errorMsg", node.path("Message").asText("短信发送失败"));
            return result;
        } catch (Exception e) {
            result.put("ok", false);
            result.put("errorCode", "SMS_EXCEPTION");
            result.put("errorMsg", clip(e.getMessage(), 180));
            return result;
        }
    }

    private Map<String, Object> sendWechat(Long orgId, String openid, String templateId,
                                           String title, String content, String templateCode) {
        Map<String, Object> cfg = wechatConfig(orgId);
        Map<String, Object> result = new LinkedHashMap<>();
        if (mockAllowed() && bool(cfg.get("mock"))) {
            if (bool(cfg.get("mockFail"))) {
                result.put("ok", false);
                result.put("errorCode", "40003");
                result.put("errorMsg", "invalid openid（模拟失败）");
                return result;
            }
            result.put("ok", true);
            result.put("providerId", "MOCKWX" + System.currentTimeMillis());
            return result;
        }
        try {
            String id = notBlank(templateId) ? templateId : templateThirdCode(orgId, templateCode, CH_WECHAT);
            if (!notBlank(id)) {
                result.put("ok", false);
                result.put("errorCode", "TEMPLATE_NOT_CONFIGURED");
                result.put("errorMsg", "服务号模板 ID 未配置");
                return result;
            }
            String token = accessToken(orgId);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("first", Map.of("value", clip(title, 60)));
            data.put("keyword1", Map.of("value", clip(content, 300)));
            data.put("remark", Map.of("value", "启明AI"));
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("touser", openid);
            body.put("template_id", id);
            body.put("data", data);
            HttpRequest request = HttpRequest.newBuilder(URI.create(
                            "https://api.weixin.qq.com/cgi-bin/message/template/send?access_token=" + token))
                    .timeout(Duration.ofSeconds(8))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body))).build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            JsonNode node = objectMapper.readTree(response.body());
            int errcode = node.path("errcode").asInt(-1);
            if (errcode == 0) {
                result.put("ok", true);
                result.put("providerId", node.path("msgid").asText(""));
                return result;
            }
            result.put("ok", false);
            result.put("errorCode", String.valueOf(errcode));
            result.put("errorMsg", node.path("errmsg").asText("模板消息发送失败"));
            return result;
        } catch (Exception e) {
            result.put("ok", false);
            result.put("errorCode", "WECHAT_EXCEPTION");
            result.put("errorMsg", clip(e.getMessage(), 180));
            return result;
        }
    }

    private String accessToken(Long orgId) throws Exception {
        Long expire = tokenExpire.get(orgId);
        if (expire != null && expire > System.currentTimeMillis() && tokenCache.containsKey(orgId)) {
            return tokenCache.get(orgId);
        }
        Map<String, Object> cfg = wechatConfig(orgId);
        String url = "https://api.weixin.qq.com/cgi-bin/token?grant_type=client_credential&appid="
                + percent(str(cfg.get("appId"))) + "&secret=" + percent(str(cfg.get("appSecret")));
        HttpResponse<String> response = http.send(HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(8)).GET().build(), HttpResponse.BodyHandlers.ofString());
        JsonNode node = objectMapper.readTree(response.body());
        String token = node.path("access_token").asText("");
        if (!notBlank(token)) {
            throw new IllegalStateException("获取 access_token 失败：" + node.path("errmsg").asText(""));
        }
        tokenCache.put(orgId, token);
        tokenExpire.put(orgId, System.currentTimeMillis() + 7000_000L);
        return token;
    }

    private String templateThirdCode(Long orgId, String code, String channel) {
        List<String> rows = jdbcTemplate.query(
                "SELECT third_code FROM msg_template WHERE code = ? AND channel = ? AND (org_id = 0 OR org_id = ?)"
                        + " AND third_code IS NOT NULL AND third_code <> '' ORDER BY org_id DESC LIMIT 1",
                (rs, i) -> rs.getString(1), code, channel, orgId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private static String aliyunSign(Map<String, String> params, String secret) throws Exception {
        List<String> keys = new ArrayList<>(params.keySet());
        keys.sort(Comparator.naturalOrder());
        StringBuilder canonical = new StringBuilder();
        for (String key : keys) {
            if (canonical.length() > 0) {
                canonical.append('&');
            }
            canonical.append(percent(key)).append('=').append(percent(params.get(key)));
        }
        String stringToSign = "POST&" + percent("/") + "&" + percent(canonical.toString());
        Mac mac = Mac.getInstance("HmacSHA1");
        mac.init(new SecretKeySpec((secret + "&").getBytes(StandardCharsets.UTF_8), "HmacSHA1"));
        return Base64.getEncoder().encodeToString(mac.doFinal(stringToSign.getBytes(StandardCharsets.UTF_8)));
    }

    private static String percent(String value) {
        try {
            return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8)
                    .replace("+", "%20").replace("*", "%2A").replace("%7E", "~");
        } catch (Exception e) {
            return "";
        }
    }

    private boolean mockAllowed() {
        return mockEnabledForEnv && (environment.acceptsProfiles(p -> p.test("h2") || p.test("local")
                || p.test("test")));
    }

    // ==================== 频控 / 静默 / 重试 ====================

    private boolean existsSent(Long orgId, String refType, Long refId, String code, int hours) {
        if (refType == null || refId == null) {
            return false;
        }
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM msg_send_log WHERE org_id = ? AND ref_type = ? AND ref_id = ?"
                        + " AND template_code = ? AND status IN ('SENT','DELIVERED') AND created_at >= ?",
                Integer.class, orgId, refType, refId, code, LocalDateTime.now().minusHours(hours));
        return count != null && count > 0;
    }

    private boolean smsRateLimited(Long orgId, String code, String phone) {
        String masked = maskPhone(phone);
        Integer today = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM msg_send_log WHERE org_id = ? AND template_code = ? AND channel = 'SMS'"
                        + " AND phone = ? AND status IN ('SENT','DELIVERED') AND created_at >= ?",
                Integer.class, orgId, code, masked, LocalDate.now().atStartOfDay());
        if (today != null && today >= 1) {
            return true;
        }
        Integer week = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM msg_send_log WHERE org_id = ? AND template_code = ? AND channel = 'SMS'"
                        + " AND phone = ? AND status IN ('SENT','DELIVERED') AND created_at >= ?",
                Integer.class, orgId, code, masked, LocalDate.now().minusDays(7).atStartOfDay());
        return week != null && week >= 3;
    }

    private boolean overGlobalLimit(Long orgId) {
        int limit = intOf(smsConfig(orgId).get("ratePerMinute"), 60);
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM msg_send_log WHERE org_id = ? AND status IN ('SENT','DELIVERED')"
                        + " AND created_at >= ?", Integer.class, orgId, LocalDateTime.now().minusMinutes(1));
        return count != null && count >= limit;
    }

    private boolean inQuietHours(Long orgId) {
        Map<String, Object> cfg = smsConfig(orgId);
        LocalTime now = LocalTime.now();
        LocalTime start = parseTime(str(cfg.get("quietStart")), LocalTime.of(21, 0));
        LocalTime end = parseTime(str(cfg.get("quietEnd")), LocalTime.of(8, 0));
        if (start.equals(end)) {
            return false;
        }
        if (start.isAfter(end)) {
            return !now.isBefore(start) || now.isBefore(end);
        }
        return !now.isBefore(start) && now.isBefore(end);
    }

    private LocalDateTime nextDeferTime(Long orgId) {
        LocalTime at = parseTime(str(smsConfig(orgId).get("deferTo")), LocalTime.of(8, 30));
        LocalDateTime candidate = LocalDate.now().atTime(at);
        return candidate.isAfter(LocalDateTime.now()) ? candidate : candidate.plusDays(1);
    }

    private LocalDateTime nextRetry(int retryCount) {
        int delay = RETRY_DELAY_SECONDS[Math.min(Math.max(retryCount, 0), RETRY_DELAY_SECONDS.length - 1)];
        return LocalDateTime.now().plusSeconds(delay);
    }

    /** 定时任务：顺延到期的短信 + 失败重试；每分钟跑一次，测试可手动触发 */
    @Scheduled(fixedDelay = 60_000, initialDelay = 45_000)
    public void flushDue() {
        try {
            List<Map<String, Object>> pending = jdbcTemplate.query(
                    "SELECT * FROM msg_send_log WHERE status = 'PENDING' AND scheduled_at IS NOT NULL"
                            + " AND scheduled_at <= ? LIMIT 50", (rs, i) -> rowMap(rs), LocalDateTime.now());
            for (Map<String, Object> row : pending) {
                retryRow(row, true);
            }
            List<Map<String, Object>> failed = jdbcTemplate.query(
                    "SELECT * FROM msg_send_log WHERE status = 'FAILED' AND retry_count < 3"
                            + " AND next_retry_at IS NOT NULL AND next_retry_at <= ? LIMIT 50",
                    (rs, i) -> rowMap(rs), LocalDateTime.now());
            for (Map<String, Object> row : failed) {
                retryRow(row, false);
            }
        } catch (Exception e) {
            log.warn("msg flushDue failed: {}", e.getMessage());
        }
    }

    private void retryRow(Map<String, Object> row, boolean deferred) {
        Long id = longOf(row.get("id"));
        Long orgId = longOf(row.get("org_id"));
        String channel = str(row.get("channel"));
        Map<String, String> vars = parseVars(str(row.get("variables")));
        String content = str(row.get("content"));
        String phone = str(row.get("phone"));
        String openid = str(row.get("openid"));
        String templateCode = str(row.get("template_code"));
        Map<String, Object> sent;
        if (CH_SMS.equals(channel)) {
            sent = sendSms(orgId, phone, templateCode, vars, content);
        } else if (CH_WECHAT.equals(channel)) {
            sent = sendWechat(orgId, openid, templateThirdCode(orgId, templateCode, CH_WECHAT),
                    templateCode, content, templateCode);
        } else {
            jdbcTemplate.update("UPDATE msg_send_log SET status = 'SENT', sent_at = ?, scheduled_at = NULL"
                    + " WHERE id = ?", LocalDateTime.now(), id);
            return;
        }
        boolean ok = Boolean.TRUE.equals(sent.get("ok"));
        if (ok) {
            jdbcTemplate.update("UPDATE msg_send_log SET status = 'SENT', provider_msg_id = ?, sent_at = ?,"
                            + " error_code = NULL, error_msg = NULL, next_retry_at = NULL, scheduled_at = NULL"
                            + " WHERE id = ?", str(sent.get("providerId")), LocalDateTime.now(), id);
            return;
        }
        int retry = intOf(row.get("retry_count"), 0) + 1;
        if (deferred) {
            retry = 0;
        }
        boolean finalFail = retry >= 3;
        jdbcTemplate.update("UPDATE msg_send_log SET status = 'FAILED', error_code = ?, error_msg = ?,"
                        + " retry_count = ?, next_retry_at = ?, scheduled_at = NULL WHERE id = ?",
                str(sent.get("errorCode")), clip(str(sent.get("errorMsg")), 200), retry,
                finalFail ? null : nextRetry(retry), id);
        if (finalFail) {
            createTodo(orgId, "消息发送失败待处理",
                    "模板 " + templateCode + " 经 3 次重试仍失败：" + clip(str(sent.get("errorMsg")), 80));
            evaluateAlerts(orgId);
        }
    }

    // ==================== 日志 / 重发 / 回执 ====================

    public Map<String, Object> logs(Long orgId, String templateCode, String channel, String status,
                                    String from, String to, String keyword, Integer page, Integer size) {
        return logs(orgId, null, templateCode, channel, status, from, to, keyword, page, size);
    }

    /**
     * 发送记录：senderId 不为空时只返回该员工触发的记录（顾问 / 老师的数据范围），
     * 校长、财务、平台管理员传 null 看全机构。
     */
    public Map<String, Object> logs(Long orgId, Long senderId, String templateCode, String channel, String status,
                                    String from, String to, String keyword, Integer page, Integer size) {
        StringBuilder where = new StringBuilder(" WHERE org_id = ?");
        List<Object> args = new ArrayList<>();
        args.add(orgId);
        if (senderId != null) {
            where.append(" AND sender_id = ?");
            args.add(senderId);
        }
        if (notBlank(templateCode)) {
            where.append(" AND template_code = ?");
            args.add(templateCode);
        }
        if (notBlank(channel)) {
            where.append(" AND channel = ?");
            args.add(channel);
        }
        if (notBlank(status)) {
            where.append(" AND status = ?");
            args.add(status);
        }
        if (notBlank(from)) {
            where.append(" AND created_at >= ?");
            args.add(LocalDate.parse(from).atStartOfDay());
        }
        if (notBlank(to)) {
            where.append(" AND created_at < ?");
            args.add(LocalDate.parse(to).plusDays(1).atStartOfDay());
        }
        if (notBlank(keyword)) {
            where.append(" AND (phone LIKE ? OR ref_type LIKE ? OR CAST(ref_id AS VARCHAR) LIKE ?)");
            String like = "%" + keyword.trim() + "%";
            args.add(like);
            args.add(like);
            args.add(like);
        }
        int safeSize = Math.max(1, Math.min(size == null ? 20 : size, 100));
        int safePage = Math.max(1, page == null ? 1 : page);
        Integer total = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM msg_send_log" + where,
                Integer.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(safeSize);
        pageArgs.add((safePage - 1) * safeSize);
        List<Map<String, Object>> items = jdbcTemplate.query(
                "SELECT id, event_id, template_code, channel, receiver_type, receiver_id, phone, status,"
                        + " provider_msg_id, error_code, error_msg, retry_count, scheduled_at, sent_at,"
                        + " delivered_at, read_at, ref_type, ref_id, content, sender_id, created_at FROM msg_send_log"
                        + where + " ORDER BY id DESC LIMIT ? OFFSET ?",
                (rs, i) -> {
                    Map<String, Object> item = rowMap(rs);
                    item.put("templateCode", item.remove("template_code"));
                    item.put("eventId", item.remove("event_id"));
                    item.put("receiverType", item.remove("receiver_type"));
                    item.put("receiverId", item.remove("receiver_id"));
                    item.put("providerMsgId", item.remove("provider_msg_id"));
                    item.put("errorCode", item.remove("error_code"));
                    item.put("errorMsg", item.remove("error_msg"));
                    item.put("retryCount", item.remove("retry_count"));
                    item.put("scheduledAt", item.remove("scheduled_at"));
                    item.put("sentAt", item.remove("sent_at"));
                    item.put("deliveredAt", item.remove("delivered_at"));
                    item.put("readAt", item.remove("read_at"));
                    item.put("refType", item.remove("ref_type"));
                    item.put("refId", item.remove("ref_id"));
                    item.put("senderId", item.remove("sender_id"));
                    item.put("createdAt", item.remove("created_at"));
                    return item;
                }, pageArgs.toArray());
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("items", items);
        result.put("total", total == null ? 0 : total);
        result.put("page", safePage);
        result.put("size", safeSize);
        return result;
    }

    /** 手工重发：新增一条记录，不覆盖原记录 */
    public Map<String, Object> resend(Long orgId, Long logId) {
        List<Map<String, Object>> rows = jdbcTemplate.query(
                "SELECT * FROM msg_send_log WHERE id = ? AND org_id = ?", (rs, i) -> rowMap(rs), logId, orgId);
        if (rows.isEmpty()) {
            throw new BizException(404, "发送记录不存在");
        }
        Map<String, Object> row = rows.get(0);
        SendRequest req = new SendRequest(orgId, str(row.get("template_code")), str(row.get("receiver_type")),
                longOf(row.get("receiver_id")), str(row.get("phone")), str(row.get("openid")),
                str(row.get("ref_type")), longOf(row.get("ref_id")), parseVars(str(row.get("variables"))));
        return send(req, true);
    }

    /** 阿里云短信状态报告回调：只按 provider_msg_id 更新，不改业务数据 */
    public Map<String, Object> smsReceipt(Map<String, Object> body) {
        String providerId = body == null ? null
                : firstNonBlank(str(body.get("bizId")), firstNonBlank(str(body.get("providerMsgId")),
                str(body.get("provider_msg_id"))));
        String status = body == null ? null : str(body.get("status"));
        String errCode = body == null ? null : firstNonBlank(str(body.get("errCode")), str(body.get("code")));
        String errMsg = body == null ? null : firstNonBlank(str(body.get("errMsg")), str(body.get("message")));
        Map<String, Object> result = new LinkedHashMap<>();
        if (!notBlank(providerId)) {
            result.put("updated", 0);
            result.put("reason", "MISSING_BIZ_ID");
            return result;
        }
        boolean delivered = "DELIVERED".equalsIgnoreCase(status) || "1".equals(status)
                || "SEND_SUCCESS".equalsIgnoreCase(status) || "OK".equalsIgnoreCase(status);
        int updated;
        if (delivered) {
            updated = jdbcTemplate.update("UPDATE msg_send_log SET status = 'DELIVERED', delivered_at = ?,"
                            + " error_code = NULL, error_msg = NULL WHERE provider_msg_id = ?"
                            + " AND status IN ('SENT','PENDING')",
                    LocalDateTime.now(), providerId);
        } else {
            updated = jdbcTemplate.update("UPDATE msg_send_log SET status = 'FAILED', error_code = ?,"
                            + " error_msg = ?, next_retry_at = ? WHERE provider_msg_id = ? AND status = 'SENT'",
                    clip(errCode, 64), clip(errMsg, 200), nextRetry(0), providerId);
        }
        result.put("updated", updated);
        result.put("delivered", delivered);
        return result;
    }

    // ==================== 告警 ====================

    public List<Map<String, Object>> alerts(Long orgId) {
        List<Map<String, Object>> alerts = new ArrayList<>();
        List<Map<String, Object>> recent = jdbcTemplate.query(
                "SELECT status FROM msg_send_log WHERE org_id = ? AND status IN ('SENT','DELIVERED','FAILED')"
                        + " ORDER BY id DESC LIMIT 10", (rs, i) -> Map.of("status", rs.getString(1)), orgId);
        if (recent.size() == 10 && recent.stream().allMatch(r -> STATUS_FAILED.equals(r.get("status")))) {
            alerts.add(Map.of("type", "CONSECUTIVE_FAILED", "message",
                    "最近 10 条消息全部发送失败，请检查渠道配置与额度"));
        }
        List<Map<String, Object>> rates = jdbcTemplate.query(
                "SELECT template_code, COUNT(*) AS total, SUM(CASE WHEN status = 'FAILED' THEN 1 ELSE 0 END) AS failed"
                        + " FROM msg_send_log WHERE org_id = ? AND status IN ('SENT','DELIVERED','FAILED')"
                        + " AND created_at >= ? GROUP BY template_code HAVING COUNT(*) >= 5",
                (rs, i) -> {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("templateCode", rs.getString("template_code"));
                    item.put("total", rs.getInt("total"));
                    item.put("failed", rs.getInt("failed"));
                    return item;
                }, orgId, LocalDateTime.now().minusHours(24));
        for (Map<String, Object> rate : rates) {
            int total = intOf(rate.get("total"), 0);
            int failed = intOf(rate.get("failed"), 0);
            if (total > 0 && (double) failed / total > 0.3) {
                alerts.add(Map.of("type", "TEMPLATE_FAIL_RATE", "templateCode", rate.get("templateCode"),
                        "message", "模板 " + rate.get("templateCode") + " 24 小时失败率 "
                                + Math.round(failed * 100.0 / total) + "%（" + failed + "/" + total + "）"));
            }
        }
        return alerts;
    }

    private void evaluateAlerts(Long orgId) {
        try {
            List<Map<String, Object>> alerts = alerts(orgId);
            if (!alerts.isEmpty()) {
                createTodo(orgId, "消息发送异常", String.valueOf(alerts.get(0).get("message")));
            }
        } catch (Exception e) {
            log.warn("msg alert evaluate failed: {}", e.getMessage());
        }
    }

    private void createTodo(Long orgId, String title, String content) {
        createTodo(orgId, title, content, "MSG", 0L);
    }

    private void createTodo(Long orgId, String title, String content, String refType, Long refId) {
        try {
            todoService.createIfAbsent(orgId, null, TODO_TYPE, title, content, refType, refId, null, null);
        } catch (Exception e) {
            log.warn("msg todo create failed: {}", e.getMessage());
        }
    }

    // ==================== 站内信 / 退订 ====================

    public Map<String, Object> inbox(Long orgId, String receiverType, Long receiverId,
                                     Integer page, Integer size) {
        List<Long> ids = new ArrayList<>();
        if (RECEIVER_PARENT.equals(receiverType)) {
            List<Long> visible = scopeService.visibleStudentIds();
            if (visible != null) {
                ids.addAll(visible);
            }
        } else if (receiverId != null) {
            ids.add(receiverId);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        if (ids.isEmpty()) {
            result.put("items", List.of());
            result.put("total", 0);
            result.put("unread", 0);
            return result;
        }
        String placeholders = String.join(",", java.util.Collections.nCopies(ids.size(), "?"));
        List<Object> args = new ArrayList<>();
        args.add(orgId);
        args.add(receiverType);
        args.addAll(ids);
        int safeSize = Math.max(1, Math.min(size == null ? 20 : size, 100));
        int safePage = Math.max(1, page == null ? 1 : page);
        Integer total = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM msg_send_log WHERE org_id = ?"
                + " AND channel = 'INBOX' AND status = 'SENT' AND receiver_type = ? AND receiver_id IN ("
                + placeholders + ")", Integer.class, args.toArray());
        Integer unread = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM msg_send_log WHERE org_id = ?"
                + " AND channel = 'INBOX' AND status = 'SENT' AND read_at IS NULL AND receiver_type = ?"
                + " AND receiver_id IN (" + placeholders + ")", Integer.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(safeSize);
        pageArgs.add((safePage - 1) * safeSize);
        List<Map<String, Object>> items = jdbcTemplate.query("SELECT id, template_code, role_title, content,"
                        + " status, read_at, ref_type, ref_id, created_at FROM (SELECT id, template_code,"
                        + " (SELECT title FROM msg_template t WHERE t.code = msg_send_log.template_code"
                        + " AND t.org_id IN (0, msg_send_log.org_id) ORDER BY t.org_id DESC LIMIT 1) AS role_title,"
                        + " content, status, read_at, ref_type, ref_id, created_at FROM msg_send_log"
                        + " WHERE org_id = ? AND channel = 'INBOX' AND status = 'SENT' AND receiver_type = ?"
                        + " AND receiver_id IN (" + placeholders + ")) x ORDER BY id DESC LIMIT ? OFFSET ?",
                (rs, i) -> {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("id", rs.getLong("id"));
                    item.put("templateCode", rs.getString("template_code"));
                    item.put("title", rs.getString("role_title"));
                    item.put("content", rs.getString("content"));
                    item.put("read", rs.getObject("read_at") != null);
                    item.put("refType", rs.getString("ref_type"));
                    item.put("refId", rs.getLong("ref_id"));
                    item.put("createdAt", rs.getObject("created_at"));
                    return item;
                }, pageArgs.toArray());
        result.put("items", items);
        result.put("total", total == null ? 0 : total);
        result.put("unread", unread == null ? 0 : unread);
        result.put("page", safePage);
        result.put("size", safeSize);
        return result;
    }

    public void markRead(Long orgId, Long receiverTypeStaffId, Long logId) {
        jdbcTemplate.update("UPDATE msg_send_log SET read_at = ? WHERE id = ? AND org_id = ?"
                + " AND channel = 'INBOX' AND read_at IS NULL", LocalDateTime.now(), logId, orgId);
    }

    /** 员工站内信未读数：与「我的通知」列表同一口径（INBOX + SENT + read_at IS NULL） */
    public long unreadStaff(Long orgId, Long staffId) {
        if (orgId == null || staffId == null) {
            return 0;
        }
        Integer unread = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM msg_send_log WHERE org_id = ?"
                + " AND channel = 'INBOX' AND status = 'SENT' AND read_at IS NULL"
                + " AND receiver_type = ? AND receiver_id = ?", Integer.class, orgId, RECEIVER_STAFF, staffId);
        return unread == null ? 0 : unread;
    }

    public Map<String, Object> parentSetting(Long orgId, Long studentId) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("visible", anyChannelReady(orgId));
        result.put("marketingEnabled", !optedOut(orgId, RECEIVER_PARENT, studentId));
        result.put("transactionalLocked", true);
        result.put("tip", "报名、退费、合同等交易类通知不可关闭");
        return result;
    }

    public Map<String, Object> saveParentSetting(Long orgId, Long studentId, boolean marketingEnabled) {
        Integer exists = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM msg_optout WHERE org_id = ?"
                + " AND receiver_type = ? AND receiver_id = ?", Integer.class, orgId, RECEIVER_PARENT, studentId);
        if (exists != null && exists > 0) {
            jdbcTemplate.update("UPDATE msg_optout SET marketing_enabled = ?, updated_at = ? WHERE org_id = ?"
                    + " AND receiver_type = ? AND receiver_id = ?", marketingEnabled ? 1 : 0,
                    LocalDateTime.now(), orgId, RECEIVER_PARENT, studentId);
        } else {
            jdbcTemplate.update("INSERT INTO msg_optout(org_id, receiver_type, receiver_id, marketing_enabled,"
                    + " updated_at) VALUES (?, ?, ?, ?, ?)", orgId, RECEIVER_PARENT, studentId,
                    marketingEnabled ? 1 : 0, LocalDateTime.now());
        }
        return parentSetting(orgId, studentId);
    }

    private boolean optedOut(Long orgId, String receiverType, Long receiverId) {
        if (receiverId == null) {
            return false;
        }
        List<Integer> rows = jdbcTemplate.query("SELECT marketing_enabled FROM msg_optout WHERE org_id = ?"
                + " AND receiver_type = ? AND receiver_id = ?", (rs, i) -> rs.getInt(1),
                orgId, receiverType, receiverId);
        return !rows.isEmpty() && rows.get(0) == 0;
    }

    // ==================== 内部工具 ====================

    private Long insertLog(String eventId, SendRequest req, String channel, String phone, String openid,
                           String content, String status, String providerId, String errorCode,
                           String errorMsg, Map<String, Object> extra) {
        Map<String, Object> vars = new LinkedHashMap<>();
        if (req.variables() != null) {
            vars.putAll(req.variables());
        }
        String variablesJson;
        try {
            variablesJson = objectMapper.writeValueAsString(vars);
        } catch (Exception e) {
            variablesJson = "{}";
        }
        LocalDateTime now = LocalDateTime.now();
        // 触发人：员工手动发送时记录本人，定时任务 / 回调没有登录态记为 null（系统触发）
        Long senderId = UserContext.current() == null ? null : UserContext.current().id();
        jdbcTemplate.update("INSERT INTO msg_send_log(org_id, event_id, template_code, channel, receiver_type,"
                        + " receiver_id, phone, openid, ref_type, ref_id, variables, content, status, provider_msg_id,"
                        + " error_code, error_msg, retry_count, next_retry_at, scheduled_at, sent_at, sender_id,"
                        + " created_at)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?, ?, ?, ?)",
                req.orgId(), eventId, req.templateCode(), channel, req.receiverType(), req.receiverId(),
                maskPhone(phone), openid, req.refType(), req.refId(), variablesJson, content, status, providerId,
                errorCode, clip(errorMsg, 200),
                extra == null ? null : extra.get("nextRetryAt"),
                extra == null ? null : extra.get("scheduledAt"),
                STATUS_SENT.equals(status) ? now : null, senderId, now);
        Long id = jdbcTemplate.queryForObject("SELECT MAX(id) FROM msg_send_log WHERE event_id = ?",
                Long.class, eventId);
        if (STATUS_FAILED.equals(status)) {
            try {
                evaluateAlerts(req.orgId());
            } catch (Exception ignored) {
                // 告警计算失败不影响发送结果
            }
        }
        return id;
    }

    private Map<String, Object> rowMap(java.sql.ResultSet rs) throws java.sql.SQLException {
        Map<String, Object> row = new LinkedHashMap<>();
        java.sql.ResultSetMetaData meta = rs.getMetaData();
        for (int i = 1; i <= meta.getColumnCount(); i++) {
            row.put(meta.getColumnLabel(i).toLowerCase(), rs.getObject(i));
        }
        return row;
    }

    private Map<String, String> parseVars(String json) {
        Map<String, String> vars = new LinkedHashMap<>();
        if (json == null || json.isBlank()) {
            return vars;
        }
        try {
            JsonNode node = objectMapper.readTree(json);
            node.fields().forEachRemaining(e -> vars.put(e.getKey(), e.getValue().asText("")));
        } catch (Exception ignored) {
            // 变量损坏时按空处理
        }
        return vars;
    }

    private String render(String template, Map<String, String> vars) {
        String text = template == null ? "" : template;
        for (Map.Entry<String, String> e : vars.entrySet()) {
            text = text.replace("{{" + e.getKey() + "}}", e.getValue() == null ? "" : e.getValue());
        }
        return text.replaceAll("\\{\\{[^}]+}}", "");
    }

    private static List<String> chain(String channels) {
        List<String> list = new ArrayList<>();
        String text = channels == null || channels.isBlank() ? "INBOX" : channels;
        for (String item : text.split(",")) {
            String channel = item.trim().toUpperCase();
            if (!channel.isEmpty() && !list.contains(channel)) {
                list.add(channel);
            }
        }
        if (!list.contains(CH_INBOX)) {
            list.add(CH_INBOX);
        }
        return list;
    }

    public static String maskPhone(String phone) {
        if (phone == null || phone.length() < 7) {
            return phone;
        }
        return phone.substring(0, 3) + "****" + phone.substring(phone.length() - 4);
    }

    private String mask(String value) {
        return value.length() <= 4 ? "****" : "****" + tail(value);
    }

    private static String tail(String value) {
        return value == null || value.length() <= 4 ? "" : value.substring(value.length() - 4);
    }

    private Map<String, Object> mapOf(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> result = new LinkedHashMap<>();
            map.forEach((k, v) -> result.put(String.valueOf(k), v));
            return result;
        }
        return null;
    }

    private byte[] masterKey() {
        String secret = environment.getProperty("APP_SECRET_KEY");
        if (secret == null || secret.isBlank()) {
            secret = DEV_MASTER_KEY;
        }
        return digest(secret);
    }

    private static byte[] digest(String secret) {
        try {
            return java.security.MessageDigest.getInstance("SHA-256")
                    .digest(secret.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            return new byte[32];
        }
    }

    private String encrypt(Long orgId, String plain) {
        try {
            byte[] iv = new byte[12];
            new SecureRandom().nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(masterKey(), "AES"), new GCMParameterSpec(128, iv));
            byte[] encrypted = cipher.doFinal(plain.getBytes(StandardCharsets.UTF_8));
            byte[] all = new byte[iv.length + encrypted.length];
            System.arraycopy(iv, 0, all, 0, iv.length);
            System.arraycopy(encrypted, 0, all, iv.length, encrypted.length);
            return CIPHER_PREFIX + Base64.getEncoder().encodeToString(all);
        } catch (Exception e) {
            throw new BizException(500, "消息密钥加密失败");
        }
    }

    private String decrypt(Long orgId, String value) {
        if (value == null || !value.startsWith(CIPHER_PREFIX)) {
            return value;
        }
        try {
            byte[] all = Base64.getDecoder().decode(value.substring(CIPHER_PREFIX.length()));
            byte[] iv = java.util.Arrays.copyOfRange(all, 0, 12);
            byte[] data = java.util.Arrays.copyOfRange(all, 12, all.length);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(masterKey(), "AES"), new GCMParameterSpec(128, iv));
            return new String(cipher.doFinal(data), StandardCharsets.UTF_8);
        } catch (Exception e) {
            log.warn("msg secret decrypt failed org={}: {}", orgId, e.getMessage());
            return null;
        }
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    private static boolean bool(Object value) {
        if (value instanceof Boolean b) {
            return b;
        }
        if (value instanceof Number n) {
            return n.intValue() == 1;
        }
        String text = value == null ? "" : String.valueOf(value).trim();
        return "1".equals(text) || "true".equalsIgnoreCase(text) || "on".equalsIgnoreCase(text);
    }

    private static int intOf(Object value, int fallback) {
        if (value instanceof Number n) {
            return n.intValue();
        }
        try {
            return value == null ? fallback : Integer.parseInt(String.valueOf(value).trim());
        } catch (Exception e) {
            return fallback;
        }
    }

    private static Long longOf(Object value) {
        if (value instanceof Number n) {
            return n.longValue();
        }
        try {
            return value == null ? null : Long.valueOf(String.valueOf(value).trim());
        } catch (Exception e) {
            return null;
        }
    }

    private static String str(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static String clip(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    private static String defaultIfBlank(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    private static String firstNonBlank(String a, String b) {
        return a != null && !a.isBlank() ? a : (b != null && !b.isBlank() ? b : null);
    }

    private static LocalTime parseTime(String text, LocalTime fallback) {
        try {
            return LocalTime.parse(text);
        } catch (Exception e) {
            return fallback;
        }
    }
}
