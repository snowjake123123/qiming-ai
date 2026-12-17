package com.qiming.ai.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.qiming.ai.ai.AiGateway;
import com.qiming.ai.entity.EduPromotion;
import com.qiming.ai.entity.SysScript;
import com.qiming.ai.mapper.EduPromotionApplyMapper;
import com.qiming.ai.mapper.EduPromotionMapper;
import com.qiming.ai.mapper.SysScriptMapper;
import com.qiming.ai.mapper.SysUserMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * 企微 AI 扩展知识源：销售话术与优惠方案只输出家长可理解的字段，且过滤测试方案
 */
@ExtendWith(MockitoExtension.class)
class AiReplyKnowledgeBlockTest {

    @Mock
    private SysScriptMapper scriptMapper;
    @Mock
    private AiGateway gateway;
    @Mock
    private EduPromotionMapper promotionMapper;
    @Mock
    private EduPromotionApplyMapper applyMapper;
    @Mock
    private SysUserMapper userMapper;

    @Test
    void scriptBlockOnlyKeepsParentFacingFields() {
        SysScript script = new SysScript();
        script.setOrgId(1L);
        script.setCategory("PRICE");
        script.setTitle("家长说太贵了");
        script.setContent("理解您对费用的考虑，我把两种课时包算清楚发您对比。" + "补充说明".repeat(40));
        script.setUseCount(128);
        script.setCreatedBy(7L);
        script.setEnabled(1);
        when(scriptMapper.selectList(any())).thenReturn(List.of(script));
        when(scriptMapper.selectCount(any())).thenReturn(1L);

        ScriptService service = new ScriptService(scriptMapper, gateway, new ObjectMapper());
        String block = service.aiReplyBlock(1L);

        assertTrue(block.contains("【销售话术参考】"));
        assertTrue(block.contains("价格异议"));
        assertTrue(block.contains("家长说太贵了"));
        assertTrue(block.contains("理解您对费用的考虑"));
        // 单条话术超过 120 字要截断，整块不超过 700 字，避免挤占模型上下文
        assertTrue(block.contains("…"));
        assertTrue(block.length() <= 700);
        assertTrue(block.split("\n")[1].length() <= 140);
        assertFalse(block.contains("128"));
        assertFalse(block.contains("7"));
        assertEquals(1L, service.aiReplyCount(1L));
    }

    @Test
    void promotionBlockKeepsNameCourseContentPeriodAndDropsInternalFields() {
        EduPromotion promotion = new EduPromotion();
        promotion.setId(10L);
        promotion.setOrgId(1L);
        promotion.setName("秋季联报优惠");
        promotion.setType(PromotionService.TYPE_FULL_CUT);
        promotion.setThresholdAmount(new BigDecimal("3000"));
        promotion.setDiscountAmount(new BigDecimal("300"));
        promotion.setStatus(PromotionService.STATUS_APPROVED);
        promotion.setStartAt(LocalDateTime.now().minusDays(1));
        promotion.setEndAt(LocalDateTime.now().plusDays(30));
        promotion.setApproverId(9L);
        promotion.setCreatedBy(8L);

        EduPromotion internal = new EduPromotion();
        internal.setId(11L);
        internal.setOrgId(1L);
        internal.setName("【测试】满 1 减 0.1");
        internal.setType(PromotionService.TYPE_FULL_CUT);
        internal.setThresholdAmount(BigDecimal.ONE);
        internal.setDiscountAmount(new BigDecimal("0.1"));
        internal.setStatus(PromotionService.STATUS_APPROVED);
        internal.setEndAt(LocalDateTime.now().plusDays(30));

        when(promotionMapper.selectList(any())).thenReturn(List.of(promotion, internal));
        PromotionService service = new PromotionService(promotionMapper, applyMapper, userMapper);
        String block = service.aiReplyBlock(1L);

        assertTrue(block.contains("【当前优惠方案】"));
        assertTrue(block.contains("秋季联报优惠"));
        assertTrue(block.contains("适用课程：全部课程"));
        assertTrue(block.contains("满 3000 元减 300 元"));
        assertTrue(block.contains("有效期："));
        assertFalse(block.contains("测试"));
        assertFalse(block.contains("审批"));
        assertEquals(1L, service.aiReplyCount(1L));
    }
}
