package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 报表 PDF 导出（规格第五节）：导出留痕与异步任务表。
 *
 * <p>一行既是留痕也是任务：同步导出写完即 SUCCESS；异步导出先写 PENDING，
 * 后台生成时更新为 RUNNING，完成写 SUCCESS / FAILED。文件保留 7 天，
 * {@code expire_at} 由清理任务按天回收。</p>
 *
 * 回滚（人工执行）：DROP TABLE report_export_log;
 */
@Slf4j
@Component
@Order(69)
@RequiredArgsConstructor
public class ReportExportSchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        try {
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS report_export_log ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "task_id VARCHAR(64) NOT NULL,"
                    + "org_id BIGINT NOT NULL,"
                    + "report_code VARCHAR(32) NOT NULL,"
                    + "report_name VARCHAR(64),"
                    + "from_date DATE,"
                    + "to_date DATE,"
                    + "campus_id BIGINT,"
                    + "campus_name VARCHAR(64),"
                    + "status VARCHAR(16) NOT NULL,"
                    + "progress INT NOT NULL DEFAULT 0,"
                    + "row_count INT NOT NULL DEFAULT 0,"
                    + "file_size BIGINT NOT NULL DEFAULT 0,"
                    + "file_name VARCHAR(160),"
                    + "file_path VARCHAR(255),"
                    + "expire_at DATETIME,"
                    + "exported_by BIGINT,"
                    + "exported_name VARCHAR(64),"
                    + "ip VARCHAR(64),"
                    + "error_message VARCHAR(255),"
                    + "created_at DATETIME NOT NULL,"
                    + "updated_at DATETIME,"
                    + "CONSTRAINT uk_report_export_task UNIQUE (task_id))");
        } catch (Exception e) {
            log.debug("report_export_log exists: {}", e.getMessage());
        }
        try {
            // MySQL 不支持 CREATE INDEX IF NOT EXISTS，重复创建由异常分支忽略
            jdbcTemplate.execute("CREATE INDEX idx_report_export_org ON report_export_log (org_id, exported_by, id)");
        } catch (Exception e) {
            log.debug("idx_report_export_org skipped: {}", e.getMessage());
        }
        try {
            jdbcTemplate.execute("CREATE INDEX idx_report_export_expire ON report_export_log (expire_at)");
        } catch (Exception e) {
            log.debug("idx_report_export_expire skipped: {}", e.getMessage());
        }
        log.info("report export schema ready");
    }
}
