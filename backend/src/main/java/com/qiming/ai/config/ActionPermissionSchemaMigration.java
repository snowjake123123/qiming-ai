package com.qiming.ai.config;

import com.qiming.ai.common.ActionCatalog;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 操作级权限：动作字典、机构授权、动作日志三张表 + 46 个动作的幂等初始化。
 *
 * <p>初始化原则（对应规格 1.7）：字典按 action_code upsert，不删旧动作；
 * 授权表按「每个机构 × 每个角色 × 每个动作」显式写一行 allowed，
 * 不做「缺行 = 默认」的隐式逻辑，避免后续默认值变化引起行为漂移。
 * 已存在的授权行不会被覆盖，保证升级后人工配置不丢。</p>
 */
@Slf4j
@Component
@Order(66)
@RequiredArgsConstructor
public class ActionPermissionSchemaMigration implements ApplicationRunner {

    private static final List<String> ALL_ROLES = List.of("BOSS", "SALES", "TEACHER", "FINANCE", "PLATFORM_ADMIN");

    private final JdbcTemplate jdbcTemplate;
    private final TransactionTemplate transactionTemplate;

    @Override
    public void run(ApplicationArguments args) {
        createTables();
        int actions = upsertActions();
        int perms = backfillPerms();
        log.info("action permission schema ready: {} actions, {} perm rows backfilled", actions, perms);
    }

    private void createTables() {
        execute("CREATE TABLE IF NOT EXISTS sys_action ("
                + "action_code VARCHAR(64) PRIMARY KEY,"
                + "action_name VARCHAR(64) NOT NULL,"
                + "module VARCHAR(32) NOT NULL,"
                + "risk_level VARCHAR(8) NOT NULL,"
                + "default_roles VARCHAR(200) NOT NULL,"
                + "need_reason TINYINT NOT NULL DEFAULT 0,"
                + "admin_exempt TINYINT NOT NULL DEFAULT 1,"
                + "sort_no INT NOT NULL DEFAULT 0,"
                + "created_at DATETIME NOT NULL)");
        execute("CREATE TABLE IF NOT EXISTS sys_action_perm ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "role VARCHAR(20) NOT NULL,"
                + "action_code VARCHAR(64) NOT NULL,"
                + "allowed TINYINT NOT NULL DEFAULT 1,"
                + "updated_by BIGINT NULL,"
                + "updated_at DATETIME NOT NULL,"
                + "CONSTRAINT uk_action_perm UNIQUE (org_id, role, action_code))");
        execute("CREATE TABLE IF NOT EXISTS sys_action_log ("
                + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                + "org_id BIGINT NOT NULL,"
                + "user_id BIGINT NOT NULL,"
                + "role VARCHAR(20) NOT NULL,"
                + "action_code VARCHAR(64) NOT NULL,"
                + "target_type VARCHAR(32) NULL,"
                + "target_id BIGINT NULL,"
                + "allowed TINYINT NOT NULL,"
                + "denied_reason VARCHAR(64) NULL,"
                + "reason VARCHAR(200) NULL,"
                + "detail_json TEXT NULL,"
                + "ip VARCHAR(64) NULL,"
                + "created_at DATETIME NOT NULL)");
        executeQuietly("CREATE INDEX idx_action_log ON sys_action_log (org_id, action_code, created_at)");
        executeQuietly("CREATE INDEX idx_action_log_user ON sys_action_log (org_id, user_id, created_at)");
    }

    /** 字典 upsert：名称、模块、风险、默认角色、是否需原因随版本刷新；admin_exempt 保留人工设置 */
    private int upsertActions() {
        int index = 0;
        for (ActionCatalog.Action action : ActionCatalog.ACTIONS) {
            index++;
            Integer exists = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM sys_action WHERE action_code = ?", Integer.class, action.code());
            String roles = String.join(",", action.defaultRoles());
            if (exists != null && exists > 0) {
                jdbcTemplate.update("UPDATE sys_action SET action_name = ?, module = ?, risk_level = ?,"
                                + " default_roles = ?, need_reason = ?, sort_no = ? WHERE action_code = ?",
                        action.name(), action.module(), action.riskLevel(), roles,
                        action.needReason() ? 1 : 0, index, action.code());
            } else {
                jdbcTemplate.update("INSERT INTO sys_action (action_code, action_name, module, risk_level,"
                                + " default_roles, need_reason, admin_exempt, sort_no, created_at)"
                                + " VALUES (?,?,?,?,?,?,?,?,?)",
                        action.code(), action.name(), action.module(), action.riskLevel(), roles,
                        action.needReason() ? 1 : 0, 1, index, LocalDateTime.now());
            }
        }
        return ActionCatalog.ACTIONS.size();
    }

    /**
     * 按「机构 × 角色 × 动作」显式回填：默认值与旧的硬编码角色判断保持一致
     * （PLATFORM_ADMIN 走管理员豁免，默认全开）；只补缺失行，不覆盖已有配置。
     */
    private int backfillPerms() {
        Integer inserted = transactionTemplate.execute(status -> doBackfillPerms());
        return inserted == null ? 0 : inserted;
    }

    /**
     * 多实例同时启动时，先用 {@code SELECT ... FOR UPDATE} 锁住机构行再回填，
     * 第二个实例会排队等第一个提交，看到已有行后直接跳过；唯一键冲突也当作并发已初始化处理，
     * 不再让回填异常把启动打断。
     */
    private int doBackfillPerms() {
        List<Long> orgIds = jdbcTemplate.queryForList("SELECT id FROM sys_org", Long.class);
        int inserted = 0;
        for (Long orgId : orgIds) {
            jdbcTemplate.queryForList("SELECT id FROM sys_org WHERE id = ? FOR UPDATE", Long.class, orgId);
            for (ActionCatalog.Action action : ActionCatalog.ACTIONS) {
                for (String role : ALL_ROLES) {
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
                        inserted++;
                    } catch (org.springframework.dao.DuplicateKeyException e) {
                        log.debug("action perm already initialized by another instance: org={} role={} code={}",
                                orgId, role, action.code());
                    }
                }
            }
        }
        return inserted;
    }

    private void execute(String sql) {
        try {
            jdbcTemplate.execute(sql);
        } catch (Exception e) {
            log.info("action permission ddl skipped: {}", e.getMessage());
        }
    }

    private void executeQuietly(String sql) {
        try {
            jdbcTemplate.execute(sql);
        } catch (Exception e) {
            log.info("action permission index exists: {}", sql.contains("idx_action_log_user") ? "user" : "action");
        }
    }

    /** 供外部（如自测脚本）确认表结构已就绪 */
    public Map<String, Object> stats() {
        return Map.of("actions", jdbcTemplate.queryForObject("SELECT COUNT(*) FROM sys_action", Integer.class),
                "perms", jdbcTemplate.queryForObject("SELECT COUNT(*) FROM sys_action_perm", Integer.class));
    }
}
