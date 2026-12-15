package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 机构知识库（FAQ）增量结构迁移：H2 / MySQL 通用，幂等
 */
@Slf4j
@Component
@Order(2)
@RequiredArgsConstructor
public class KnowledgeSchemaMigration implements ApplicationRunner {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        try {
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS ai_knowledge_item ("
                    + "id BIGINT PRIMARY KEY AUTO_INCREMENT,"
                    + "org_id BIGINT NOT NULL,"
                    + "category VARCHAR(32) DEFAULT '其他',"
                    + "question VARCHAR(120) NOT NULL,"
                    + "answer VARCHAR(1000) NOT NULL,"
                    + "enabled TINYINT DEFAULT 1,"
                    + "hit_count INT DEFAULT 0,"
                    + "sort_no INT DEFAULT 100,"
                    + "created_by BIGINT,"
                    + "created_at DATETIME,"
                    + "updated_at DATETIME)");
        } catch (Exception e) {
            log.warn("schema migration: ai_knowledge_item create failed: {}", e.getMessage());
        }
        seedDefaults();
    }

    /**
     * 首次建表且有企业时写入一组通用问答，避免知识库为空导致 AI 接待仍无依据
     */
    private void seedDefaults() {
        try {
            Integer exists = jdbcTemplate.queryForObject("select count(*) from ai_knowledge_item", Integer.class);
            if (exists != null && exists > 0) {
                return;
            }
            Integer orgCount = jdbcTemplate.queryForObject("select count(*) from sys_org", Integer.class);
            if (orgCount == null || orgCount == 0) {
                return;
            }
            Object[][] rows = new Object[][]{
                    {"试听", "可以先试听吗？", "可以，本周还有免费试听位。方便的话告诉我孩子年龄、之前学过英语吗、哪天有空，我帮您约最合适的班。试听 40 分钟，含发音测评和一份学习建议。"},
                    {"价格", "学费怎么收？", "费用跟班型和课时包有关，不同基础适合的班不一样。建议先带孩子做一次免费试听和测评，我根据测评结果给您一份具体方案和费用，不在线随口报价。"},
                    {"课程", "你们用什么教材？", "低龄用自然拼读 Phonics 打底，进阶用牛津树 Oxford Tree 分级阅读，备考阶段用 KET 专项。每个单元配打卡纠音和课后测验，家长能直接看到进步。"},
                    {"师资", "老师是外教还是中教？", "中教为主、外教配合。中教负责发音纠正和习惯养成，外教负责口语输出和真实场景对话，老师都有少儿英语教学经验并持证上岗。"},
                    {"地址", "校区在哪里？停车方便吗？", "我们在城东校区，周边停车方便。您方便的话我发个定位给您，到店前告诉我一声，我提前跟前台说好接待。"},
                    {"退费", "中途不想学了能退费吗？", "可以的，按合同约定的剩余课时办理。您先别着急，具体情况我请校区负责人跟您对接，把剩余课时和流程一次说清楚。"}
            };
            for (Object[] row : rows) {
                jdbcTemplate.update("INSERT INTO ai_knowledge_item "
                                + "(org_id, category, question, answer, enabled, hit_count, sort_no, created_at, updated_at) "
                                + "VALUES (1, ?, ?, ?, 1, 0, 100, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)",
                        row[0], row[1], row[2]);
            }
            log.info("knowledge base seeded {} default faqs", rows.length);
        } catch (Exception e) {
            log.warn("knowledge seed skipped: {}", e.getMessage());
        }
    }
}
