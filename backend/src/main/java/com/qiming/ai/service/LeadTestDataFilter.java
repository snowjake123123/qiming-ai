package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.entity.Lead;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 正式环境过滤 QA / 回归 / 【闭环】等自动化测试线索，
 * 避免测试数据混入公海列表、跟进统计与导出；可通过 qiming.leads.hide-test-data=false 关闭。
 */
@Component
public class LeadTestDataFilter {

    private static final List<String> TEST_KEYWORDS = List.of(
            "【闭环】", "【回归", "【复测】", "【对标测试】", "【在线回归", "【测试",
            "QA", "Regress", "ProdKid", "可删除", "自动化测试", "自动化深度测试");

    private final boolean hideTestData;

    public LeadTestDataFilter(@Value("${qiming.leads.hide-test-data:true}") boolean hideTestData) {
        this.hideTestData = hideTestData;
    }

    public void exclude(LambdaQueryWrapper<Lead> query) {
        if (!hideTestData) {
            return;
        }
        for (String keyword : TEST_KEYWORDS) {
            query.notLike(Lead::getChildName, keyword);
            query.and(w -> w.isNull(Lead::getParentName).or().notLike(Lead::getParentName, keyword));
            query.and(w -> w.isNull(Lead::getRemark).or().notLike(Lead::getRemark, keyword));
        }
    }
}
