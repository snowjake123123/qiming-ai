package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qiming.ai.ai.AiGateway;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.Lead;
import com.qiming.ai.entity.Student;
import com.qiming.ai.entity.SysRiskWord;
import com.qiming.ai.entity.SysTodo;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.entity.WecomConversation;
import com.qiming.ai.entity.WecomMessage;
import com.qiming.ai.entity.WecomQualityCheck;
import com.qiming.ai.mapper.LeadMapper;
import com.qiming.ai.mapper.StudentMapper;
import com.qiming.ai.mapper.SysRiskWordMapper;
import com.qiming.ai.mapper.SysUserMapper;
import com.qiming.ai.mapper.WecomConversationMapper;
import com.qiming.ai.mapper.WecomMessageMapper;
import com.qiming.ai.mapper.WecomQualityCheckMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 企微会话 AI 质检：风险词扫描 + AI 服务评分 + 问题跟进
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class QualityService {

    public record RiskDef(String word, String category, String level) {
    }

    public static final List<RiskDef> DEFAULT_RISK_WORDS = List.of(
            new RiskDef("保证提分", "VIOLATION", "HIGH"),
            new RiskDef("包过", "VIOLATION", "HIGH"),
            new RiskDef("百分百", "VIOLATION", "HIGH"),
            new RiskDef("绝对有效", "VIOLATION", "HIGH"),
            new RiskDef("保证效果", "VIOLATION", "HIGH"),
            new RiskDef("全市第一", "VIOLATION", "HIGH"),
            new RiskDef("最便宜", "VIOLATION", "HIGH"),
            new RiskDef("无效退款", "COMPLAINT", "HIGH"),
            new RiskDef("马上退款", "COMPLAINT", "HIGH"),
            new RiskDef("投诉", "COMPLAINT", "HIGH"),
            new RiskDef("举报", "COMPLAINT", "HIGH"),
            new RiskDef("骗子", "COMPLAINT", "HIGH"),
            new RiskDef("骗人", "COMPLAINT", "HIGH"),
            new RiskDef("找律师", "COMPLAINT", "HIGH"),
            new RiskDef("12315", "COMPLAINT", "HIGH"),
            new RiskDef("教育局", "COMPLAINT", "HIGH"),
            new RiskDef("媒体曝光", "COMPLAINT", "HIGH"),
            new RiskDef("差评", "COMPLAINT", "MEDIUM"),
            new RiskDef("太贵", "PRICE", "MEDIUM"),
            new RiskDef("便宜点", "PRICE", "MEDIUM"),
            new RiskDef("再考虑", "OBJECTION", "MEDIUM"),
            new RiskDef("没时间", "OBJECTION", "MEDIUM"),
            new RiskDef("别家", "OBJECTION", "MEDIUM"),
            new RiskDef("对比一下", "OBJECTION", "MEDIUM"),
            new RiskDef("不满意", "OBJECTION", "MEDIUM"),
            new RiskDef("孩子不喜欢", "OBJECTION", "LOW"),
            new RiskDef("没效果", "OBJECTION", "LOW"),
            new RiskDef("换老师", "OBJECTION", "LOW"),
            new RiskDef("退费", "COMPLAINT", "LOW")
    );

    private final SysRiskWordMapper riskWordMapper;
    private final WecomQualityCheckMapper checkMapper;
    private final WecomConversationMapper conversationMapper;
    private final WecomMessageMapper messageMapper;
    private final SysUserMapper userMapper;
    private final LeadMapper leadMapper;
    private final StudentMapper studentMapper;
    private final TodoService todoService;
    private final AiGateway gateway;
    private final ObjectMapper objectMapper;
    private final ScopeService scopeService;
    private final com.qiming.ai.wecom.WecomReadService readService;

    // ---------------- 风险词 ----------------

    public List<Map<String, Object>> riskWords() {
        Long orgId = UserContext.orgId();
        ensureRiskWords(orgId);
        return riskWordMapper.selectList(new LambdaQueryWrapper<SysRiskWord>()
                        .eq(SysRiskWord::getOrgId, orgId)
                        .orderByAsc(SysRiskWord::getLevel)
                        .orderByDesc(SysRiskWord::getId))
                .stream().map(this::riskWordView).toList();
    }

    private void ensureRiskWords(Long orgId) {
        Long count = riskWordMapper.selectCount(new LambdaQueryWrapper<SysRiskWord>()
                .eq(SysRiskWord::getOrgId, orgId));
        if (count != null && count > 0) {
            return;
        }
        for (RiskDef def : DEFAULT_RISK_WORDS) {
            SysRiskWord word = new SysRiskWord();
            word.setOrgId(orgId);
            word.setWord(def.word());
            word.setCategory(def.category());
            word.setLevel(def.level());
            word.setAction("HIGH".equals(def.level()) ? "BLOCK" : "WARN");
            word.setEnabled(1);
            word.setCreatedAt(LocalDateTime.now());
            try {
                riskWordMapper.insert(word);
            } catch (Exception e) {
                log.debug("risk word init skipped: {}", e.getMessage());
            }
        }
    }

    public Map<String, Object> saveRiskWord(Map<String, Object> body) {
        Long orgId = UserContext.orgId();
        String word = text(body.get("word"));
        if (word.isBlank()) {
            throw new BizException("请填写风险词");
        }
        Long id = body.get("id") == null || String.valueOf(body.get("id")).isBlank()
                ? null : Long.valueOf(String.valueOf(body.get("id")));
        SysRiskWord row;
        if (id == null) {
            // 同一个词只保留一条，避免重复配置导致质检重复扣分
            SysRiskWord exists = riskWordMapper.selectOne(new LambdaQueryWrapper<SysRiskWord>()
                    .eq(SysRiskWord::getOrgId, orgId)
                    .eq(SysRiskWord::getWord, word)
                    .last("limit 1"));
            if (exists != null) {
                row = exists;
                id = exists.getId();
            } else {
                row = new SysRiskWord();
                row.setOrgId(orgId);
                row.setEnabled(1);
                row.setCreatedAt(LocalDateTime.now());
            }
        } else {
            row = riskWordMapper.selectById(id);
            if (row == null || !Objects.equals(row.getOrgId(), orgId)) {
                throw new BizException("风险词不存在");
            }
        }
        row.setWord(word.length() > 60 ? word.substring(0, 60) : word);
        row.setCategory(normalizeCategory(text(body.get("category"))));
        row.setLevel(normalizeLevel(text(body.get("level"))));
        row.setAction("BLOCK".equalsIgnoreCase(text(body.get("action"))) ? "BLOCK" : "WARN");
        if (body.get("enabled") != null) {
            row.setEnabled(Boolean.FALSE.equals(body.get("enabled"))
                    || "0".equals(String.valueOf(body.get("enabled"))) ? 0 : 1);
        }
        if (id == null) {
            riskWordMapper.insert(row);
        } else {
            riskWordMapper.updateById(row);
        }
        return riskWordView(row);
    }

    public void deleteRiskWord(Long id) {
        SysRiskWord row = riskWordMapper.selectById(id);
        if (row == null || !Objects.equals(row.getOrgId(), UserContext.orgId())) {
            throw new BizException("风险词不存在");
        }
        riskWordMapper.deleteById(id);
    }

    private Map<String, Object> riskWordView(SysRiskWord word) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", word.getId());
        view.put("word", word.getWord());
        view.put("category", word.getCategory());
        view.put("level", word.getLevel());
        view.put("action", word.getAction());
        view.put("enabled", word.getEnabled() == null || word.getEnabled() == 1);
        return view;
    }

    // ---------------- 发送前拦截与入站预警 ----------------

    /**
     * 发送前预检：命中 BLOCK 风险词直接判为不合规，命中 WARN 风险词给出提醒
     */
    public Map<String, Object> precheck(Long orgId, String content) {
        List<Map<String, Object>> risks = scanRisks(enabledWords(orgId), safe(content));
        List<Map<String, Object>> blocks = risks.stream()
                .filter(risk -> "BLOCK".equalsIgnoreCase(String.valueOf(risk.get("action"))))
                .toList();
        List<Map<String, Object>> warns = risks.stream()
                .filter(risk -> !"BLOCK".equalsIgnoreCase(String.valueOf(risk.get("action"))))
                .toList();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("blocked", !blocks.isEmpty());
        result.put("riskWords", risks);
        result.put("blockWords", blocks.stream().map(risk -> risk.get("word")).toList());
        result.put("warnWords", warns.stream().map(risk -> risk.get("word")).toList());
        if (!blocks.isEmpty()) {
            result.put("message", "消息包含风险词「" + joinWords(blocks) + "」，请改为合规表述后再发送");
        } else if (!warns.isEmpty()) {
            result.put("message", "包含需留意的表述：" + joinWords(warns) + "，建议换成更稳妥的说法");
        } else {
            result.put("message", "未发现风险词");
        }
        return result;
    }

    /**
     * 人工发送前调用：命中 BLOCK 风险词直接拦截
     */
    public void blockIfRisky(Long orgId, String content) {
        Map<String, Object> result = precheck(orgId, content);
        if (Boolean.TRUE.equals(result.get("blocked"))) {
            throw new BizException(400, String.valueOf(result.get("message")));
        }
    }

    /**
     * AI 自动回复发送前判断，命中 BLOCK 风险词则丢弃这条回复
     */
    public boolean isBlocked(Long orgId, String content) {
        return Boolean.TRUE.equals(precheck(orgId, content).get("blocked"));
    }

    /**
     * 入站消息实时预警：命中 HIGH 风险词时给线索负责人生成一条待办，便于马上安抚
     */
    public void alertIncoming(Long orgId, String externalUserId, String content, LocalDateTime sendTime) {
        if (orgId == null || !notBlank(externalUserId) || !notBlank(content)) {
            return;
        }
        if (sendTime != null && sendTime.isBefore(LocalDateTime.now().minusHours(24))) {
            return;
        }
        try {
            List<Map<String, Object>> highs = scanRisks(enabledWords(orgId), content).stream()
                    .filter(risk -> "HIGH".equals(String.valueOf(risk.get("level"))))
                    .toList();
            if (highs.isEmpty()) {
                return;
            }
            WecomConversation conversation = findConversation(orgId, externalUserId, null);
            Lead lead = leadMapper.selectOne(new LambdaQueryWrapper<Lead>()
                    .eq(Lead::getOrgId, orgId)
                    .eq(Lead::getDeleted, 0)
                    .eq(Lead::getExternalUserId, externalUserId)
                    .last("limit 1"));
            Long assignee = lead != null && lead.getOwnerId() != null ? lead.getOwnerId() : bossId(orgId);
            Long refId = conversation != null ? conversation.getId()
                    : (long) Math.abs(safe(externalUserId).hashCode());
            String customer = conversation == null || !notBlank(conversation.getNickname())
                    ? externalUserId : conversation.getNickname();
            String words = joinWords(highs);
            todoService.upsertPending(orgId, null, "QUALITY_RISK_ALERT",
                    "风险预警：" + customer + " 提到「" + words + "」",
                    "家长最新消息命中高风险词「" + words + "」，请尽快联系家长安抚并记录处理结果。原话："
                            + clip(safe(content), 200),
                    "WECOM_RISK", refId, assignee, LocalDateTime.now().plusHours(4));
        } catch (Exception e) {
            log.warn("incoming risk alert failed: {}", e.getMessage());
        }
    }

    private List<SysRiskWord> enabledWords(Long orgId) {
        List<SysRiskWord> words = riskWordMapper.selectList(new LambdaQueryWrapper<SysRiskWord>()
                .eq(SysRiskWord::getOrgId, orgId)
                .eq(SysRiskWord::getEnabled, 1));
        if (words.isEmpty()) {
            ensureRiskWords(orgId);
            words = riskWordMapper.selectList(new LambdaQueryWrapper<SysRiskWord>()
                    .eq(SysRiskWord::getOrgId, orgId)
                    .eq(SysRiskWord::getEnabled, 1));
        }
        return words;
    }

    private String joinWords(List<Map<String, Object>> risks) {
        return risks.stream()
                .map(risk -> safe(String.valueOf(risk.get("word"))))
                .filter(word -> !word.isBlank())
                .distinct()
                .collect(Collectors.joining("、"));
    }

    private boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    // ---------------- 质检 ----------------

    public Map<String, Object> check(Long orgId, Long userId, String externalUserId,
                                     String openKfId, boolean useAi) {
        if (externalUserId == null || externalUserId.isBlank()) {
            throw new BizException("请选择要质检的会话");
        }
        WecomConversation conversation = findConversation(orgId, externalUserId, openKfId);
        List<WecomMessage> messages = messages(orgId, externalUserId, openKfId);
        if (messages.isEmpty()) {
            throw new BizException("该会话还没有消息，暂时无法质检");
        }
        List<SysRiskWord> words = riskWordMapper.selectList(new LambdaQueryWrapper<SysRiskWord>()
                .eq(SysRiskWord::getOrgId, orgId)
                .eq(SysRiskWord::getEnabled, 1));
        if (words.isEmpty()) {
            ensureRiskWords(orgId);
            words = riskWordMapper.selectList(new LambdaQueryWrapper<SysRiskWord>()
                    .eq(SysRiskWord::getOrgId, orgId).eq(SysRiskWord::getEnabled, 1));
        }

        int inbound = 0;
        int outbound = 0;
        WecomMessage lastInbound = null;
        StringBuilder transcript = new StringBuilder();
        for (WecomMessage message : messages) {
            boolean fromParent = "IN".equalsIgnoreCase(message.getDirection());
            if (fromParent) {
                inbound++;
                lastInbound = message;
            } else {
                outbound++;
            }
            String line = (fromParent ? "家长：" : "我方：") + safe(message.getContent());
            transcript.append(line).append('\n');
        }
        String fullText = transcript.toString();
        if (fullText.length() > 4000) {
            fullText = fullText.substring(fullText.length() - 4000);
        }

        List<Map<String, Object>> risks = scanRisks(words, transcript.toString());
        // 质检发现家长侧高风险诉求时，同步生成一条风险预警待办，避免质检完没人跟进
        boolean highRisk = risks.stream().anyMatch(risk -> "HIGH".equals(risk.get("level")));
        if (highRisk && lastInbound != null) {
            alertIncoming(orgId, externalUserId, lastInbound.getContent(), lastInbound.getSendTime());
        }
        List<String> issues = new ArrayList<>();
        int penalty = 0;
        for (Map<String, Object> risk : risks) {
            String level = String.valueOf(risk.get("level"));
            penalty += "HIGH".equals(level) ? 15 : "MEDIUM".equals(level) ? 8 : 4;
        }
        penalty = Math.min(penalty, 45);
        if (risks.stream().anyMatch(risk -> "HIGH".equals(risk.get("level")))) {
            issues.add("出现违规承诺或投诉维权类风险词，需立即纠正并统一话术");
        }
        if (inbound > 0 && outbound == 0) {
            penalty += 25;
            issues.add("家长消息尚未回复");
        } else if ("IN".equalsIgnoreCase(messages.get(messages.size() - 1).getDirection())) {
            penalty += 10;
            issues.add("最后一条家长消息还没有回复");
        }
        if (outbound > 0 && inbound > outbound * 3) {
            issues.add("家长消息明显多于我方回复，沟通主动性不足");
        }
        int ruleScore = Math.max(0, 100 - penalty);

        String summary = "共 " + messages.size() + " 条消息（家长 " + inbound + " 条 / 我方 " + outbound
                + " 条），命中风险词 " + risks.size() + " 个。";
        List<String> suggestions = defaultSuggestions(risks, inbound, outbound);
        String nextAction = outbound == 0 ? "今天就家长的问题给出一条明确回复"
                : risks.isEmpty() ? "保持当前节奏，补充一条孩子学习反馈" : "先致歉并纠正风险表述，再给出解决方案";
        int finalScore = ruleScore;
        String source = "RULE";

        if (useAi) {
            Map<String, Object> fallback = new LinkedHashMap<>();
            fallback.put("score", ruleScore);
            fallback.put("grade", grade(ruleScore));
            fallback.put("summary", summary);
            fallback.put("issues", issues);
            fallback.put("suggestions", suggestions);
            fallback.put("nextAction", nextAction);
            try {
                AiGateway.AiText ai = gateway.chat("quality_check",
                        "你是教培机构客服质检主管。检查招生顾问与家长的企业微信会话，只输出 JSON，不要代码块。字段："
                                + "score(0-100 整数)、grade(A/B/C/D)、summary(80字内概括沟通质量与家长诉求)、"
                                + "issues(字符串数组，指出违规承诺、长时间未回复、态度问题、需求未回应等，没有就空数组)、"
                                + "suggestions(字符串数组，3条可直接执行的改进建议)、nextAction(一句话下一步动作)。"
                                + "重点检查：是否违规承诺提分/包过、是否不耐烦或推诿、是否回复家长问题、是否主动同步孩子情况。"
                                + "不得编造会话中没有的信息。",
                        fullText, objectMapper.valueToTree(fallback).toString());
                Map<String, Object> parsed = parseJson(ai.content());
                if (!parsed.isEmpty()) {
                    int aiScore = intOf(parsed.get("score"), ruleScore);
                    aiScore = Math.max(0, Math.min(100, aiScore));
                    boolean model = "MODEL".equals(ai.source());
                    finalScore = model ? (int) Math.round(ruleScore * 0.4 + aiScore * 0.6) : ruleScore;
                    source = model ? "AI" : "RULE";
                    summary = textOf(parsed.get("summary"), summary);
                    List<String> aiIssues = stringList(parsed.get("issues"));
                    for (String issue : aiIssues) {
                        if (!issues.contains(issue)) {
                            issues.add(issue);
                        }
                    }
                    List<String> aiSuggestions = stringList(parsed.get("suggestions"));
                    if (!aiSuggestions.isEmpty()) {
                        suggestions = aiSuggestions;
                    }
                    nextAction = textOf(parsed.get("nextAction"), nextAction);
                }
            } catch (Exception e) {
                log.warn("quality ai check failed, fallback to rule: {}", e.getMessage());
            }
        }

        WecomQualityCheck row = new WecomQualityCheck();
        row.setOrgId(orgId);
        row.setExternalUserId(externalUserId);
        row.setOpenKfId(openKfId);
        row.setCustomerName(conversation == null ? null : conversation.getNickname());
        row.setScore(finalScore);
        row.setGrade(grade(finalScore));
        row.setRiskJson(writeJson(risks));
        row.setIssuesJson(writeJson(issues));
        row.setSuggestionsJson(writeJson(suggestions));
        row.setSummary(clip(summary, 1000));
        row.setNextAction(clip(nextAction, 300));
        row.setMessageCount(messages.size());
        row.setSource(source);
        row.setCheckedBy(userId);
        row.setCheckedAt(LocalDateTime.now());
        checkMapper.insert(row);
        return view(row);
    }

    private List<Map<String, Object>> scanRisks(List<SysRiskWord> words, String text) {
        String content = text == null ? "" : text.toLowerCase();
        List<Map<String, Object>> risks = new ArrayList<>();
        for (SysRiskWord word : words) {
            String target = safe(word.getWord()).toLowerCase();
            if (target.isEmpty()) {
                continue;
            }
            int count = countOccurrences(content, target);
            if (count <= 0) {
                continue;
            }
            Map<String, Object> risk = new LinkedHashMap<>();
            risk.put("word", word.getWord());
            risk.put("level", word.getLevel() == null ? "LOW" : word.getLevel());
            risk.put("category", word.getCategory());
            risk.put("count", count);
            risk.put("action", word.getAction());
            risks.add(risk);
        }
        risks.sort((a, b) -> rank(b.get("level")) - rank(a.get("level")));
        return risks;
    }

    private int rank(Object level) {
        if ("HIGH".equals(level)) {
            return 2;
        }
        return "MEDIUM".equals(level) ? 1 : 0;
    }

    private int countOccurrences(String content, String target) {
        int count = 0;
        int index = content.indexOf(target);
        while (index >= 0) {
            count++;
            index = content.indexOf(target, index + target.length());
        }
        return count;
    }

    private List<String> defaultSuggestions(List<Map<String, Object>> risks, int inbound, int outbound) {
        List<String> list = new ArrayList<>();
        if (!risks.isEmpty()) {
            list.add("撤回或纠正风险表述，改用「按学习计划逐步提升」这类可兑现的说法");
        }
        if (inbound > 0 && outbound == 0) {
            list.add("先在 2 小时内回复家长，确认孩子情况并给出具体下一步");
        }
        if (risks.isEmpty()) {
            list.add("继续按「同步孩子表现—给出建议—约定下一步」三步沟通");
        } else {
            list.add("用话术库里的价格 / 效果异议话术统一回复，避免临场发挥");
        }
        list.add("沟通结束后在系统里登记家长诉求，方便下次跟进");
        return list;
    }

    // ---------------- 列表与统计 ----------------

    public List<Map<String, Object>> list() {
        Long orgId = UserContext.orgId();
        // 招生顾问只看自己负责客户的质检记录，校长/平台管理员看全部
        Set<String> visible = scopeService.visibleWecomExternalUserIds();
        List<WecomQualityCheck> rows = checkMapper.selectList(new LambdaQueryWrapper<WecomQualityCheck>()
                        .eq(WecomQualityCheck::getOrgId, orgId)
                        .orderByDesc(WecomQualityCheck::getId)
                        .last("limit 200")).stream()
                .filter(row -> visible == null || visible.contains(row.getExternalUserId()))
                .toList();
        Map<String, WecomConversation> conversations = conversations(orgId);
        Map<String, WecomQualityCheck> latest = new LinkedHashMap<>();
        for (WecomQualityCheck row : rows) {
            latest.putIfAbsent(key(row.getExternalUserId(), row.getOpenKfId()), row);
        }
        // 未读按当前登录人的已读水位实时算，与企微会话列表同一口径
        Set<String> externalIds = latest.values().stream()
                .map(WecomQualityCheck::getExternalUserId)
                .filter(id -> id != null && !id.isBlank())
                .collect(Collectors.toCollection(LinkedHashSet::new));
        Map<String, Integer> unread = readService.unreadByCustomer(orgId, UserContext.userId(), externalIds);
        return latest.values().stream().map(row -> {
            Map<String, Object> view = view(row);
            WecomConversation conversation = conversations.get(row.getExternalUserId());
            view.put("nickname", conversation == null ? row.getCustomerName() : conversation.getNickname());
            view.put("lastMessage", conversation == null ? null : conversation.getLastMessage());
            view.put("lastMessageTime", conversation == null ? null : conversation.getLastMessageTime());
            view.put("unread", unread.getOrDefault(row.getExternalUserId(), 0));
            return view;
        }).toList();
    }

    public Map<String, Object> stats() {
        Long orgId = UserContext.orgId();
        LocalDateTime since = LocalDate.now().minusDays(6).atStartOfDay();
        // 与列表、批量质检保持同一口径：招生顾问只统计自己负责的客户
        Set<String> visible = scopeService.visibleWecomExternalUserIds();
        List<WecomQualityCheck> rows = checkMapper.selectList(new LambdaQueryWrapper<WecomQualityCheck>()
                        .eq(WecomQualityCheck::getOrgId, orgId)
                        .ge(WecomQualityCheck::getCheckedAt, since)
                        .orderByDesc(WecomQualityCheck::getId)
                        .last("limit 500")).stream()
                .filter(row -> visible == null || visible.contains(row.getExternalUserId()))
                .toList();
        Map<String, WecomQualityCheck> latest = new LinkedHashMap<>();
        int gradeA = 0;
        int gradeB = 0;
        int gradeC = 0;
        int gradeD = 0;
        int totalScore = 0;
        int riskConversations = 0;
        Map<String, Integer> wordCounts = new LinkedHashMap<>();
        for (WecomQualityCheck row : rows) {
            latest.putIfAbsent(key(row.getExternalUserId(), row.getOpenKfId()), row);
        }
        for (WecomQualityCheck row : latest.values()) {
            totalScore += row.getScore() == null ? 0 : row.getScore();
            String grade = row.getGrade();
            if ("A".equals(grade)) gradeA++;
            else if ("B".equals(grade)) gradeB++;
            else if ("C".equals(grade)) gradeC++;
            else gradeD++;
            List<Map<String, Object>> risks = parseList(row.getRiskJson());
            if (!risks.isEmpty()) {
                riskConversations++;
                for (Map<String, Object> risk : risks) {
                    String word = String.valueOf(risk.get("word"));
                    wordCounts.merge(word, 1, Integer::sum);
                }
            }
        }
        Map<String, Object> trend = new LinkedHashMap<>();
        DateTimeFormatter fmt = DateTimeFormatter.ofPattern("MM-dd");
        Map<String, int[]> buckets = new LinkedHashMap<>();
        for (int i = 6; i >= 0; i--) {
            buckets.put(LocalDate.now().minusDays(i).format(fmt), new int[2]);
        }
        for (WecomQualityCheck row : rows) {
            if (row.getCheckedAt() == null) {
                continue;
            }
            String label = row.getCheckedAt().toLocalDate().format(fmt);
            int[] bucket = buckets.get(label);
            if (bucket != null) {
                bucket[0] += row.getScore() == null ? 0 : row.getScore();
                bucket[1]++;
            }
        }
        List<Map<String, Object>> labels = new ArrayList<>();
        List<Integer> values = new ArrayList<>();
        buckets.forEach((label, bucket) -> {
            labels.add(Map.<String, Object>of("label", label));
            values.add(bucket[1] == 0 ? 0 : Math.round(bucket[0] * 1f / bucket[1]));
        });
        trend.put("labels", labels);
        trend.put("values", values);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("checked", latest.size());
        result.put("averageScore", latest.isEmpty() ? 0 : Math.round(totalScore * 1f / latest.size()));
        result.put("riskConversations", riskConversations);
        result.put("grade", Map.of("A", gradeA, "B", gradeB, "C", gradeC, "D", gradeD));
        result.put("topRiskWords", wordCounts.entrySet().stream()
                .sorted((a, b) -> b.getValue() - a.getValue())
                .limit(8)
                .map(entry -> Map.of("word", entry.getKey(), "count", entry.getValue()))
                .toList());
        result.put("trend", trend);
        result.put("totalChecks", rows.size());
        return result;
    }

    public Map<String, Object> detail(Long id) {
        WecomQualityCheck row = require(id);
        Map<String, Object> view = view(row);
        WecomConversation conversation = findConversation(row.getOrgId(), row.getExternalUserId(), row.getOpenKfId());
        view.put("nickname", conversation == null ? row.getCustomerName() : conversation.getNickname());
        view.put("lastMessage", conversation == null ? null : conversation.getLastMessage());
        Map<String, Object> assignee = resolveTodoAssignee(row.getOrgId(), conversation, row.getExternalUserId());
        view.put("todoAssigneeId", assignee.get("id"));
        view.put("todoAssigneeName", assignee.get("name"));
        view.put("todoAssigneeReason", assignee.get("reason"));
        return view;
    }

    public Map<String, Object> createTodo(Long id, String content) {
        Long orgId = UserContext.orgId();
        WecomQualityCheck row = require(id);
        WecomConversation conversation = findConversation(orgId, row.getExternalUserId(), row.getOpenKfId());
        Map<String, Object> resolved = resolveTodoAssignee(orgId, conversation, row.getExternalUserId());
        Long assignee = (Long) resolved.get("id");
        String assigneeName = safe(String.valueOf(resolved.getOrDefault("name", "")));
        String assigneeReason = safe(String.valueOf(resolved.getOrDefault("reason", "")));
        String customer = conversation == null ? row.getCustomerName() : conversation.getNickname();
        String title = "质检跟进：" + (customer == null || customer.isBlank() ? "企微客户" : customer);
        String detail = content != null && !content.isBlank() ? content
                : "质检得分 " + row.getScore() + "（" + row.getGrade() + "）。"
                + (row.getNextAction() == null ? "" : "下一步：" + row.getNextAction());
        SysTodo todo = todoService.createIfAbsent(orgId, null, "QUALITY_FOLLOW", title, detail,
                "WECOM_QUALITY", row.getId(), assignee, LocalDateTime.now().plusDays(1));
        // 历史待办可能当时没解析到线索负责人（兜底给了校长）或线索换过负责人，重新生成时同步为当前负责人
        if (todo != null && assignee != null && !Objects.equals(todo.getAssigneeId(), assignee)) {
            todoService.reassign(todo.getId(), assignee);
            todo.setAssigneeId(assignee);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("created", true);
        result.put("todoId", todo == null ? null : todo.getId());
        result.put("assigneeId", assignee);
        result.put("assigneeName", assigneeName);
        result.put("assigneeReason", assigneeReason);
        result.put("dueAt", todo == null ? null : todo.getDueAt());
        result.put("qualityId", row.getId());
        return result;
    }

    /**
     * 质检待办的负责人：优先线索负责人，其次会话当前坐席 / 学员负责人，最后兜底校长
     */
    private Map<String, Object> resolveTodoAssignee(Long orgId, WecomConversation conversation, String externalUserId) {
        Long assigneeId = null;
        String reason = "";
        if (externalUserId != null && !externalUserId.isBlank()) {
            Lead lead = leadMapper.selectOne(new LambdaQueryWrapper<Lead>()
                    .eq(Lead::getOrgId, orgId)
                    .eq(Lead::getDeleted, 0)
                    .eq(Lead::getExternalUserId, externalUserId)
                    .last("limit 1"));
            if (lead != null && activeUser(lead.getOwnerId()) != null) {
                assigneeId = lead.getOwnerId();
                reason = "线索负责人";
            }
        }
        if (assigneeId == null && conversation != null && activeUser(conversation.getAssignedAgentId()) != null) {
            assigneeId = conversation.getAssignedAgentId();
            reason = "会话当前坐席";
        }
        if (assigneeId == null && externalUserId != null && !externalUserId.isBlank()) {
            Student student = studentMapper.selectOne(new LambdaQueryWrapper<Student>()
                    .eq(Student::getOrgId, orgId)
                    .eq(Student::getWecomExternalUserId, externalUserId)
                    .last("limit 1"));
            if (student != null && activeUser(student.getOwnerId()) != null) {
                assigneeId = student.getOwnerId();
                reason = "学员负责人";
            }
        }
        if (assigneeId == null) {
            assigneeId = bossId(orgId);
            reason = "校长兜底";
        }
        SysUser user = assigneeId == null ? null : userMapper.selectById(assigneeId);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", assigneeId);
        result.put("name", user == null || user.getName() == null ? "" : user.getName());
        result.put("reason", reason);
        return result;
    }

    private SysUser activeUser(Long userId) {
        if (userId == null) {
            return null;
        }
        SysUser user = userMapper.selectById(userId);
        return user != null && "ACTIVE".equals(user.getStatus()) ? user : null;
    }

    /**
     * 质检推荐话术：结合本次真实会话、命中风险词与质检结论，由 AI 生成针对性跟进话术（失败时用质检结论兜底）
     */
    public Map<String, Object> suggestReplies(Long id) {
        WecomQualityCheck row = require(id);
        WecomConversation conversation = findConversation(row.getOrgId(), row.getExternalUserId(), row.getOpenKfId());
        List<WecomMessage> messages = messages(row.getOrgId(), row.getExternalUserId(), row.getOpenKfId());
        String customer = conversation != null && conversation.getNickname() != null && !conversation.getNickname().isBlank()
                ? conversation.getNickname()
                : (row.getCustomerName() == null || row.getCustomerName().isBlank() ? "家长" : row.getCustomerName());
        StringBuilder transcript = new StringBuilder();
        for (WecomMessage message : messages) {
            String who = "IN".equalsIgnoreCase(message.getDirection()) ? "家长" : "我方";
            transcript.append(who).append("：").append(contentOf(message)).append('\n');
        }
        String conversationText = transcript.toString();
        if (conversationText.length() > 3200) {
            conversationText = conversationText.substring(conversationText.length() - 3200);
        }
        String riskText = parseList(row.getRiskJson()).stream()
                .map(risk -> text(risk.get("word")))
                .filter(word -> !word.isBlank())
                .distinct()
                .collect(Collectors.joining("、"));
        String issueText = String.join("；", jsonTexts(row.getIssuesJson()));
        String nextAction = safe(row.getNextAction());
        List<Map<String, Object>> fallback = fallbackReplies(row, customer, riskText, issueText, nextAction);

        Map<String, Object> result = new LinkedHashMap<>();
        List<Map<String, Object>> items = fallback;
        String source = "FALLBACK";
        try {
            Map<String, Object> fallbackRoot = new LinkedHashMap<>();
            fallbackRoot.put("items", fallback);
            String facts = "客户：" + customer
                    + "\n质检得分：" + row.getScore() + "（" + row.getGrade() + "）"
                    + "\n质检摘要：" + safe(row.getSummary())
                    + "\n命中风险词：" + (riskText.isBlank() ? "无" : riskText)
                    + "\n问题：" + (issueText.isBlank() ? "无" : issueText)
                    + "\n改进建议：" + String.join("；", jsonTexts(row.getSuggestionsJson()))
                    + "\n下一步：" + (nextAction.isBlank() ? "无" : nextAction)
                    + "\n【真实会话记录】\n" + (conversationText.isBlank() ? "（暂无消息）" : conversationText);
            AiGateway.AiText ai = gateway.chat("quality_reply",
                    "你是教培机构客服主管，正在根据真实企微会话与质检结果，帮助顾问挽回家长信任。只输出 JSON，不要代码块。"
                            + "字段：items(数组，3 条话术)。每条对象包含：title(12 字内，说明解决什么问题，如「致歉安抚」「解释处理方案」「约定电话」)、"
                            + "content(60-160 字中文，可直接发给家长，有称呼、口语化、紧扣本次会话里家长的具体问题与情绪，并给出明确下一步或时间点)。"
                            + "要求：先回应家长最关心的具体问题与情绪；投诉维权类先真诚致歉并说明马上核实处理，不推诿；"
                            + "不得承诺提分/包过/最/保证效果，不得编造会话里没有的事实、金额或处理结果；不要输出通用模板。",
                    "【依据】\n" + facts,
                    objectMapper.valueToTree(fallbackRoot).toString());
            Map<String, Object> parsed = parseJson(ai.content());
            List<Map<String, Object>> aiItems = normalizeReplyItems(parsed.get("items"));
            if (!aiItems.isEmpty()) {
                items = aiItems;
                source = "MODEL".equals(ai.source()) ? "MODEL" : "FALLBACK";
            }
        } catch (Exception e) {
            log.warn("quality suggest replies failed, fallback: {}", e.getMessage());
        }
        result.put("items", items);
        result.put("source", source);
        result.put("qualityId", row.getId());
        return result;
    }

    private List<Map<String, Object>> fallbackReplies(WecomQualityCheck row, String customer, String riskText,
                                                       String issueText, String nextAction) {
        String name = customer == null || customer.isBlank() ? "家长" : customer;
        String step = nextAction == null || nextAction.isBlank() ? "马上核实情况并给您明确答复" : nextAction;
        String riskLine = riskText == null || riskText.isBlank() ? "" : "关于您提到的「" + riskText + "」，";
        List<Map<String, Object>> items = new ArrayList<>();
        Map<String, Object> first = new LinkedHashMap<>();
        first.put("title", "致歉安抚");
        first.put("content", name + "您好，非常抱歉这次沟通让您感到不安。" + riskLine
                + "我已经把您反馈的问题记录下来，" + step + "，今天内给您一个明确的处理答复。");
        items.add(first);
        Map<String, Object> second = new LinkedHashMap<>();
        second.put("title", "回应具体问题");
        second.put("content", name + "，您关心的点我这边逐条记下了：" + (issueText == null || issueText.isBlank() ? step : issueText)
                + "。我们不会推诿，会先把事实和孩子的实际情况核实清楚，再给您可执行的改进安排。");
        items.add(second);
        Map<String, Object> third = new LinkedHashMap<>();
        third.put("title", "约定下一步");
        third.put("content", name + "，为了把问题解决好、也不耽误孩子，我想和您约个方便的时间电话细聊，"
                + "把您关心的点和处理方案逐条确认。您看今天下午或明天上午哪个时间方便？");
        items.add(third);
        return items;
    }

    private List<Map<String, Object>> normalizeReplyItems(Object raw) {
        List<Map<String, Object>> items = new ArrayList<>();
        if (raw instanceof List<?> list) {
            for (Object element : list) {
                if (element instanceof Map<?, ?> map) {
                    String title = text(map.get("title"));
                    Object contentObj = map.get("content") != null ? map.get("content") : map.get("text");
                    String content = text(contentObj);
                    if (!content.isBlank()) {
                        Map<String, Object> row = new LinkedHashMap<>();
                        row.put("title", title.isBlank() ? "推荐话术" : title);
                        row.put("content", content);
                        items.add(row);
                    }
                } else {
                    String content = text(element);
                    if (!content.isBlank()) {
                        Map<String, Object> row = new LinkedHashMap<>();
                        row.put("title", "推荐话术");
                        row.put("content", content);
                        items.add(row);
                    }
                }
            }
        }
        return items;
    }

    /**
     * 解析 JSON 字符串数组（兼容 AI 返回对象数组，取 issue/content/text 字段）
     */
    private List<String> jsonTexts(String json) {
        List<String> result = new ArrayList<>();
        if (json == null || json.isBlank()) {
            return result;
        }
        try {
            List<?> raw = objectMapper.readValue(json, new TypeReference<List<Object>>() {
            });
            for (Object item : raw) {
                if (item instanceof Map<?, ?> map) {
                    Object value = map.get("issue") != null ? map.get("issue")
                            : map.get("content") != null ? map.get("content") : map.get("text");
                    String valueText = text(value);
                    if (!valueText.isBlank()) {
                        result.add(valueText);
                    }
                } else {
                    String valueText = text(item);
                    if (!valueText.isBlank()) {
                        result.add(valueText);
                    }
                }
            }
        } catch (Exception ignored) {
            // 非法 JSON 按空数组处理
        }
        return result;
    }

    private String contentOf(WecomMessage message) {
        if (message.getContent() != null && !message.getContent().isBlank()) {
            return message.getContent();
        }
        String type = message.getMsgType() == null ? "text" : message.getMsgType();
        return switch (type) {
            case "image" -> "[图片]";
            case "voice" -> "[语音]";
            case "video" -> "[视频]";
            case "file" -> "[文件]";
            case "link" -> "[链接]";
            default -> "[消息]";
        };
    }

    private Long bossId(Long orgId) {
        SysUser boss = userMapper.selectOne(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getOrgId, orgId)
                .eq(SysUser::getRole, "BOSS")
                .eq(SysUser::getStatus, "ACTIVE")
                .orderByAsc(SysUser::getId)
                .last("limit 1"));
        return boss == null ? null : boss.getId();
    }

    private WecomQualityCheck require(Long id) {
        WecomQualityCheck row = checkMapper.selectById(id);
        if (row == null || !Objects.equals(row.getOrgId(), UserContext.orgId())) {
            throw new BizException("质检记录不存在");
        }
        Set<String> visible = scopeService.visibleWecomExternalUserIds();
        if (visible != null && !visible.contains(row.getExternalUserId())) {
            throw new BizException(403, "只能查看自己负责客户的质检记录");
        }
        return row;
    }

    private WecomConversation findConversation(Long orgId, String externalUserId, String openKfId) {
        LambdaQueryWrapper<WecomConversation> query = new LambdaQueryWrapper<WecomConversation>()
                .eq(WecomConversation::getOrgId, orgId)
                .eq(WecomConversation::getExternalUserId, externalUserId);
        if (openKfId != null && !openKfId.isBlank()) {
            query.eq(WecomConversation::getOpenKfId, openKfId);
        }
        return conversationMapper.selectOne(query.orderByDesc(WecomConversation::getId).last("limit 1"));
    }

    private Map<String, WecomConversation> conversations(Long orgId) {
        Map<String, WecomConversation> map = new LinkedHashMap<>();
        conversationMapper.selectList(new LambdaQueryWrapper<WecomConversation>()
                        .eq(WecomConversation::getOrgId, orgId)
                        .orderByDesc(WecomConversation::getId)
                        .last("limit 500"))
                .forEach(conversation -> map.putIfAbsent(conversation.getExternalUserId(), conversation));
        return map;
    }

    private List<WecomMessage> messages(Long orgId, String externalUserId, String openKfId) {
        LambdaQueryWrapper<WecomMessage> query = new LambdaQueryWrapper<WecomMessage>()
                .eq(WecomMessage::getOrgId, orgId)
                .eq(WecomMessage::getExternalUserId, externalUserId);
        if (openKfId != null && !openKfId.isBlank()) {
            query.and(w -> w.eq(WecomMessage::getOpenKfId, openKfId)
                    .or().isNull(WecomMessage::getOpenKfId)
                    .or().eq(WecomMessage::getOpenKfId, ""));
        }
        return messageMapper.selectList(query.orderByAsc(WecomMessage::getId).last("limit 200"));
    }

    private Map<String, Object> view(WecomQualityCheck row) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", row.getId());
        view.put("externalUserId", row.getExternalUserId());
        view.put("openKfId", row.getOpenKfId());
        view.put("customerName", row.getCustomerName());
        view.put("score", row.getScore());
        view.put("grade", row.getGrade());
        view.put("riskWords", parseList(row.getRiskJson()));
        view.put("issues", parseList(row.getIssuesJson()));
        view.put("suggestions", parseList(row.getSuggestionsJson()));
        view.put("summary", row.getSummary());
        view.put("nextAction", row.getNextAction());
        view.put("messageCount", row.getMessageCount());
        view.put("source", row.getSource());
        view.put("checkedAt", row.getCheckedAt());
        return view;
    }

    private String grade(int score) {
        if (score >= 90) return "A";
        if (score >= 75) return "B";
        if (score >= 60) return "C";
        return "D";
    }

    private String key(String externalUserId, String openKfId) {
        return safe(externalUserId) + "|" + safe(openKfId);
    }

    private List<Map<String, Object>> parseList(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<List<Map<String, Object>>>() {
            });
        } catch (Exception e) {
            return List.of();
        }
    }

    private Map<String, Object> parseJson(String text) {
        if (text == null || text.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(text, new TypeReference<Map<String, Object>>() {
            });
        } catch (Exception e) {
            return Map.of();
        }
    }

    private String writeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            return "[]";
        }
    }

    private List<String> stringList(Object value) {
        List<String> list = new ArrayList<>();
        if (value instanceof List<?> items) {
            for (Object item : items) {
                String text = text(item);
                if (!text.isBlank()) {
                    list.add(text);
                }
            }
        }
        return list;
    }

    private int intOf(Object value, int fallback) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(value).trim());
        } catch (Exception e) {
            return fallback;
        }
    }

    private String textOf(Object value, String fallback) {
        String text = text(value);
        return text.isBlank() ? fallback : text;
    }

    private String normalizeCategory(String value) {
        String category = value == null ? "" : value.trim().toUpperCase();
        return List.of("VIOLATION", "COMPLAINT", "PRICE", "OBJECTION", "OTHER").contains(category)
                ? category : "OTHER";
    }

    private String normalizeLevel(String value) {
        String level = value == null ? "" : value.trim().toUpperCase();
        return List.of("HIGH", "MEDIUM", "LOW").contains(level) ? level : "MEDIUM";
    }

    private String clip(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    private String safe(String value) {
        return value == null ? "" : value;
    }

    private String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }
}
