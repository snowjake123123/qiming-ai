package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;

/**
 * P1-15 1对1 排课：课次表新增学员列并放开「班级必填」，教室表新增所属校区，
 * 1对1 课次用「class_id 为空 + student_id 有值」表示，仍然复用课次 / 点名 / 消课整套链路。
 */
@Slf4j
@Component
@Order(49)
@RequiredArgsConstructor
public class OneOnOneSchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;
    private final DataSource dataSource;

    @Override
    public void run(ApplicationArguments args) {
        // 1对1 课次的学员：班级课次该列为空，1对1 课次有值
        addColumn("edu_lesson", "student_id", "BIGINT");
        // 班级课次仍必填班级，1对1 课次没有班级，必须放开 NOT NULL
        makeClassIdNullable();
        // 教室归属校区：跨校区调度时按校区过滤可用教室；没有校区的历史教室视为全校区可用
        addColumn("edu_classroom", "campus_id", "BIGINT");
        backfillRoomCampus();
        log.info("one-on-one schema ready");
    }

    /**
     * 加列：先查元数据，已存在直接跳过；H2 与 MySQL 都用标准 ADD COLUMN
     */
    private void addColumn(String table, String column, String type) {
        if (!tableExists(table) || columnExists(table, column)) {
            return;
        }
        try {
            jdbcTemplate.execute("ALTER TABLE " + table + " ADD COLUMN " + column + " " + type);
            log.info("one-on-one schema: {}.{} added", table, column);
        } catch (Exception e) {
            log.warn("one-on-one schema: {}.{} add failed: {}", table, column, e.getMessage());
        }
    }

    /**
     * 课次班级列放开 NOT NULL：H2 用 ALTER COLUMN ... SET NULL，MySQL 用 MODIFY
     */
    private void makeClassIdNullable() {
        if (!tableExists("edu_lesson") || !columnExists("edu_lesson", "class_id") || columnNullable("edu_lesson", "class_id")) {
            return;
        }
        try {
            jdbcTemplate.execute("ALTER TABLE edu_lesson ALTER COLUMN class_id SET NULL");
            log.info("one-on-one schema: edu_lesson.class_id nullable");
            return;
        } catch (Exception e) {
            log.debug("one-on-one schema: H2 set null skipped: {}", e.getMessage());
        }
        try {
            jdbcTemplate.execute("ALTER TABLE edu_lesson MODIFY class_id BIGINT NULL");
            log.info("one-on-one schema: edu_lesson.class_id nullable (mysql)");
        } catch (Exception e) {
            log.warn("one-on-one schema: edu_lesson.class_id nullable failed: {}", e.getMessage());
        }
    }

    /**
     * 历史教室没有校区：落到机构排序最前的校区，保证切换校区后仍能看到这些教室
     */
    private void backfillRoomCampus() {
        try {
            jdbcTemplate.update("UPDATE edu_classroom SET campus_id ="
                    + " (SELECT MIN(c.id) FROM sys_campus c WHERE c.org_id = edu_classroom.org_id)"
                    + " WHERE campus_id IS NULL");
        } catch (Exception e) {
            log.debug("one-on-one schema: classroom campus backfill skipped: {}", e.getMessage());
        }
    }

    private boolean tableExists(String table) {
        try {
            return queryMetadata(table, null);
        } catch (Exception e) {
            return false;
        }
    }

    private boolean columnExists(String table, String column) {
        try {
            return queryMetadata(table, column);
        } catch (Exception e) {
            return false;
        }
    }

    private boolean columnNullable(String table, String column) {
        try (Connection connection = dataSource.getConnection()) {
            DatabaseMetaData meta = connection.getMetaData();
            try (ResultSet rs = meta.getColumns(connection.getCatalog(), null, table.toUpperCase(), column.toUpperCase())) {
                if (rs.next()) {
                    return "YES".equalsIgnoreCase(rs.getString("IS_NULLABLE"));
                }
            }
            try (ResultSet rs = meta.getColumns(connection.getCatalog(), null, table, column)) {
                return rs.next() && "YES".equalsIgnoreCase(rs.getString("IS_NULLABLE"));
            }
        } catch (Exception e) {
            return false;
        }
    }

    private boolean queryMetadata(String table, String column) throws Exception {
        try (Connection connection = dataSource.getConnection()) {
            DatabaseMetaData meta = connection.getMetaData();
            try (ResultSet rs = column == null
                    ? meta.getTables(connection.getCatalog(), null, table.toUpperCase(), new String[]{"TABLE"})
                    : meta.getColumns(connection.getCatalog(), null, table.toUpperCase(), column.toUpperCase())) {
                if (rs.next()) {
                    return true;
                }
            }
            try (ResultSet rs = column == null
                    ? meta.getTables(connection.getCatalog(), null, table, new String[]{"TABLE"})
                    : meta.getColumns(connection.getCatalog(), null, table, column)) {
                return rs.next();
            }
        }
    }
}
