package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

/**
 * 报表数据范围收口（规格 1.5 / 5.4）：把「导出订单」授予招生顾问基线，并同步历史回填行。
 *
 * <p>顾问导出本人订单是日常跟单动作，但升级前的默认矩阵里顾问没有该动作，
 * 回填行固定为 {@code allowed=0}。这里只放开「从未被人为保存过」的行
 * （{@code updated_by IS NULL}），机构在权限矩阵里显式保存过的配置一律保留，
 * 重复启动也不会把管理员关掉的开关重新打开。</p>
 *
 * <p>回滚（人工执行）：把 {@code sys_action_perm} 中 role=SALES、action_code=order.export
 * 的行改回 {@code allowed=0}。</p>
 */
@Slf4j
@Component
@Order(71)
@RequiredArgsConstructor
public class ReportScopeSchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        try {
            int updated = jdbcTemplate.update(
                    "UPDATE sys_action_perm SET allowed = 1, updated_at = ?"
                            + " WHERE role = 'SALES' AND action_code = 'order.export'"
                            + " AND allowed = 0 AND updated_by IS NULL",
                    LocalDateTime.now());
            if (updated > 0) {
                log.info("report scope migration: enabled order.export for SALES on {} untouched rows", updated);
            }
        } catch (Exception e) {
            log.info("report scope migration skipped: {}", e.getMessage());
        }
    }
}
