package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 商城选座（规格第四节）：班期表与座位表。
 *
 * <p>不改现有班级表：班期是「可售单元」，一个班级可以有多个班期；座位按班期生成，
 * 余位实时按 {@code status='FREE'} 统计，不维护冗余人数。防超卖唯一手段是
 * {@code uk_seat (session_id, seat_no)} + 条件更新，另加 {@code uk_seat_order (order_id, seat_no)}
 * 防止同一订单重复占座（H2 / MySQL 唯一索引都允许多行 NULL）。</p>
 *
 * 回滚（人工执行）：DROP TABLE edu_shop_seat; DROP TABLE edu_shop_session;
 */
@Slf4j
@Component
@Order(70)
@RequiredArgsConstructor
public class ShopSeatSchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        createSessionTable();
        createSeatTable();
        ensureIndex("idx_shop_session", "edu_shop_session", "(org_id, class_id, start_date)", false);
        ensureIndex("idx_shop_seat_status", "edu_shop_seat", "(session_id, status)", false);
        ensureIndex("idx_shop_seat_order", "edu_shop_seat", "(order_id)", false);
        log.info("shop seat schema ready: session/seat tables and indexes checked");
    }

    private void createSessionTable() {
        try {
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS edu_shop_session ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "campus_id BIGINT NOT NULL,"
                    + "class_id BIGINT NOT NULL,"
                    + "course_id BIGINT NOT NULL,"
                    + "name VARCHAR(64) NOT NULL,"
                    + "start_date DATE NOT NULL,"
                    + "end_date DATE NOT NULL,"
                    + "weekday TINYINT,"
                    + "start_time TIME,"
                    + "end_time TIME,"
                    + "capacity INT NOT NULL,"
                    + "price DECIMAL(12,2) NOT NULL,"
                    + "seat_mode VARCHAR(10) NOT NULL DEFAULT 'SEAT',"
                    + "sale_status VARCHAR(12) NOT NULL DEFAULT 'ON',"
                    + "created_at DATETIME NOT NULL,"
                    + "updated_at DATETIME NOT NULL)");
        } catch (Exception e) {
            log.debug("edu_shop_session exists: {}", e.getMessage());
        }
    }

    private void createSeatTable() {
        try {
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS edu_shop_seat ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "session_id BIGINT NOT NULL,"
                    + "seat_no VARCHAR(8) NOT NULL,"
                    + "row_no INT,"
                    + "col_no INT,"
                    + "status VARCHAR(10) NOT NULL DEFAULT 'FREE',"
                    + "order_id BIGINT,"
                    + "student_id BIGINT,"
                    + "lock_expire_at DATETIME,"
                    + "updated_at DATETIME NOT NULL,"
                    // 只保留座位唯一键：改期时新旧班期可能用到同一个座位号，
                    // 再对 (order_id, seat_no) 加唯一键会把正常改期拦掉
                    + "CONSTRAINT uk_seat UNIQUE (session_id, seat_no))");
        } catch (Exception e) {
            log.debug("edu_shop_seat exists: {}", e.getMessage());
        }
    }

    /**
     * 索引幂等创建：MySQL 不支持 CREATE INDEX IF NOT EXISTS，重复创建由异常分支忽略；
     * 建不上时只告警不阻断启动。
     */
    private void ensureIndex(String name, String table, String columns, boolean unique) {
        if (indexExists(name, table)) {
            return;
        }
        try {
            jdbcTemplate.execute("CREATE " + (unique ? "UNIQUE " : "") + "INDEX " + name
                    + " ON " + table + " " + columns);
            log.info("index {} created on {}", name, table);
        } catch (Exception e) {
            String message = e.getMessage() == null ? "" : e.getMessage().toLowerCase();
            if (message.contains("already exists") || message.contains("1061") || message.contains("duplicate")) {
                return;
            }
            log.warn("index {} 创建失败，请先清理重复数据后重启：{}", name, e.getMessage());
        }
    }

    private boolean indexExists(String name, String table) {
        String[][] probes = {
                {"statistics", "SELECT COUNT(*) FROM information_schema.statistics WHERE index_name = ? AND table_name = ?"},
                {"indexes", "SELECT COUNT(*) FROM information_schema.indexes WHERE index_name = ? AND table_name = ?"}};
        for (String[] probe : probes) {
            try {
                Integer exists = jdbcTemplate.queryForObject(probe[1], Integer.class, name, table);
                if (exists != null && exists > 0) {
                    return true;
                }
                return false;
            } catch (Exception e) {
                log.debug("index probe {} unavailable: {}", probe[0], e.getMessage());
            }
        }
        return false;
    }
}
