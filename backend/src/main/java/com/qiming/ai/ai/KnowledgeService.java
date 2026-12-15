package com.qiming.ai.ai;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.entity.KnowledgeItem;
import com.qiming.ai.mapper.KnowledgeItemMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 机构知识库（FAQ）：维护 + 企微 AI 自动回复引用
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class KnowledgeService {

    private final KnowledgeItemMapper mapper;

    private static final int BLOCK_MAX_ITEMS = 20;
    private static final int BLOCK_MAX_CHARS = 1800;

    public List<KnowledgeItem> list(Long orgId, String keyword, String category) {
        LambdaQueryWrapper<KnowledgeItem> wrapper = new LambdaQueryWrapper<KnowledgeItem>()
                .eq(KnowledgeItem::getOrgId, orgId);
        if (keyword != null && !keyword.isBlank()) {
            String kw = keyword.trim();
            wrapper.and(w -> w.like(KnowledgeItem::getQuestion, kw).or().like(KnowledgeItem::getAnswer, kw));
        }
        if (category != null && !category.isBlank()) {
            wrapper.eq(KnowledgeItem::getCategory, category.trim());
        }
        wrapper.orderByAsc(KnowledgeItem::getSortNo).orderByDesc(KnowledgeItem::getId);
        return mapper.selectList(wrapper);
    }

    public KnowledgeItem save(Long orgId, Long userId, KnowledgeItem body) {
        if (body == null || body.getQuestion() == null || body.getQuestion().isBlank()) {
            throw new BizException("请填写家长常问的问题");
        }
        if (body.getAnswer() == null || body.getAnswer().isBlank()) {
            throw new BizException("请填写标准答复");
        }
        String question = body.getQuestion().trim();
        String answer = body.getAnswer().trim();
        if (question.length() > 120) {
            question = question.substring(0, 120);
        }
        if (answer.length() > 1000) {
            answer = answer.substring(0, 1000);
        }
        KnowledgeItem item;
        if (body.getId() == null) {
            item = new KnowledgeItem();
            item.setOrgId(orgId);
            item.setEnabled(body.getEnabled() == null ? 1 : body.getEnabled());
            item.setHitCount(0);
            item.setSortNo(body.getSortNo() == null ? 100 : body.getSortNo());
            item.setCreatedBy(userId);
            item.setCreatedAt(LocalDateTime.now());
        } else {
            item = mapper.selectById(body.getId());
            if (item == null || !orgId.equals(item.getOrgId())) {
                throw new BizException("知识条目不存在");
            }
            if (body.getEnabled() != null) {
                item.setEnabled(body.getEnabled());
            }
            if (body.getSortNo() != null) {
                item.setSortNo(body.getSortNo());
            }
        }
        item.setCategory(body.getCategory() == null || body.getCategory().isBlank()
                ? "其他" : body.getCategory().trim());
        item.setQuestion(question);
        item.setAnswer(answer);
        item.setUpdatedAt(LocalDateTime.now());
        if (item.getId() == null) {
            mapper.insert(item);
        } else {
            mapper.updateById(item);
        }
        return item;
    }

    public KnowledgeItem toggle(Long orgId, Long id) {
        KnowledgeItem item = require(orgId, id);
        item.setEnabled(item.getEnabled() != null && item.getEnabled() == 1 ? 0 : 1);
        item.setUpdatedAt(LocalDateTime.now());
        mapper.updateById(item);
        return item;
    }

    public void delete(Long orgId, Long id) {
        KnowledgeItem item = require(orgId, id);
        mapper.deleteById(item.getId());
    }

    /**
     * 拼成喂给 AI 的知识块，供企微自动回复引用
     */
    public String faqBlock(Long orgId) {
        List<KnowledgeItem> items = mapper.selectList(new LambdaQueryWrapper<KnowledgeItem>()
                .eq(KnowledgeItem::getOrgId, orgId)
                .eq(KnowledgeItem::getEnabled, 1)
                .orderByAsc(KnowledgeItem::getSortNo)
                .orderByDesc(KnowledgeItem::getHitCount)
                .last("limit " + BLOCK_MAX_ITEMS));
        if (items.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder("【常见问题标准答复】\n");
        for (KnowledgeItem item : items) {
            String line = "- 问：" + item.getQuestion() + "\n  答：" + item.getAnswer() + "\n";
            if (sb.length() + line.length() > BLOCK_MAX_CHARS) {
                break;
            }
            sb.append(line);
        }
        return sb.length() > "【常见问题标准答复】\n".length() ? sb.toString() : "";
    }

    /**
     * 家长消息命中 FAQ 时累加热度：用二元词组重合度做轻量匹配，避免纯关键词误判
     */
    public void touchHits(Long orgId, String userText) {
        if (userText == null || userText.isBlank()) {
            return;
        }
        try {
            List<KnowledgeItem> items = mapper.selectList(new LambdaQueryWrapper<KnowledgeItem>()
                    .eq(KnowledgeItem::getOrgId, orgId)
                    .eq(KnowledgeItem::getEnabled, 1)
                    .last("limit 200"));
            for (KnowledgeItem item : items) {
                if (overlap(item.getQuestion(), userText) >= 2) {
                    item.setHitCount((item.getHitCount() == null ? 0 : item.getHitCount()) + 1);
                    mapper.updateById(item);
                }
            }
        } catch (Exception e) {
            log.warn("faq hit count failed: {}", e.getMessage());
        }
    }

    private KnowledgeItem require(Long orgId, Long id) {
        KnowledgeItem item = id == null ? null : mapper.selectById(id);
        if (item == null || !orgId.equals(item.getOrgId())) {
            throw new BizException("知识条目不存在");
        }
        return item;
    }

    private int overlap(String question, String text) {
        Set<String> grams = grams(question);
        if (grams.isEmpty()) {
            return 0;
        }
        Set<String> target = grams(text);
        int hit = 0;
        for (String gram : grams) {
            if (target.contains(gram)) {
                hit++;
            }
        }
        return hit;
    }

    private Set<String> grams(String value) {
        Set<String> grams = new LinkedHashSet<>();
        if (value == null) {
            return grams;
        }
        String clean = value.replaceAll("[\\s，。？！、,.?!:：;；\"'“”‘’()（）\\[\\]【】]", "");
        for (int i = 0; i + 2 <= clean.length(); i++) {
            grams.add(clean.substring(i, i + 2));
        }
        return grams;
    }
}
