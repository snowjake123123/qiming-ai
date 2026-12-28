package com.qiming.ai.auth;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.common.LoginUser;
import com.qiming.ai.entity.LoginLog;
import com.qiming.ai.entity.Org;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.mapper.LoginLogMapper;
import com.qiming.ai.mapper.OrgMapper;
import com.qiming.ai.mapper.StudentMapper;
import com.qiming.ai.mapper.SysUserMapper;
import com.qiming.ai.service.ActionPermissionService;
import com.qiming.ai.service.PermissionService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 登录结果组装、令牌签发与登录日志：密码登录与 OAuth 登录共用同一套返回结构
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LoginViewService {

    private final OrgMapper orgMapper;
    private final StudentMapper studentMapper;
    private final SysUserMapper userMapper;
    private final JwtUtil jwtUtil;
    private final ActionPermissionService actionPermissionService;
    private final PermissionService permissionService;
    private final LoginLogMapper loginLogMapper;

    private static final int ALERT_USER_THRESHOLD = 5;
    private static final int ALERT_IP_THRESHOLD = 10;
    private static final long ALERT_WINDOW_MINUTES = 10;
    private static final long ALERT_COOLDOWN_MILLIS = 10 * 60_000L;
    private final Map<String, Long> alertCooldown = new ConcurrentHashMap<>();

    public Map<String, Object> userView(SysUser user, Long orgId) {
        Org org = orgMapper.selectById(orgId);
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", user.getId());
        view.put("name", user.getName());
        view.put("username", user.getUsername());
        view.put("role", user.getRole());
        view.put("roleLabel", permissionService.labelFor(orgId, user.getRole()));
        view.put("menus", permissionService.menusFor(orgId, user.getRole()));
        view.put("title", user.getTitle());
        view.put("phone", user.getPhone());
        view.put("orgId", orgId);
        view.put("ownOrgId", user.getOrgId());
        view.put("orgName", org == null ? "" : org.getName());
        view.put("platformAdmin", "PLATFORM_ADMIN".equals(user.getRole()));
        view.put("studentId", user.getStudentId());
        view.put("campusId", user.getCampusId());
        view.put("actions", actionPermissionService.actionsFor(orgId, user.getRole()));
        if (user.getStudentId() != null) {
            var student = studentMapper.selectById(user.getStudentId());
            view.put("studentName", student == null ? "" : student.getName());
        }
        return view;
    }

    public String issueToken(SysUser user) {
        int version = user.getTokenVersion() == null ? 0 : user.getTokenVersion();
        LoginUser loginUser = new LoginUser(user.getId(), user.getOrgId(), user.getName(), user.getRole());
        return jwtUtil.generate(loginUser, version);
    }

    public Map<String, Object> loginResult(SysUser user) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("token", issueToken(user));
        result.put("user", userView(user, user.getOrgId()));
        return result;
    }

    /** 递增令牌版本，使该用户此前签发的 JWT 全部失效 */
    public void bumpTokenVersion(SysUser user) {
        if (user == null || user.getId() == null) {
            return;
        }
        int next = (user.getTokenVersion() == null ? 0 : user.getTokenVersion()) + 1;
        SysUser patch = new SysUser();
        patch.setId(user.getId());
        patch.setTokenVersion(next);
        userMapper.updateById(patch);
        user.setTokenVersion(next);
    }

    public void logLogin(Long orgId, Long userId, String username, String provider,
                         boolean success, String message, HttpServletRequest request) {
        try {
            // 未知账号失败时没有机构上下文，归入默认机构便于管理员在登录日志里看到
            Long effectiveOrgId = orgId != null ? orgId : defaultOrgId();
            LoginLog record = new LoginLog();
            record.setOrgId(effectiveOrgId);
            record.setUserId(userId);
            record.setUsername(clip(username, 64));
            record.setProvider(provider == null ? "PASSWORD" : provider);
            record.setSuccess(success ? 1 : 0);
            record.setMessage(clip(message, 300));
            record.setIp(clip(clientIp(request), 64));
            record.setUserAgent(clip(request == null ? "" : request.getHeader("User-Agent"), 300));
            record.setCreatedAt(LocalDateTime.now());
            loginLogMapper.insert(record);
            if (!success) {
                maybeAlert(effectiveOrgId, username, message, request);
            }
        } catch (Exception e) {
            log.warn("write login log failed: {}", e.getMessage());
        }
    }

    private Long defaultOrgId() {
        try {
            Org first = orgMapper.selectOne(new LambdaQueryWrapper<Org>()
                    .orderByAsc(Org::getId).last("limit 1"));
            return first == null ? null : first.getId();
        } catch (Exception e) {
            return null;
        }
    }

    /** 连续登录失败告警：账号 10 分钟内失败 ≥5 次或 IP 失败 ≥10 次，写入系统告警日志（10 分钟冷却） */
    private void maybeAlert(Long orgId, String username, String message, HttpServletRequest request) {
        try {
            LocalDateTime since = LocalDateTime.now().minusMinutes(ALERT_WINDOW_MINUTES);
            String ip = clientIp(request);
            String subject = "";
            boolean alert = false;
            if (username != null && !username.isBlank()) {
                Long count = loginLogMapper.selectCount(new LambdaQueryWrapper<LoginLog>()
                        .eq(LoginLog::getSuccess, 0)
                        .ne(LoginLog::getProvider, "ALERT")
                        .ge(LoginLog::getCreatedAt, since)
                        .eq(LoginLog::getUsername, username));
                if (count != null && count >= ALERT_USER_THRESHOLD) {
                    alert = true;
                    subject = "账号 " + username;
                }
            }
            if (!alert && ip != null && !ip.isBlank()) {
                Long count = loginLogMapper.selectCount(new LambdaQueryWrapper<LoginLog>()
                        .eq(LoginLog::getSuccess, 0)
                        .ne(LoginLog::getProvider, "ALERT")
                        .ge(LoginLog::getCreatedAt, since)
                        .eq(LoginLog::getIp, ip));
                if (count != null && count >= ALERT_IP_THRESHOLD) {
                    alert = true;
                    subject = "IP " + ip;
                }
            }
            if (!alert) {
                return;
            }
            String key = (orgId == null ? "" : orgId) + "|" + subject;
            long now = System.currentTimeMillis();
            Long last = alertCooldown.get(key);
            if (last != null && now - last < ALERT_COOLDOWN_MILLIS) {
                return;
            }
            alertCooldown.put(key, now);
            LoginLog record = new LoginLog();
            record.setOrgId(orgId);
            record.setUsername("系统告警");
            record.setProvider("ALERT");
            record.setSuccess(0);
            record.setMessage(clip("连续登录失败告警：" + subject + " 近 10 分钟多次登录失败，最近一次："
                    + (message == null ? "" : message), 300));
            record.setIp(ip);
            record.setUserAgent(clip(request == null ? "" : request.getHeader("User-Agent"), 300));
            record.setCreatedAt(LocalDateTime.now());
            loginLogMapper.insert(record);
            log.warn("login alert org={} subject={} lastMessage={}", orgId, subject, message);
        } catch (Exception e) {
            log.warn("login alert check failed: {}", e.getMessage());
        }
    }

    public Map<String, Object> loginLogs(Long orgId, int limit) {
        int size = Math.max(1, Math.min(limit, 200));
        List<LoginLog> logs = loginLogMapper.selectList(new LambdaQueryWrapper<LoginLog>()
                .eq(orgId != null, LoginLog::getOrgId, orgId)
                .orderByDesc(LoginLog::getId)
                .last("limit " + size));
        List<Map<String, Object>> items = new ArrayList<>();
        for (LoginLog item : logs) {
            items.add(loginLogView(item));
        }
        LocalDateTime todayStart = LocalDate.now().atStartOfDay();
        Long todayTotal = loginLogMapper.selectCount(new LambdaQueryWrapper<LoginLog>()
                .eq(orgId != null, LoginLog::getOrgId, orgId)
                .ne(LoginLog::getProvider, "ALERT")
                .ge(LoginLog::getCreatedAt, todayStart));
        Long todayFailed = loginLogMapper.selectCount(new LambdaQueryWrapper<LoginLog>()
                .eq(orgId != null, LoginLog::getOrgId, orgId)
                .ne(LoginLog::getProvider, "ALERT")
                .eq(LoginLog::getSuccess, 0)
                .ge(LoginLog::getCreatedAt, todayStart));
        Long alertCount = loginLogMapper.selectCount(new LambdaQueryWrapper<LoginLog>()
                .eq(orgId != null, LoginLog::getOrgId, orgId)
                .eq(LoginLog::getProvider, "ALERT")
                .ge(LoginLog::getCreatedAt, todayStart));
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("todayTotal", todayTotal == null ? 0 : todayTotal);
        summary.put("todayFailed", todayFailed == null ? 0 : todayFailed);
        summary.put("alertCount", alertCount == null ? 0 : alertCount);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("items", items);
        result.put("summary", summary);
        return result;
    }

    public String loginLogsCsv(Long orgId, int limit) {
        int size = Math.max(1, Math.min(limit, 2000));
        List<LoginLog> logs = loginLogMapper.selectList(new LambdaQueryWrapper<LoginLog>()
                .eq(orgId != null, LoginLog::getOrgId, orgId)
                .orderByDesc(LoginLog::getId)
                .last("limit " + size));
        DateTimeFormatter fmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
        StringBuilder sb = new StringBuilder();
        sb.append("时间,账号,登录方式,结果,IP,说明,User-Agent\n");
        for (LoginLog item : logs) {
            sb.append(csv(item.getCreatedAt() == null ? "" : fmt.format(item.getCreatedAt()))).append(',')
                    .append(csv(item.getUsername())).append(',')
                    .append(csv(providerLabel(item.getProvider()))).append(',')
                    .append(item.getSuccess() != null && item.getSuccess() == 1 ? "成功" : "失败").append(',')
                    .append(csv(item.getIp())).append(',')
                    .append(csv(item.getMessage())).append(',')
                    .append(csv(item.getUserAgent())).append('\n');
        }
        return sb.toString();
    }

    private Map<String, Object> loginLogView(LoginLog item) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", item.getId());
        view.put("username", item.getUsername());
        view.put("provider", item.getProvider());
        view.put("providerLabel", providerLabel(item.getProvider()));
        view.put("success", item.getSuccess() != null && item.getSuccess() == 1);
        view.put("message", item.getMessage());
        view.put("ip", item.getIp());
        view.put("userAgent", item.getUserAgent());
        view.put("createdAt", item.getCreatedAt());
        return view;
    }

    private String providerLabel(String provider) {
        if (provider == null) {
            return "账号密码";
        }
        return switch (provider.toUpperCase()) {
            case "WECOM" -> "企业微信";
            case "WECHAT" -> "微信";
            case "ALERT" -> "系统告警";
            default -> "账号密码";
        };
    }

    private String csv(String raw) {
        String text = raw == null ? "" : raw.replace("\"", "\"\"");
        if (text.contains(",") || text.contains("\"") || text.contains("\n") || text.contains("\r")) {
            return "\"" + text + "\"";
        }
        return text;
    }

    public static String clientIp(HttpServletRequest request) {
        if (request == null) {
            return "";
        }
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        String real = request.getHeader("X-Real-IP");
        if (real != null && !real.isBlank()) {
            return real.trim();
        }
        return request.getRemoteAddr() == null ? "" : request.getRemoteAddr();
    }

    private String clip(String value, int max) {
        String text = value == null ? "" : value;
        return text.length() <= max ? text : text.substring(0, max);
    }
}
