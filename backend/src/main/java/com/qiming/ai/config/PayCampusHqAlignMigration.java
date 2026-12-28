package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * 校区级支付配置归位（campus_id=0 → 真实「总部」校区）。
 *
 * <p>早期版本把机构级默认配置存在 {@code campus_id = 0}，页面上也叫「总部」；
 * 引入真实校区后每个机构都有一条名为「总部」的启用校区（多为 id=1），新订单 / 学员也归属该校区。
 * 两套「总部」并存会让页面出现两个总部，更麻烦的是配置存在 0 时真实总部校区的订单取不到商户号。
 * 这里在启动时把 0 上的配置搬到机构真实总部校区（目标校区已有配置时跳过，不覆盖），迁移幂等。</p>
 */
@Slf4j
@Component
@Order(78)
@RequiredArgsConstructor
public class PayCampusHqAlignMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        align("pay_campus_config");
        align("pay_alipay_config");
    }

    private void align(String table) {
        List<Map<String, Object>> rows;
        try {
            rows = jdbcTemplate.queryForList("SELECT id, org_id FROM " + table + " WHERE campus_id = 0 ORDER BY id");
        } catch (Exception e) {
            log.debug("{} hq align skipped: {}", table, e.getMessage());
            return;
        }
        int moved = 0;
        for (Map<String, Object> row : rows) {
            Long rowId = asLong(row.get("id"));
            Long orgId = asLong(row.get("org_id"));
            if (rowId == null || orgId == null) {
                continue;
            }
            Long target = headquartersCampusId(orgId);
            if (target == null || target <= 0 || hasRow(table, orgId, target)) {
                continue;
            }
            try {
                moved += jdbcTemplate.update(
                        "UPDATE " + table + " SET campus_id = ? WHERE id = ? AND campus_id = 0", target, rowId);
            } catch (Exception e) {
                log.warn("{} hq align failed org={}: {}", table, orgId, e.getMessage());
            }
        }
        if (moved > 0) {
            log.info("{}: moved {} campus-0 config row(s) to real headquarters campus", table, moved);
        }
    }

    /** 与 PayConfigService.headquartersCampusId 同口径：优先名为「总部」的启用校区，否则默认启用校区 */
    private Long headquartersCampusId(Long orgId) {
        List<Map<String, Object>> rows;
        try {
            rows = jdbcTemplate.queryForList(
                    "SELECT id, name FROM sys_campus WHERE org_id = ? AND status = 'ACTIVE' ORDER BY sort_no, id",
                    orgId);
        } catch (Exception e) {
            return null;
        }
        if (rows.isEmpty()) {
            return null;
        }
        for (Map<String, Object> row : rows) {
            String name = row.get("name") == null ? "" : String.valueOf(row.get("name")).trim();
            if ("总部".equals(name)) {
                return asLong(row.get("id"));
            }
        }
        return asLong(rows.get(0).get("id"));
    }

    private boolean hasRow(String table, Long orgId, Long campusId) {
        try {
            List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                    "SELECT id FROM " + table + " WHERE org_id = ? AND campus_id = ? LIMIT 1", orgId, campusId);
            return !rows.isEmpty();
        } catch (Exception e) {
            // 查询失败时保守跳过，避免唯一键冲突或重复写入
            return true;
        }
    }

    private Long asLong(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return Long.parseLong(String.valueOf(value).trim());
        } catch (Exception e) {
            return null;
        }
    }
}
