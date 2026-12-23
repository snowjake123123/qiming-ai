package com.qiming.ai.service;

import com.qiming.ai.common.ActionCatalog;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.UserContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 操作级权限（动作权限）的唯一事实源。
 *
 * <p>拦截优先级固定为：认证 → 租户 → 角色基线 → 动作开关 → 数据范围 → 业务状态。
 * 本服务负责其中的「角色基线」与「动作开关」，认证 / 租户由 {@code AuthInterceptor}
 * 与 {@code ScopeService} 保证，数据范围与业务状态仍由各业务服务判断。</p>
 *
 * <p>灰度：机构设置 {@code security_action_enforce=LOG}（默认）时只写日志不拒绝，
 * 切到 {@code DENY} 才真正返回 4031。配置读取带 5 秒缓存，保存后立即失效，
 * 保证「改完配置马上生效」。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ActionPermissionService {

    /** 灰度开关：LOG 只记录，DENY 拦截 */
    public static final String KEY_ENFORCE = "security_action_enforce";
    public static final String MODE_LOG = "LOG";
    public static final String MODE_DENY = "DENY";

    private static final long CACHE_TTL_MILLIS = 5000L;
    private static final List<String> ADMIN_ROLES = List.of("BOSS", "PLATFORM_ADMIN");
    private static final List<String> KNOWN_ROLES = List.of(
            "BOSS", "SALES", "TEACHER", "FINANCE", "PLATFORM_ADMIN", "PARENT", "TV_SHARE");

    /** 自定义角色暂未进入动作矩阵配置，默认按菜单权限放行动作，避免按钮全被隐藏 */
    private boolean customRole(String role) {
        return role != null && !role.isBlank() && !KNOWN_ROLES.contains(role);
    }

    private final JdbcTemplate jdbcTemplate;
    private final SettingService settingService;

    private final Map<Long, Cache> cache = new ConcurrentHashMap<>();

    private record Cache(long loadedAt, Map<String, Boolean> perms) {
    }

    // ==================== 对外查询 ====================

    /**
     * 权限配置页：动作字典（按模块分组交给前端）+ 各角色开关 + 当前灰度模式
     */
    public Map<String, Object> matrix(Long orgId) {
        Map<String, Boolean> perms = loadPerms(orgId);
        List<Map<String, Object>> actions = new ArrayList<>();
        for (ActionCatalog.Action action : ActionCatalog.ACTIONS) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("code", action.code());
            item.put("name", action.name());
            item.put("module", action.module());
            item.put("riskLevel", action.riskLevel());
            item.put("needReason", action.needReason());
            Map<String, Boolean> roles = new LinkedHashMap<>();
            for (String role : ActionCatalog.CONFIG_ROLES) {
                roles.put(role, Boolean.TRUE.equals(perms.get(key(role, action.code()))));
            }
            roles.put("PLATFORM_ADMIN", Boolean.TRUE.equals(perms.get(key("PLATFORM_ADMIN", action.code()))));
            item.put("roles", roles);
            item.put("defaultRoles", action.defaultRoles());
            actions.add(item);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("enforce", enforceMode(orgId));
        result.put("actions", actions);
        result.put("roles", ActionCatalog.CONFIG_ROLES);
        result.put("roleLabels", Map.of("BOSS", "校长", "SALES", "招生顾问", "TEACHER", "老师", "FINANCE", "财务",
                "PLATFORM_ADMIN", "平台管理员"));
        return result;
    }

    /**
     * 新机构初始化：按动作字典给每个角色补齐授权行。
     * 不补会导致非管理员角色在 {@link #allowed} 里命中「缺行 = 拒绝」而全部 4031。
     * 幂等：已有行跳过，并发初始化撞唯一键也只记录不抛错。
     */
    public void initializeOrg(Long orgId) {
        if (orgId == null) {
            return;
        }
        List<String> roles = List.of("BOSS", "SALES", "TEACHER", "FINANCE", "PLATFORM_ADMIN");
        for (ActionCatalog.Action action : ActionCatalog.ACTIONS) {
            for (String role : roles) {
                Integer exists = jdbcTemplate.queryForObject(
                        "SELECT COUNT(*) FROM sys_action_perm WHERE org_id = ? AND role = ? AND action_code = ?",
                        Integer.class, orgId, role, action.code());
                if (exists != null && exists > 0) {
                    continue;
                }
                boolean allowed = action.defaultRoles().contains(role) || "PLATFORM_ADMIN".equals(role);
                try {
                    jdbcTemplate.update("INSERT INTO sys_action_perm (org_id, role, action_code, allowed,"
                                    + " updated_by, updated_at) VALUES (?,?,?,?,NULL,?)",
                            orgId, role, action.code(), allowed ? 1 : 0, LocalDateTime.now());
                } catch (org.springframework.dao.DuplicateKeyException e) {
                    log.debug("action perm already initialized: org={} role={} code={}", orgId, role, action.code());
                }
            }
        }
        cache.remove(orgId);
    }

    /** 当前角色可执行的动作集合，供 /auth/me 与前端 v-action 指令使用 */
    public Set<String> actionsFor(Long orgId, String role) {
        Set<String> result = new LinkedHashSet<>();
        if (role == null) {
            return result;
        }
        for (ActionCatalog.Action action : ActionCatalog.ACTIONS) {
            if (allowed(orgId, role, action.code())) {
                result.add(action.code());
            }
        }
        return result;
    }

    /** 只读判断，不写日志（用于 /auth/me 与配置页展示） */
    public boolean allowed(Long orgId, String role, String code) {
        ActionCatalog.Action action = ActionCatalog.get(code);
        if (action == null) {
            return true;
        }
        boolean admin = ADMIN_ROLES.contains(role) || customRole(role);
        if (!admin && !action.defaultRoles().contains(role)) {
            return false;
        }
        Boolean row = loadPerms(orgId).get(key(role, code));
        if (row != null) {
            return row;
        }
        // 缺行只可能出现在新增动作且回填尚未执行的窗口期：管理员按豁免放行，普通角色按基线拒绝
        return admin;
    }

    public String enforceMode(Long orgId) {
        String raw = settingService.get(orgId, KEY_ENFORCE);
        return MODE_DENY.equalsIgnoreCase(raw == null ? "" : raw.trim()) ? MODE_DENY : MODE_LOG;
    }

    /**
     * 旧角色判断的收口开关：
     * <ul>
     *   <li>LOG 模式恒为 true：灰度期只写动作日志（allowed=false），不得因动作权限返回 4031；</li>
     *   <li>DENY 模式仅当动作矩阵放行时返回 true，否则由旧角色判断给出 4031。</li>
     * </ul>
     * 认证、租户、数据范围与业务状态不经过本方法，仍按各自原有规则拒绝。
     */
    public boolean passThroughLegacy() {
        Long orgId = com.qiming.ai.common.UserContext.orgId();
        if (MODE_LOG.equals(enforceMode(orgId))) {
            return true;
        }
        String code = com.qiming.ai.common.ActionContext.get();
        return code != null && allowed(orgId, com.qiming.ai.common.UserContext.get().role(), code);
    }

    /** 旧判断拒绝时的统一文案：带动作名与 4031，便于客服定位 */
    public BizException legacyDenied(String scene) {
        String name = actionName(com.qiming.ai.common.ActionContext.get());
        if (name == null || name.isBlank()) {
            name = scene;
        }
        return new BizException(4031, "你没有「" + name + "」的操作权限，请联系校长在「权限设置」中开通");
    }

    /** 动作中文名；未知编码返回 null */
    public String actionName(String code) {
        ActionCatalog.Action action = ActionCatalog.get(code);
        return action == null ? null : action.name();
    }

    /**
     * 原因随请求体提交的动作用：在解析 body 后调用，缺失或过短直接 4001。
     * 原因校验下放到各 Controller，query 与 JSON body 两种形态都能被接受，
     * 避免拦截器只读 query 导致「body 传了原因仍报未填写」。
     */
    public void requireBodyReason(String code, String reason) {
        ActionCatalog.Action action = ActionCatalog.get(code);
        if (action == null || !action.needReason()) {
            return;
        }
        if (reason == null || reason.trim().length() < 5) {
            throw new BizException(4001, "请填写「" + action.name() + "」的操作原因（不少于 5 个字）");
        }
    }

    /**
     * 同一接口按业务类型分派动作时使用（如学员异动按 TRANSFER / QUIT 分派）。
     * 校验并写动作日志，同时把动作编码放进上下文，供旧角色判断在 DENY 模式下放行。
     */
    public void enforce(String code, String reason, String targetType, Long targetId, String detail) {
        // 嵌套调用（如旧入口转代签）先记住外层动作码，结束后还原，避免污染当前请求的动作上下文
        String previous = com.qiming.ai.common.ActionContext.get();
        com.qiming.ai.common.ActionContext.set(code);
        try {
            requireBodyReason(code, reason);
            check(UserContext.orgId(), UserContext.userId(), UserContext.get().role(), code, reason,
                    targetType, targetId, detail, null);
        } finally {
            if (previous == null) {
                com.qiming.ai.common.ActionContext.clear();
            } else {
                com.qiming.ai.common.ActionContext.set(previous);
            }
        }
    }

    // ==================== 拦截 ====================

    /**
     * 拦截入口：写动作日志，按灰度模式决定是否抛 4031。
     *
     * @param reason 用户填写的原因（当前仅记录，需原因强制校验见 TODO）
     */
    public void check(Long orgId, Long userId, String role, String code, String reason,
                      String targetType, Long targetId, String detail, String ip) {
        ActionCatalog.Action action = ActionCatalog.get(code);
        if (action == null) {
            log.warn("unknown action code: {}", code);
            return;
        }
        boolean admin = ADMIN_ROLES.contains(role) || customRole(role);
        boolean baseline = admin || action.defaultRoles().contains(role);
        Boolean row = loadPerms(orgId).get(key(role, code));
        boolean enabled = row != null ? row : admin;

        String deniedReason = null;
        String message = null;
        if (!baseline) {
            deniedReason = "NO_ROLE";
            message = "你没有「" + action.name() + "」的操作权限，请联系校长在「权限设置」中开通";
        } else if (!enabled) {
            deniedReason = "NO_ACTION";
            message = admin
                    ? "「" + action.name() + "」已对管理员关闭，请由其他管理员操作"
                    : "「" + action.name() + "」已被管理员关闭，请联系校长";
        }
        boolean allowed = deniedReason == null;
        writeLog(orgId, userId, role, code, targetType, targetId, allowed, deniedReason, reason, detail, ip);
        if (!allowed && MODE_DENY.equals(enforceMode(orgId))) {
            throw new BizException(4031, message);
        }
    }

    // ==================== 配置保存 ====================

    /**
     * 保存单个角色的动作开关；可选同时切换灰度模式。
     * 兜底校验：校长自身的 {@code permission.edit} / {@code staff.role} 不允许关闭；
     * 关闭某个动作后若没有任何角色仍拥有（会锁死机构），整批 400 回滚。
     */
    @Transactional
    public Map<String, Object> save(Long orgId, Long operatorId, Map<String, Object> body) {
        if (body == null) {
            throw new BizException("请提交要保存的动作权限");
        }
        String mode = text(body.get("enforce"));
        if (!mode.isEmpty()) {
            String normalized = MODE_DENY.equalsIgnoreCase(mode) ? MODE_DENY : MODE_LOG;
            settingService.saveValue(orgId, KEY_ENFORCE, normalized);
        }
        String role = text(body.get("role")).trim().toUpperCase();
        if (role.isEmpty()) {
            return matrix(orgId);
        }
        if (!ActionCatalog.CONFIG_ROLES.contains(role)) {
            throw new BizException("只能配置校长、招生顾问、老师与财务四个角色");
        }
        Object rawActions = body.get("actions");
        if (!(rawActions instanceof Map<?, ?> actions)) {
            throw new BizException("请提交动作开关");
        }
        for (Map.Entry<?, ?> entry : actions.entrySet()) {
            String code = text(entry.getKey()).trim();
            ActionCatalog.Action action = ActionCatalog.get(code);
            if (action == null) {
                continue;
            }
            boolean allow = bool(entry.getValue());
            if ("BOSS".equals(role) && !allow
                    && ("permission.edit".equals(code) || "staff.role".equals(code))) {
                throw new BizException(400, "至少保留一名校长可修改权限与角色，「改权限配置」与「改角色」不能关闭");
            }
            if (!allow && ANTI_LOCKOUT_CODES.contains(code)) {
                // 防锁死：关闭最后一个拥有该动作的角色必须明确 400，不能静默保留
                assertAnotherRoleKeeps(orgId, role, code);
            }
            if (!allow && !action.defaultRoles().contains(role) && !"PLATFORM_ADMIN".equals(role)) {
                // 基线之外的角色本来就没有该动作，允许保存为 0（显式关闭），只是不会因此获得权限
                log.debug("action {} not in baseline of role {}, saved as denied", code, role);
            }
            updatePerm(orgId, role, code, allow, operatorId);
        }
        cache.remove(orgId);
        return matrix(orgId);
    }

    // ==================== 日志 ====================

    public List<Map<String, Object>> recentLogs(Long orgId, int limit) {
        int size = Math.max(1, Math.min(limit, 200));
        return jdbcTemplate.query("SELECT id, user_id, role, action_code, target_type, target_id, allowed,"
                        + " denied_reason, reason, ip, created_at FROM sys_action_log"
                        + " WHERE org_id = ? ORDER BY id DESC LIMIT " + size,
                (rs, rowNum) -> {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("id", rs.getLong("id"));
                    item.put("userId", rs.getLong("user_id"));
                    item.put("role", rs.getString("role"));
                    item.put("actionCode", rs.getString("action_code"));
                    ActionCatalog.Action action = ActionCatalog.get(rs.getString("action_code"));
                    item.put("actionName", action == null ? rs.getString("action_code") : action.name());
                    item.put("targetType", rs.getString("target_type"));
                    item.put("targetId", rs.getObject("target_id"));
                    item.put("allowed", rs.getInt("allowed") == 1);
                    item.put("deniedReason", rs.getString("denied_reason"));
                    item.put("reason", rs.getString("reason"));
                    item.put("ip", rs.getString("ip"));
                    item.put("createdAt", rs.getObject("created_at"));
                    return item;
                }, orgId);
    }

    // ==================== 内部 ====================

    /** 关闭后可能把机构锁死的动作：至少要保留一个角色仍为开启 */
    private static final Set<String> ANTI_LOCKOUT_CODES = Set.of("permission.edit", "staff.role");

    /**
     * 防锁死校验：本次把 {@code role} 的该动作关闭后，若其余角色都不再拥有，
     * 直接 400 让调用方拿到失败信号，而不是静默保留内置角色。
     */
    private void assertAnotherRoleKeeps(Long orgId, String role, String code) {
        List<String> others = new ArrayList<>(ActionCatalog.CONFIG_ROLES);
        if (!others.contains("PLATFORM_ADMIN")) {
            others.add("PLATFORM_ADMIN");
        }
        Map<String, Boolean> perms = loadPerms(orgId);
        for (String other : others) {
            if (other.equalsIgnoreCase(role)) {
                continue;
            }
            Boolean row = perms.get(key(other, code));
            boolean enabled = row != null ? row : ADMIN_ROLES.contains(other);
            if (enabled) {
                return;
            }
        }
        ActionCatalog.Action action = ActionCatalog.get(code);
        String name = action == null ? code : action.name();
        throw new BizException(400, "至少保留一个角色拥有「" + name + "」，否则将无法再修改权限配置");
    }

    private void updatePerm(Long orgId, String role, String code, boolean allow, Long operatorId) {
        int updated = jdbcTemplate.update("UPDATE sys_action_perm SET allowed = ?, updated_by = ?, updated_at = ?"
                        + " WHERE org_id = ? AND role = ? AND action_code = ?",
                allow ? 1 : 0, operatorId, LocalDateTime.now(), orgId, role, code);
        if (updated == 0) {
            jdbcTemplate.update("INSERT INTO sys_action_perm (org_id, role, action_code, allowed, updated_by, updated_at)"
                            + " VALUES (?,?,?,?,?,?)",
                    orgId, role, code, allow ? 1 : 0, operatorId, LocalDateTime.now());
        }
    }

    private void writeLog(Long orgId, Long userId, String role, String code, String targetType, Long targetId,
                          boolean allowed, String deniedReason, String reason, String detail, String ip) {
        try {
            jdbcTemplate.update("INSERT INTO sys_action_log (org_id, user_id, role, action_code, target_type,"
                            + " target_id, allowed, denied_reason, reason, detail_json, ip, created_at)"
                            + " VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
                    orgId, userId, role, code, blankToNull(targetType), targetId, allowed ? 1 : 0,
                    deniedReason, truncate(reason, 200), truncate(detail, 2000), truncate(ip, 64),
                    LocalDateTime.now());
        } catch (Exception e) {
            // 日志失败不能影响业务
            log.warn("action log write failed: {}", e.getMessage());
        }
    }

    private Map<String, Boolean> loadPerms(Long orgId) {
        Cache cached = cache.get(orgId);
        long now = System.currentTimeMillis();
        if (cached != null && now - cached.loadedAt() < CACHE_TTL_MILLIS) {
            return cached.perms();
        }
        Map<String, Boolean> perms = new LinkedHashMap<>();
        try {
            for (Map<String, Object> row : jdbcTemplate.queryForList(
                    "SELECT role, action_code, allowed FROM sys_action_perm WHERE org_id = ?", orgId)) {
                Object allowed = row.get("allowed");
                perms.put(key(String.valueOf(row.get("role")), String.valueOf(row.get("action_code"))),
                        allowed instanceof Number n ? n.intValue() == 1 : Boolean.TRUE.equals(allowed));
            }
        } catch (Exception e) {
            log.warn("load action perms failed: {}", e.getMessage());
        }
        cache.put(orgId, new Cache(now, perms));
        return perms;
    }

    private String key(String role, String code) {
        return (role == null ? "" : role.trim().toUpperCase()) + "|" + code;
    }

    private String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private boolean bool(Object value) {
        if (value instanceof Boolean b) {
            return b;
        }
        String text = text(value);
        return "1".equals(text) || "true".equalsIgnoreCase(text) || "on".equalsIgnoreCase(text);
    }

    private String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private String truncate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }
}
