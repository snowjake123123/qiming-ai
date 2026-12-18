package com.qiming.ai.service;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 报名商城知识块：只输出家长可理解字段，价格受 quotePrice 控制，满班课程不推荐。
 */
class ShopAiKnowledgeTest {

    @Test
    void blockKeepsParentFacingFieldsAndSkipsFullClass() {
        Map<String, Object> catalog = catalog();

        ShopService.AiShopKnowledge knowledge = ShopService.aiKnowledgeFromCatalog(catalog, true, 6);

        assertTrue(knowledge.text().contains("【报名商城在售课程】"));
        assertTrue(knowledge.text().contains("剑桥少儿英语一级"));
        assertTrue(knowledge.text().contains("适合 5-7 岁"));
        assertTrue(knowledge.text().contains("48 课时"));
        assertTrue(knowledge.text().contains("￥3,980.00"));
        assertTrue(knowledge.text().contains("余 3 位"));
        assertTrue(knowledge.text().contains("城东校区"));
        assertTrue(knowledge.text().contains("新生立减 300"));
        // 满班班级不推荐
        assertFalse(knowledge.text().contains("满班班"));
        assertEquals(1, knowledge.courseCount());
        assertEquals(1, knowledge.classCount());
        assertTrue(knowledge.courseNames().contains("剑桥少儿英语一级"));
        assertTrue(knowledge.text().length() <= 1200);
    }

    @Test
    void priceHiddenWhenQuotePriceClosed() {
        ShopService.AiShopKnowledge knowledge = ShopService.aiKnowledgeFromCatalog(catalog(), false, 6);

        assertFalse(knowledge.text().contains("3,980"));
        assertFalse(knowledge.text().contains("新生立减"));
        assertTrue(knowledge.text().contains("费用与课时、班型有关"));
    }

    @Test
    void emptyCatalogReturnsEmptyBlock() {
        Map<String, Object> catalog = new LinkedHashMap<>();
        catalog.put("courses", List.of());
        ShopService.AiShopKnowledge knowledge = ShopService.aiKnowledgeFromCatalog(catalog, true, 6);
        assertEquals(0, knowledge.courseCount());
        assertTrue(knowledge.text().isEmpty());
    }

    private Map<String, Object> catalog() {
        Map<String, Object> course = new LinkedHashMap<>();
        course.put("courseId", 10L);
        course.put("name", "剑桥少儿英语一级");
        course.put("courseName", "剑桥少儿英语一级");
        course.put("category", "启蒙");
        course.put("level", "一级");
        course.put("ageRange", "5-7 岁");
        course.put("lessons", 48);
        course.put("description", "中外教搭班，每周 2 次");
        course.put("price", new BigDecimal("3980"));
        course.put("priceText", "￥3,980.00");

        Map<String, Object> openClass = new LinkedHashMap<>();
        openClass.put("classId", 1L);
        openClass.put("name", "周三班");
        openClass.put("teacherId", 9L);
        openClass.put("teacherName", "王老师");
        openClass.put("scheduleText", "周三 18:30-19:30");
        openClass.put("campusName", "城东校区");
        openClass.put("remaining", 3);
        openClass.put("full", false);
        openClass.put("sessions", List.of());

        Map<String, Object> fullClass = new LinkedHashMap<>(openClass);
        fullClass.put("classId", 2L);
        fullClass.put("name", "满班班");
        fullClass.put("remaining", 0);
        fullClass.put("full", true);

        List<Map<String, Object>> classes = new ArrayList<>();
        classes.add(openClass);
        classes.add(fullClass);
        course.put("classes", classes);

        Map<String, Object> promotion = new LinkedHashMap<>();
        promotion.put("name", "新生立减 300");
        promotion.put("ruleText", "报名立减 300 元");
        course.put("promotions", List.of(promotion));

        Map<String, Object> catalog = new LinkedHashMap<>();
        catalog.put("notice", "报名后老师 24 小时内电话确认");
        catalog.put("courses", List.of(course));
        return catalog;
    }
}
