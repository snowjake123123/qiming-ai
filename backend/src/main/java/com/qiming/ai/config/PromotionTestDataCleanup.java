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
 * 清理历史测试优惠方案：名称带【测试】/【闭环】/【线上回归】标记且仍在生效的方案直接停用（EXPIRED）。
 *
 * <p>只处理 APPROVED / PENDING，已停用或归档的不重复改；幂等，可随每次启动执行。
 * 公网商城侧另有 {@code PromotionService.publicPreview / publicResolve} 兜底，
 * 即使有新的测试券被误批，也不会对家长生效。</p>
 */
@Slf4j
@Component
@Order(64)
@RequiredArgsConstructor
public class PromotionTestDataCleanup implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        String where = " WHERE status IN ('APPROVED','PENDING')"
                + " AND (name LIKE '%【测试】%' OR name LIKE '%【闭环】%' OR name LIKE '%【线上回归】%'"
                + " OR LOWER(name) LIKE 'test%' OR name LIKE '测试%')";
        try {
            Integer count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM edu_promotion" + where, Integer.class);
            if (count == null || count == 0) {
                return;
            }
            jdbcTemplate.update("UPDATE edu_promotion SET status = 'EXPIRED', end_at = ?" + where,
                    LocalDateTime.now());
            log.warn("expired {} test promotions so they cannot be used on the public shop", count);
        } catch (Exception e) {
            // 表可能尚未创建（首次启动顺序差异），不影响业务启动
            log.debug("promotion test data cleanup skipped: {}", e.getMessage());
        }
    }
}
