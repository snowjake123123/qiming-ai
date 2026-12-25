package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qiming.ai.ai.AiService;
import com.qiming.ai.common.RenewalRisk;
import com.qiming.ai.entity.Lead;
import com.qiming.ai.entity.Renewal;
import com.qiming.ai.entity.Student;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.entity.WecomAiBotConfig;
import com.qiming.ai.entity.WecomAiBotMessage;
import com.qiming.ai.entity.WecomAiBotPushLog;
import com.qiming.ai.entity.WecomConversation;
import com.qiming.ai.entity.WecomQualityCheck;
import com.qiming.ai.mapper.LeadMapper;
import com.qiming.ai.mapper.RenewalMapper;
import com.qiming.ai.mapper.StudentMapper;
import com.qiming.ai.mapper.SysUserMapper;
import com.qiming.ai.mapper.WecomAiBotConfigMapper;
import com.qiming.ai.mapper.WecomAiBotMessageMapper;
import com.qiming.ai.mapper.WecomAiBotPushLogMapper;
import com.qiming.ai.mapper.WecomConversationMapper;
import com.qiming.ai.mapper.WecomQualityCheckMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 企微 AI 助理主动推送：校长早报、每日待跟进提醒、异常提醒。
 * 企微限制：只能向最近与机器人有过会话的员工主动推送，失败时降级为站内待办。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WecomAiBotPushJob {

    private static final DateTimeFormatter DT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final WecomAiBotConfigMapper configMapper;
    private final SysUserMapper userMapper;
    private final WecomAiBotPushLogMapper pushLogMapper;
    private final WecomAiBotMessageMapper messageMapper;
    private final LeadMapper leadMapper;
    private final StudentMapper studentMapper;
    private final RenewalMapper renewalMapper;
    private final WecomConversationMapper conversationMapper;
    private final WecomQualityCheckMapper qualityCheckMapper;
    private final WecomAiBotService botService;
    private final WecomAiBotGatewayClient gatewayClient;
    private final AiService aiService;
    private final TodoService todoService;
    private final ObjectMapper objectMapper;

    @Value("${qiming.public-base-url:https://www.doudouteng.com/qiming}")
    private String publicBaseUrl;

    @Scheduled(cron = "0 * * * * ?")
    public void run() {
        try {
            List<WecomAiBotConfig> configs = configMapper.selectList(new LambdaQueryWrapper<WecomAiBotConfig>()
                    .eq(WecomAiBotConfig::getEnabled, 1));
            if (configs.isEmpty()) {
                return;
            }
            LocalDateTime now = LocalDateTime.now();
            String hm = String.format("%02d:%02d", now.getHour(), now.getMinute());
            String today = now.toLocalDate().toString();
            boolean weekend = now.getDayOfWeek() == DayOfWeek.SATURDAY || now.getDayOfWeek() == DayOfWeek.SUNDAY;
            for (WecomAiBotConfig config : configs) {
                if (config.getBotId() == null || config.getBotId().isBlank()) {
                    continue;
                }
                Map<String, Object> pushConfig = botService.parsePushConfig(config.getPushConfigJson());
                try {
                    Map<String, Object> morning = mapOf(pushConfig.get("morningBrief"));
                    if (bool(morning.get("enabled")) && hm.equals(String.valueOf(morning.getOrDefault("time", "08:30")))
                            && (!weekend || bool(morning.get("weekend")))) {
                        pushMorningBrief(config, rolesOf(morning, List.of("BOSS")), today);
                    }
                    Map<String, Object> followup = mapOf(pushConfig.get("dailyFollowup"));
                    if (bool(followup.get("enabled")) && hm.equals(String.valueOf(followup.getOrDefault("time", "09:00")))
                            && (!weekend || bool(followup.get("weekend")))) {
                        pushDailyFollowup(config, rolesOf(followup, List.of("SALES", "TEACHER")), today);
                    }
                    Map<String, Object> alerts = mapOf(pushConfig.get("alerts"));
                    // 异常提醒每小时第 5 分钟巡检一次，同一用户同类提醒每天最多 1 次
                    if (bool(alerts.get("enabled")) && now.getMinute() == 5) {
                        pushAlerts(config, alerts, today);
                    }
                } catch (Exception e) {
                    log.warn("bot push orgId={} failed: {}", config.getOrgId(), e.getMessage());
                }
            }
        } catch (Exception e) {
            log.warn("bot push job failed: {}", e.getMessage());
        }
    }

    private void pushMorningBrief(WecomAiBotConfig config, List<String> roles, String today) {
        for (SysUser user : targets(config.getOrgId(), roles)) {
            if (alreadyPushed(config.getOrgId(), user.getId(), "MORNING_BRIEF", today)) {
                continue;
            }
            String content;
            try {
                Map<String, Object> brief = botService.runAs(config.getOrgId(), user,
                        botService.effectiveCampusId(config, user), aiService::morningBrief);
                content = renderBrief(brief);
            } catch (Exception e) {
                log.debug("morning brief generate failed: {}", e.getMessage());
                content = "**今日经营早报**（" + today + "）\n今日早报生成失败，请到 PC 端工作台查看经营数据。\n入口："
                        + trimSlash(publicBaseUrl) + "/pc/dashboard";
            }
            sendToUser(config, user, "MORNING_BRIEF", today, "今日经营早报", content);
        }
    }

    private String renderBrief(Map<String, Object> brief) {
        StringBuilder sb = new StringBuilder();
        sb.append("**今日经营早报**（").append(LocalDate.now()).append("）\n");
        if (brief != null) {
            Object headline = brief.get("headline");
            if (headline != null) {
                sb.append(headline).append("\n");
            }
            Object highlights = brief.get("highlights");
            if (highlights instanceof List<?> list) {
                for (Object item : list) {
                    sb.append("· ").append(item).append("\n");
                }
            }
            Object suggestions = brief.get("suggestions");
            if (suggestions instanceof List<?> list && !list.isEmpty()) {
                sb.append("**建议**：\n");
                for (Object item : list) {
                    sb.append("· ").append(item).append("\n");
                }
            }
        }
        sb.append("详情请到 PC 端工作台查看：").append(trimSlash(publicBaseUrl)).append("/pc/dashboard");
        return sb.toString();
    }

    private void pushDailyFollowup(WecomAiBotConfig config, List<String> roles, String today) {
        for (SysUser user : targets(config.getOrgId(), roles)) {
            if (alreadyPushed(config.getOrgId(), user.getId(), "DAILY_FOLLOWUP", today)) {
                continue;
            }
            String content = botService.runAs(config.getOrgId(), user, botService.effectiveCampusId(config, user), () -> {
                LocalDate todayDate = LocalDate.now();
                LambdaQueryWrapper<Lead> base = new LambdaQueryWrapper<Lead>()
                        .eq(Lead::getOrgId, config.getOrgId()).eq(Lead::getDeleted, 0)
                        .eq(Lead::getOwnerId, user.getId());
                long dueToday = countLeads(base, "dueToday");
                long overdue = countLeads(base, "overdue");
                long firstResponse = countLeads(base, "firstResponse");
                long todos = todoService.pendingCount();
                StringBuilder sb = new StringBuilder();
                sb.append("**今日跟进提醒**（").append(todayDate).append("）\n");
                if ("TEACHER".equals(user.getRole())) {
                    sb.append("· 待办中心还有 ").append(todos).append(" 条待处理事项\n");
                } else {
                    sb.append("· 今日待跟进 ").append(dueToday).append(" 条，已逾期 ").append(overdue)
                            .append(" 条，待首响 ").append(firstResponse).append(" 条\n");
                    sb.append("· 待办中心还有 ").append(todos).append(" 条待处理事项\n");
                }
                sb.append("回复「我今天有哪些要跟进的？」可查看明细。");
                return sb.toString();
            });
            sendToUser(config, user, "DAILY_FOLLOWUP", today, "今日跟进提醒", content);
        }
    }

    private void pushAlerts(WecomAiBotConfig config, Map<String, Object> alerts, String today) {
        Long orgId = config.getOrgId();
        List<String> lines = new ArrayList<>();
        if (bool(alerts.get("highRiskRenewal"))) {
            List<Student> students = studentMapper.selectList(new LambdaQueryWrapper<Student>()
                    .eq(Student::getOrgId, orgId));
            Map<Long, Student> studentMap = students.stream()
                    .collect(Collectors.toMap(Student::getId, Function.identity(), (a, b) -> a));
            List<Renewal> renewals = renewalMapper.selectList(new LambdaQueryWrapper<Renewal>()
                    .eq(Renewal::getOrgId, orgId).notIn(Renewal::getStatus, List.of("DONE", "IGNORED")));
            long high = renewals.stream().filter(r -> studentMap.containsKey(r.getStudentId())
                    && RenewalRisk.isHigh(r, studentMap.get(r.getStudentId()))).count();
            if (high > 0) {
                lines.add("· 续费高风险学员 " + high + " 人，请及时安排续费沟通");
            }
        }
        if (bool(alerts.get("qualityD"))) {
            long dCount = nvl(qualityCheckMapper.selectCount(new LambdaQueryWrapper<WecomQualityCheck>()
                    .eq(WecomQualityCheck::getOrgId, orgId).eq(WecomQualityCheck::getGrade, "D")
                    .ge(WecomQualityCheck::getCheckedAt, LocalDate.now().atStartOfDay())));
            if (dCount > 0) {
                lines.add("· 今日新增 D 级质检 " + dCount + " 条，请查看并跟进整改");
            }
        }
        if (bool(alerts.get("wecomUnclaimed"))) {
            int minutes = 30;
            Object value = alerts.get("unclaimedMinutes");
            if (value instanceof Number n) {
                minutes = Math.max(5, n.intValue());
            }
            LocalDateTime threshold = LocalDateTime.now().minusMinutes(minutes);
            List<WecomConversation> queued = conversationMapper.selectList(new LambdaQueryWrapper<WecomConversation>()
                    .eq(WecomConversation::getOrgId, orgId)
                    .eq(WecomConversation::getHandoffStatus, "QUEUED"));
            long stale = queued.stream().filter(c -> c.getHandoffAt() != null && c.getHandoffAt().isBefore(threshold)
                    && c.getClaimedAt() == null).count();
            if (stale > 0) {
                lines.add("· 企微客服有 " + stale + " 个待认领会话超过 " + minutes + " 分钟未认领");
            }
        }
        if (lines.isEmpty()) {
            return;
        }
        StringBuilder sb = new StringBuilder();
        sb.append("**经营异常提醒**（").append(today).append("）\n");
        lines.forEach(line -> sb.append(line).append("\n"));
        sb.append("回复对应问题或到 PC 端查看详情。");
        String content = sb.toString();
        for (SysUser user : targets(orgId, List.of("BOSS"))) {
            if (alreadyPushed(orgId, user.getId(), "ALERT", today)) {
                continue;
            }
            sendToUser(config, user, "ALERT", today, "经营异常提醒", content);
        }
    }

    private void sendToUser(WecomAiBotConfig config, SysUser user, String pushType, String date,
                            String title, String content) {
        Long orgId = config.getOrgId();
        if (user.getWecomUserId() == null || user.getWecomUserId().isBlank()) {
            fallbackTodo(config, user, title, content);
            logPush(orgId, user.getId(), pushType, date, "FALLBACK", "员工未绑定企微账号");
            return;
        }
        Map<String, Object> result = gatewayClient.send(orgId, user.getWecomUserId(), "single", content);
        boolean ok = Boolean.TRUE.equals(result.get("ok"));
        String error = null;
        if (ok) {
            error = parseGatewayError(String.valueOf(result.getOrDefault("body", "")));
            if (error != null) {
                ok = false;
            }
        } else {
            error = String.valueOf(result.getOrDefault("message", "网关不可用"));
        }
        logPush(orgId, user.getId(), pushType, date, ok ? "SUCCESS" : "FAILED", error);
        savePushMessage(orgId, user, pushType, content, ok ? "SUCCESS" : "FAILED", error);
        if (!ok) {
            log.warn("bot push failed orgId={} userId={} type={} error={}", orgId, user.getId(), pushType, error);
            fallbackTodo(config, user, title, content + "\n（企微推送失败，已转为待办：" + error + "）");
        }
    }

    private String parseGatewayError(String body) {
        if (body == null || body.isBlank()) {
            return null;
        }
        try {
            JsonNode node = objectMapper.readTree(body);
            if (node.has("errcode") && node.path("errcode").asInt(0) != 0) {
                return "errcode=" + node.path("errcode").asInt() + " " + node.path("errmsg").asText("");
            }
            if (node.has("ok") && !node.path("ok").asBoolean(true)) {
                return node.path("message").asText("发送失败");
            }
            return null;
        } catch (Exception e) {
            return null;
        }
    }

    private void fallbackTodo(WecomAiBotConfig config, SysUser user, String title, String content) {
        try {
            botService.runAs(config.getOrgId(), user, botService.effectiveCampusId(config, user), () -> {
                todoService.create(config.getOrgId(), user.getCampusId(), "MANUAL", "AI 助理：" + title,
                        content, "BOT_PUSH", null, user.getId(), LocalDateTime.now().plusHours(2));
                return null;
            });
        } catch (Exception e) {
            log.debug("bot push fallback todo failed: {}", e.getMessage());
        }
    }

    private void savePushMessage(Long orgId, SysUser user, String pushType, String content, String status, String error) {
        try {
            WecomAiBotMessage message = new WecomAiBotMessage();
            message.setOrgId(orgId);
            message.setUserId(user.getId());
            message.setWecomUserid(user.getWecomUserId());
            message.setChatType("single");
            message.setMsgId("push:" + pushType.toLowerCase() + ":" + UUID.randomUUID().toString().replace("-", "").substring(0, 12));
            message.setDirection("OUT");
            message.setMsgType("push");
            message.setContent(content.length() > 4000 ? content.substring(0, 4000) : content);
            message.setAiSource("TEMPLATE");
            message.setPromptTokens(0);
            message.setCompletionTokens(0);
            message.setCredits(BigDecimal.ZERO);
            message.setLatencyMs(0);
            message.setStatus(status);
            message.setError(error == null ? null : (error.length() > 300 ? error.substring(0, 300) : error));
            message.setCreatedAt(LocalDateTime.now());
            messageMapper.insert(message);
        } catch (Exception e) {
            log.debug("save push message skipped: {}", e.getMessage());
        }
    }

    private boolean alreadyPushed(Long orgId, Long userId, String pushType, String date) {
        Long count = pushLogMapper.selectCount(new LambdaQueryWrapper<WecomAiBotPushLog>()
                .eq(WecomAiBotPushLog::getOrgId, orgId).eq(WecomAiBotPushLog::getUserId, userId)
                .eq(WecomAiBotPushLog::getPushType, pushType).eq(WecomAiBotPushLog::getPushDate, date));
        return count != null && count > 0;
    }

    private void logPush(Long orgId, Long userId, String pushType, String date, String status, String error) {
        try {
            WecomAiBotPushLog row = new WecomAiBotPushLog();
            row.setOrgId(orgId);
            row.setUserId(userId);
            row.setPushType(pushType);
            row.setPushDate(date);
            row.setStatus(status);
            row.setError(error == null ? null : (error.length() > 300 ? error.substring(0, 300) : error));
            row.setCreatedAt(LocalDateTime.now());
            pushLogMapper.insert(row);
        } catch (Exception e) {
            // 唯一键冲突：同一用户同类推送当天已记录
            log.debug("push log skipped: {}", e.getMessage());
        }
    }

    private List<SysUser> targets(Long orgId, List<String> roles) {
        LambdaQueryWrapper<SysUser> query = new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getOrgId, orgId)
                .eq(SysUser::getStatus, "ACTIVE")
                .ne(SysUser::getRole, "PARENT");
        if (roles != null && !roles.isEmpty()) {
            query.in(SysUser::getRole, roles);
        }
        return userMapper.selectList(query);
    }

    private long countLeads(LambdaQueryWrapper<Lead> query, String kind) {
        LocalDate today = LocalDate.now();
        if ("dueToday".equals(kind)) {
            query.eq(Lead::getNextFollowDate, today).notIn(Lead::getStage, List.of("SIGNED", "LOST"))
                    .and(w -> w.ne(Lead::getStage, "NEW").or().isNotNull(Lead::getLastFollowAt));
        } else if ("overdue".equals(kind)) {
            query.lt(Lead::getNextFollowDate, today).notIn(Lead::getStage, List.of("SIGNED", "LOST"))
                    .and(w -> w.ne(Lead::getStage, "NEW").or().isNotNull(Lead::getLastFollowAt));
        } else if ("firstResponse".equals(kind)) {
            query.eq(Lead::getStage, "NEW").isNull(Lead::getLastFollowAt);
        }
        Long count = leadMapper.selectCount(query);
        return count == null ? 0L : count;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> mapOf(Object value) {
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> result = new LinkedHashMap<>();
            map.forEach((k, v) -> result.put(String.valueOf(k), v));
            return result;
        }
        return new LinkedHashMap<>();
    }

    private List<String> rolesOf(Map<String, Object> map, List<String> defaults) {
        Object roles = map.get("roles");
        if (roles instanceof List<?> list) {
            List<String> result = list.stream().map(String::valueOf).filter(s -> !s.isBlank()).toList();
            if (!result.isEmpty()) {
                return result;
            }
        }
        return defaults;
    }

    private boolean bool(Object value) {
        if (value instanceof Boolean b) {
            return b;
        }
        return value != null && ("true".equalsIgnoreCase(String.valueOf(value)) || "1".equals(String.valueOf(value)));
    }

    private long nvl(Long value) {
        return value == null ? 0L : value;
    }

    private String trimSlash(String url) {
        return url != null && url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }
}
