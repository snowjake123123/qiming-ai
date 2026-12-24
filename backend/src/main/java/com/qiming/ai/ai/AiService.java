package com.qiming.ai.ai;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.RenewalRisk;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.SubjectProfile;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.*;
import com.qiming.ai.mapper.*;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.Period;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class AiService {

    private final AiGateway gateway;
    private final ObjectMapper objectMapper;
    private final StudentMapper studentMapper;
    private final CheckinMapper checkinMapper;
    private final FeedbackMapper feedbackMapper;
    private final LeadMapper leadMapper;
    private final CallLogMapper callLogMapper;
    private final EduClassMapper classMapper;
    private final CourseMapper courseMapper;
    private final RenewalMapper renewalMapper;
    private final AssessmentMapper assessmentMapper;
    private final LessonMapper lessonMapper;
    private final AttendanceMapper attendanceMapper;
    private final GrowthMetricMapper growthMapper;
    private final MaterialMapper materialMapper;
    private final OrgMapper orgMapper;
    private final CrmCommunicationMapper communicationMapper;
    private final ScopeService scopeService;

    @Value("${qiming.upload-dir:./uploads}")
    private String uploadDir;

    private static final String NO_FABRICATION = "只能使用【依据】中出现的事实，不得编造；不评价孩子的智力、性格、态度；"
            + "指出问题时必须紧跟一句可执行的建议；不承诺提分或效果。";

    /** 课后反馈的防跑题约束：只允许写本节课单元与课堂表现，不能编造课程内容 */
    private static final String FEEDBACK_SCOPE = "只围绕【依据】里的本节课单元/主题与学员课堂表现来写，"
            + "不得编造未提供的课程内容、单元名、教材、练习册或课堂活动；依据里没有的信息一律不写。";

    // ---------------- 打卡点评 ----------------
    public Map<String, Object> checkinComment(Long checkinId) {
        Checkin checkin = checkinMapper.selectById(checkinId);
        if (checkin == null) {
            throw new BizException("打卡记录不存在");
        }
        Student student = requireStudent(checkin.getStudentId());
        SubjectProfile.Profile subject = subjectOfStudent(student);
        List<Checkin> history = checkinMapper.selectList(new LambdaQueryWrapper<Checkin>()
                .eq(Checkin::getStudentId, student.getId())
                .orderByDesc(Checkin::getCheckinDate).last("limit 8"));
        int avg = (int) Math.round(history.stream().filter(c -> c.getScore() != null)
                .mapToInt(Checkin::getScore).average().orElse(70));

        String scoreText = checkin.getScore() == null ? "待老师评分" : checkin.getScore() + " 分";
        boolean quiz = "QUIZ".equals(checkin.getMode());
        boolean image = "IMAGE".equals(checkin.getType());
        boolean video = "VIDEO".equals(checkin.getType());
        boolean audio = !quiz && !image && !video;
        if (audio) {
            return audioCheckinComment(checkin, student, subject, avg, scoreText);
        }
        String facts;
        String fallback;
        if (quiz) {
            facts = "学员：" + student.getName() + "，年龄 " + age(student) + " 岁。\n"
                    + "本次打卡：互动测验《" + safe(checkin.getQuizTitle(), "课后测验") + "》，得分 " + scoreText
                    + "，错题：" + safe(checkin.getErrorWords(), "无") + "。\n";
            fallback = student.getName() + "完成了《" + safe(checkin.getQuizTitle(), "课后测验") + "》，得分 " + scoreText + "。"
                    + (checkin.getErrorWords() == null || checkin.getErrorWords().isBlank()
                    ? "全部答对，建议明天再把要点复述一遍巩固。"
                    : "需要再练的是 " + checkin.getErrorWords() + "，建议今晚各练 3 遍，明天课上我会再看。");
        } else if (image || video) {
            facts = "学员：" + student.getName() + "，年龄 " + age(student) + " 岁。\n"
                    + "本次打卡：上传了" + (image ? "作品图片" : "练习视频") + "，打卡类型 "
                    + subject.name() + "。" + (checkin.getTeacherComment() == null ? "" : "") + "\n"
                    + "老师评分：" + scoreText + "。\n";
            fallback = student.getName() + "提交了今天的" + (image ? "作品" : "练习视频") + "，完成度不错。"
                    + "建议保持每天固定时间练习 10 分钟，练完自己检查一遍再提交，老师会在课上逐处点评。";
        } else {
            facts = "学员：" + student.getName() + "，年龄 " + age(student) + " 岁。\n"
                    + "本次打卡：类型 " + checkin.getType() + "，时长 " + checkin.getDurationSec() + " 秒，开口 "
                    + checkin.getSpeakCount() + " 次，评测 " + scoreText + "，薄弱点："
                    + safe(checkin.getErrorWords(), "无明显薄弱点") + "。\n";
            fallback = student.getName() + "今天练习 " + checkin.getSpeakCount() + " 次，评测 " + scoreText + "。"
                    + (checkin.getErrorWords() == null || checkin.getErrorWords().isBlank()
                    ? "整体稳定，建议明天尝试提高一点速度与完整度。"
                    : "薄弱点是 " + checkin.getErrorWords() + "，建议今晚慢练 3 遍，明天课上我会重点看。");
        }
        facts += "近 8 次平均分：" + avg + "，连续打卡 " + student.getContinueSignDays() + " 天。";

        String system = subject.checkinPrompt() + NO_FABRICATION
                + " 80-120 字，语气温和具体，指出问题必须紧跟一句可执行的建议。";
        AiGateway.AiText text = null;
        if (image) {
            String dataUrl = imageDataUrl(checkin.getImageKey());
            if (dataUrl != null) {
                try {
                    text = gateway.vision("checkin_comment_image", system,
                            "请根据这张" + subject.name() + "作品或练习照片，只描述画面里看得见的内容，"
                                    + "写一段给家长看的点评。\n【依据】\n" + facts, dataUrl, fallback);
                } catch (Exception e) {
                    log.warn("checkin image comment failed: {}", e.getMessage());
                }
            }
        }
        if (text == null) {
            text = gateway.chat("checkin_comment", system,
                    "请根据以下【依据】写一段家长能看懂的点评：\n" + facts, fallback);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("draft", text.content());
        result.put("evidences", List.of(
                "打卡形式 " + SubjectProfile.checkinTypeLabel(checkin.getType()),
                "评测 " + scoreText,
                "近 8 次平均 " + avg + " 分"));
        result.put("source", text.source());
        return result;
    }

    /**
     * 本课跟读参考：教材核心词句，用于判断孩子是否真的读了本课内容
     */
    public String expectedFor(Student student) {
        if (student == null) {
            return "";
        }
        EduClass clazz = student.getClassId() == null ? null : classMapper.selectById(student.getClassId());
        Course course = clazz == null || clazz.getCourseId() == null ? null : courseMapper.selectById(clazz.getCourseId());
        if (course == null) {
            return "";
        }
        Material material = materialMapper.selectOne(new LambdaQueryWrapper<Material>()
                .eq(Material::getOrgId, UserContext.orgId())
                .eq(Material::getCourseId, course.getId())
                .eq(Material::getStatus, "READY")
                .orderByDesc(Material::getId).last("limit 1"));
        if (material == null) {
            return "";
        }
        Map<String, Object> analysis = readJsonMap(material.getAnalysisJson());
        List<String> words = stringList(analysis.get("coreWords"));
        List<String> sentences = stringList(analysis.get("coreSentences"));
        if (words.isEmpty() && analysis.get("units") instanceof List<?> units && !units.isEmpty()
                && units.get(0) instanceof Map<?, ?> first) {
            words = stringList(first.get("vocabulary"));
            sentences = stringList(first.get("sentences"));
        }
        String joined = String.join("、", words);
        if (!sentences.isEmpty()) {
            joined += (joined.isBlank() ? "" : "；") + String.join("；", sentences);
        }
        return joined;
    }

    /**
     * 语音跟读点评：必须基于豆包语音识别的转写文本，识别不到就如实说明，不编造“发音标准”
     */
    private Map<String, Object> audioCheckinComment(Checkin checkin, Student student,
                                                    SubjectProfile.Profile subject, int avg, String scoreText) {
        String transcript = textOf(checkin.getTranscript());
        String expected = textOf(checkin.getExpectedText());
        String duration = checkin.getDurationSec() == null ? "0" : String.valueOf(checkin.getDurationSec());

        if (transcript.isBlank()) {
            String draft = student.getName() + "本次跟读了 " + duration + " 秒，但语音识别没有拿到有效内容"
                    + ("FAILED".equals(checkin.getAsrStatus()) ? "（识别服务返回失败）" : "（录音里没有可识别的人声）")
                    + "，暂时无法判断发音和完整度。请老师听一遍录音后给出评分和点评。";
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("draft", draft);
            result.put("score", null);
            result.put("missing", List.of());
            result.put("transcript", "");
            result.put("evidences", List.of(
                    "打卡时长 " + duration + " 秒",
                    "语音识别未取得文本，未做自动评分",
                    "近 8 次平均 " + avg + " 分"));
            result.put("source", "RULE");
            return result;
        }

        List<String> tokens = expectedTokens(expected);
        if (tokens.isEmpty()) {
            // 没有教材参考就无法判断跑题，宁可交给老师人工评分，也不凭空给分
            String draft = "本次录音已转写为：「" + truncateText(transcript, 60) + "」。"
                    + "本课还没有上传教材核心词句，暂时无法自动判断是否跑题，请老师对照课程内容听一遍并评分。";
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("draft", draft);
            result.put("score", null);
            result.put("missing", List.of());
            result.put("transcript", transcript);
            result.put("evidences", List.of("语音转写 " + truncateText(transcript, 40), "本课缺少教材参考，未自动评分"));
            result.put("source", "RULE");
            return result;
        }
        List<String> missing = new ArrayList<>();
        int hit = 0;
        for (String token : tokens) {
            if (containsToken(transcript, token)) {
                hit++;
            } else {
                missing.add(token);
            }
        }
        int rate = Math.round(hit * 100f / tokens.size());
        int fallbackScore = clampScore(45 + Math.round(rate * 0.5f) + (transcript.length() >= 8 ? 5 : 0));

        String fallbackComment;
        if (rate >= 75) {
            fallbackComment = "跟读完成度不错，本课重点说到了 " + hit + "/" + tokens.size() + " 个"
                    + subject.vocabLabel() + "。继续把没提到的 " + String.join("、", limit(missing, 3)) + " 补上就更完整了。";
        } else if (rate >= 40) {
            fallbackComment = "这次说出了 " + hit + "/" + tokens.size() + " 个本课重点，"
                    + (missing.isEmpty() ? "" : "「" + String.join("、", limit(missing, 3)) + "」还不太熟，")
                    + "跟着范读慢速读 3 遍，再完整录一次。";
        } else {
            fallbackComment = "这次的录音内容和本课跟读内容对不上（只对上 " + Math.max(hit, 0) + " 个重点词），"
                    + "建议先听一遍范读，再一句一句跟读：" + String.join("、", limit(missing.isEmpty() ? tokens : missing, 3)) + "。";
        }

        Map<String, Object> fallback = new LinkedHashMap<>();
        fallback.put("score", fallbackScore);
        fallback.put("comment", fallbackComment);
        fallback.put("missingWords", limit(missing, 5));

        String facts = "学员：" + student.getName() + "，年龄 " + age(student) + " 岁。\n"
                + "本次是" + subject.name() + "语音跟读，时长 " + duration + " 秒。\n"
                + "【语音转写】" + transcript + "\n"
                + "【本课参考】" + (expected.isBlank() ? "未配置教材核心词句" : expected) + "\n"
                + "【关键词命中】" + (rate < 0 ? "无法比对" : rate + "%（说到 " + hit + "/" + tokens.size() + "）")
                + "，未说到：" + (missing.isEmpty() ? "无" : String.join("、", limit(missing, 6))) + "\n"
                + "近 8 次平均分：" + avg + "，连续打卡 " + student.getContinueSignDays() + " 天。";

        AiGateway.AiText ai = gateway.chat("checkin_audio",
                subject.checkinPrompt() + NO_FABRICATION
                        + " 先判断转写内容是否真的是本课跟读：跑题或内容对不上要明确指出并给低分。"
                        + "只输出 JSON，字段：score(0-100 整数，只有转写与参考基本一致才能给 75 分以上)、"
                        + "comment(60-100 字中文点评，要引用转写里实际说到的词，指出问题时紧跟可执行建议)、"
                        + "missingWords(数组，最多 5 个没说到的重点词)。",
                "请根据以下证据给这次语音跟读评分并写点评：\n" + facts,
                objectMapper.valueToTree(fallback).toString());

        Map<String, Object> parsed = parseJsonObject(ai.content(), fallback);
        int score = clampScore(intOf(parsed.get("score"), fallbackScore));
        List<String> missingWords = stringList(parsed.get("missingWords"));
        String comment = textOf(parsed.get("comment"));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("draft", comment.isBlank() ? fallbackComment : comment);
        result.put("score", score);
        result.put("missing", missingWords.isEmpty() ? limit(missing, 5) : missingWords);
        result.put("transcript", transcript);
        result.put("evidences", List.of(
                "语音转写 " + truncateText(transcript, 40),
                rate < 0 ? "未配置教材，按完整度评分" : "本课重点命中 " + rate + "%",
                "近 8 次平均 " + avg + " 分"));
        result.put("source", ai.source());
        return result;
    }

    private List<String> expectedTokens(String expected) {
        List<String> tokens = new ArrayList<>();
        if (expected == null || expected.isBlank()) {
            return tokens;
        }
        for (String part : expected.split("[、,，;；\\n\\r\\t/]")) {
            String token = part.trim();
            if (token.length() >= 2 && !tokens.contains(token)) {
                tokens.add(token);
            }
        }
        return tokens;
    }

    private boolean containsToken(String transcript, String token) {
        String text = transcript.toLowerCase().replaceAll("[^\\p{IsAlphabetic}\\p{IsDigit}\\u4e00-\\u9fa5]", "");
        String target = token.toLowerCase().replaceAll("[^\\p{IsAlphabetic}\\p{IsDigit}\\u4e00-\\u9fa5]", "");
        if (target.isBlank()) {
            return false;
        }
        if (text.contains(target)) {
            return true;
        }
        // 英文单词允许轻微识别误差（长度 >= 4 时允许编辑距离 1）
        if (target.matches("[a-z]+") && target.length() >= 4) {
            for (String word : text.replaceAll("[^a-z]", " ").trim().split("\\s+")) {
                if (Math.abs(word.length() - target.length()) <= 1 && levenshtein(word, target) <= 1) {
                    return true;
                }
            }
        }
        return false;
    }

    private int levenshtein(String a, String b) {
        int[] prev = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) {
            prev[j] = j;
        }
        for (int i = 1; i <= a.length(); i++) {
            int[] curr = new int[b.length() + 1];
            curr[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                curr[j] = Math.min(Math.min(curr[j - 1] + 1, prev[j] + 1),
                        prev[j - 1] + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1));
            }
            prev = curr;
        }
        return prev[b.length()];
    }

    private List<String> limit(List<String> values, int max) {
        if (values == null || values.isEmpty()) {
            return List.of();
        }
        return values.size() <= max ? values : values.subList(0, max);
    }

    private String truncateText(String value, int max) {
        if (value == null) {
            return "";
        }
        return value.length() <= max ? value : value.substring(0, max) + "…";
    }

    // ---------------- 课后反馈 ----------------
    public Map<String, Object> feedbackDraft(Long studentId, Long lessonId, String rawNote, String length) {
        Student student = requireStudent(studentId);
        SubjectProfile.Profile subject = subjectOfStudent(student);
        Lesson lesson = lessonId == null ? null : lessonMapper.selectById(lessonId);
        List<Checkin> recent = checkinMapper.selectList(new LambdaQueryWrapper<Checkin>()
                .eq(Checkin::getStudentId, studentId)
                .orderByDesc(Checkin::getCheckinDate).last("limit 5"));
        String weakWords = recent.stream().map(Checkin::getErrorWords).filter(Objects::nonNull)
                .flatMap(s -> Arrays.stream(s.split(","))).map(String::trim).filter(s -> !s.isBlank())
                .distinct().limit(5).collect(Collectors.joining(" / "));
        String scores = recent.stream().filter(c -> c.getScore() != null)
                .map(c -> c.getCheckinDate() + " " + c.getScore() + "分").collect(Collectors.joining("，"));

        String facts = "学员：" + student.getName() + "，年龄 " + age(student) + " 岁。\n"
                + (lesson == null ? "" : "本节内容：" + lesson.getCourseName() + " · " + lesson.getUnitName() + "。\n")
                + "老师课堂观察：" + safe(rawNote, "老师未填写，只能写客观数据") + "。\n"
                + "近期打卡评分：" + safe(scores, "暂无") + "。\n"
                + "近 5 次薄弱点：" + safe(weakWords, "暂无") + "。";

        boolean isLong = "long".equalsIgnoreCase(length);
        String fallback = isLong
                ? student.getName() + "今天课堂状态不错。"
                + (lesson == null ? "" : "本节学习 " + lesson.getUnitName() + "，")
                + (rawNote == null || rawNote.isBlank() ? "能跟上课堂节奏。" : rawNote + "。")
                + (weakWords.isBlank() ? "建议保持每天 10 分钟练习。" : "薄弱点在 " + weakWords + "，建议今晚各练 3 遍，明天课上我会重点看。")
                : student.getName() + "今天跟得上课堂，"
                + (weakWords.isBlank() ? "继续保持每天练习即可。" : "薄弱点 " + weakWords + " 建议今晚各练 3 遍。");

        AiGateway.AiText text = gateway.chat("feedback_draft",
                subject.feedbackPrompt() + NO_FABRICATION + FEEDBACK_SCOPE
                        + (isLong ? " 详细版 120-180 字。" : " 简短版 50-70 字。"),
                "【依据】\n" + facts + "\n请写一段" + (isLong ? "详细" : "简短") + "课后反馈，结构为：一句进步 + 一句问题 + 一句建议。",
                fallback);

        String draft = text.content() == null ? "" : text.content().trim();
        boolean offTopic = feedbackOffTopic(draft, lesson, subject);
        if (offTopic) {
            // 启发式判定疑似跑题：只追加提示、不改写正文，草稿保持待老师确认，不自动发送
            draft = draft + "（反馈内容可能与本节课主题不符，请老师确认后发送）";
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("draft", draft);
        result.put("status", offTopic ? "PENDING" : "DRAFT");
        result.put("needsConfirm", offTopic);
        result.put("evidences", List.of(
                "近期评分：" + safe(scores, "暂无"),
                "薄弱点：" + safe(weakWords, "暂无")));
        result.put("source", text.source());
        return result;
    }

    /**
     * 启发式学科词表：只用于粗筛「反馈串到别的学科」，不做语义理解，
     * 因此只收明确的教学内容词，不收「练习」「认真」这类通用词。
     */
    private static final Map<String, List<String>> FEEDBACK_SUBJECT_WORDS = Map.of(
            "英语", List.of("英语", "单词", "句型", "拼读", "自然拼读", "音标", "听力", "口语"),
            "数学", List.of("数学", "解方程", "方程", "几何", "三角形", "应用题", "竖式", "小数"),
            "语文", List.of("语文", "拼音", "古诗", "汉字", "作文", "造句", "成语"),
            "物理", List.of("物理", "电路", "受力", "浮力"),
            "化学", List.of("化学", "化学式", "元素周期"));

    /** 单元名切词时丢弃的无信息量词 */
    private static final Set<String> TOPIC_STOP_WORDS = Set.of(
            "unit", "lesson", "and", "the", "of", "for", "with", "part", "class", "review", "test");

    /**
     * 轻量相关性检查：反馈既没提到本节课单元/主题关键词，又出现其它学科的明显教学内容词时才算跑题；
     * 只说「今天状态不错」这类通用反馈不提示，尽量避免误报
     */
    private boolean feedbackOffTopic(String draft, Lesson lesson, SubjectProfile.Profile subject) {
        if (draft == null || draft.isBlank() || lesson == null) {
            return false;
        }
        List<String> topics = topicKeywords(lesson.getUnitName());
        if (topics.isEmpty()) {
            return false;
        }
        String lower = draft.toLowerCase();
        if (topics.stream().anyMatch(topic -> lower.contains(topic.toLowerCase()))) {
            return false;
        }
        return !otherSubjectWord(draft, subject).isEmpty();
    }

    private List<String> topicKeywords(String unitName) {
        if (unitName == null || unitName.isBlank()) {
            return List.of();
        }
        List<String> words = new ArrayList<>();
        for (String part : unitName.split("[\\s·\\-_/、，,;；:：()（）\\[\\]]+")) {
            String word = part.trim();
            if (word.length() >= 2 && !TOPIC_STOP_WORDS.contains(word.toLowerCase())) {
                words.add(word);
            }
        }
        return words.stream().distinct().limit(8).toList();
    }

    /**
     * 返回反馈里出现的其它学科词，没有则返回空串；本学科词不算
     */
    private String otherSubjectWord(String text, SubjectProfile.Profile subject) {
        String own = "ENGLISH".equalsIgnoreCase(subject.code()) ? "英语" : "";
        for (Map.Entry<String, List<String>> entry : FEEDBACK_SUBJECT_WORDS.entrySet()) {
            if (entry.getKey().equals(own)) {
                continue;
            }
            for (String word : entry.getValue()) {
                if (text.contains(word)) {
                    return word;
                }
            }
        }
        return "";
    }

    // ---------------- 销售首响 ----------------
    public Map<String, Object> salesOpening(Long leadId, String tone) {
        Lead lead = leadMapper.selectById(leadId);
        if (lead == null) {
            throw new BizException("线索不存在");
        }
        List<CallLog> logs = callLogMapper.selectList(new LambdaQueryWrapper<CallLog>()
                .eq(CallLog::getLeadId, leadId).orderByDesc(CallLog::getCallAt).last("limit 3"));
        String last = logs.isEmpty() ? "无历史通话" : logs.stream()
                .map(l -> l.getCallAt() + " " + l.getResult() + " " + safe(l.getRemarkRaw(), ""))
                .collect(Collectors.joining("；"));

        String facts = "孩子：" + lead.getChildName() + "，家长：" + safe(lead.getParentName(), "未填写")
                + "，来源：" + lead.getSource() + "，阶段：" + lead.getStage()
                + "，意向：" + lead.getIntentLevel() + "，备注：" + safe(lead.getRemark(), "无") + "。\n历史通话：" + last;

        String fallback = "您好" + safe(lead.getParentName(), "家长") + "，我是豆豆藤少儿英语的王老师。"
                + "看到您在" + sourceName(lead.getSource()) + "咨询" + lead.getChildName() + "的英语启蒙，"
                + "我们这周有 3 个免费测评名额，可以给孩子做一次 20 分钟的发音与听力评估，再给您一份学习建议，您看周三还是周六方便？";

        AiGateway.AiText text = gateway.chat("sales_opening",
                "你是少儿英语机构的招生顾问话术助手。话术必须口语化、60-120 字、一次只问一个封闭式问题；"
                        + "禁止承诺提分、包过、保证效果；不得编造测评分数与名额。语气：" + ("pro".equals(tone) ? "专业克制" : "亲切自然") + "。",
                "【依据】\n" + facts + "\n请写一段首响话术（电话或微信第一条消息）。", fallback);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("script", text.content());
        result.put("evidences", List.of("来源：" + sourceName(lead.getSource()),
                "阶段：" + lead.getStage(), "意向：" + lead.getIntentLevel()));
        result.put("source", text.source());
        return result;
    }

    // ---------------- 沉睡客户主动触达文案 ----------------

    /**
     * 按客户分层与主要顾虑生成企微 / 短信触达文案；失败时用内置模板兜底，不阻断活动创建
     */
    public Map<String, Object> outreachContent(String tier, String concerns, String channel, String facts) {
        String level = safe(tier, "C");
        String concern = concerns == null || concerns.isBlank() ? "无明确顾虑" : concerns;
        boolean sms = "SMS".equalsIgnoreCase(channel);
        String channelName = sms ? "短信" : "企业微信";
        String fallback = outreachFallback(level, concern, sms);
        String system = "你是教育培训机构的资深课程顾问，为沉睡客户写一条主动触达文案。要求："
                + "1. 按客户分层（A 高意向 / B 中意向 / C 低意向）和主要顾虑写针对性内容；"
                + "2. 不复述负面词，不承诺提分、包过或保证效果，不编造优惠、名额与价格；"
                + "3. 渠道为" + channelName + "，"
                + (sms ? "60-90 字，只输出正文，不要标题、引号、链接。" : "80-150 字，口语化，只输出正文，不要标题、引号、链接。");
        String prompt = "客户分层：" + level + "；主要顾虑：" + concern + "；补充信息：" + safe(facts, "无");
        AiGateway.AiText text = gateway.chat("outreach_content", system, prompt, fallback);
        String content = text.content() == null ? "" : text.content().trim().replaceAll("\\s+", " ");
        content = content.replaceAll("^[\"“”'']+|[\"“”'']+$", "");
        int limit = sms ? 140 : 400;
        if (content.length() > limit) {
            content = content.substring(0, limit);
        }
        if (content.isBlank()) {
            content = fallback;
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("content", content);
        result.put("source", text.source());
        return result;
    }

    private String outreachFallback(String tier, String concerns, boolean sms) {
        String concern = concerns == null ? "" : concerns;
        String body;
        if (concern.contains("价格贵")) {
            body = "理解您对费用的考虑，建议先给孩子安排一次学习测评或试听，看到真实课堂反馈后再决定是否报名，不急着做决定。";
        } else if (concern.contains("师资担心")) {
            body = "很理解您对老师授课的在意，可以先安排一节试听，让孩子直接感受老师的上课方式和课堂互动，再判断是否合适。";
        } else if (concern.contains("时间不合适")) {
            body = "理解您最近时间安排比较紧，我们周中晚上和周末都有班次，也可以先了解课程安排，再挑一个适合孩子的时间。";
        } else if (concern.contains("效果不确定")) {
            body = "很理解您对学习效果的关注，可以先给孩子做一次学习测评，我们按孩子目前的情况给出一份学习建议，不急着报名。";
        } else if ("A".equalsIgnoreCase(tier)) {
            body = "之前跟您聊过孩子的学习规划，最近我们按孩子情况整理了合适的班型和试听安排，想问问您这周是否方便再详细了解一下？";
        } else {
            body = "之前了解过孩子的情况，最近整理了适合孩子的课程资料和试听安排，想问问您是否方便抽空了解一下？";
        }
        String cta = sms ? "回复1帮您预留名额或点链接留言。" : "您可以点下方链接留下方便联系的时间，或直接回复我。";
        return body + cta;
    }

    // ---------------- 家长回复 ----------------
    public Map<String, Object> parentReply(Long studentId, String parentText, String scene) {
        Student student = requireStudent(studentId);
        List<Checkin> recent = checkinMapper.selectList(new LambdaQueryWrapper<Checkin>()
                .eq(Checkin::getStudentId, studentId).orderByDesc(Checkin::getCheckinDate).last("limit 3"));
        String facts = "学员：" + student.getName() + "，连续打卡 " + student.getContinueSignDays() + " 天，"
                + "最近打卡：" + recent.stream().map(c -> c.getCheckinDate() + " " + c.getScore() + "分")
                .collect(Collectors.joining("，")) + "。\n家长原话：" + parentText;

        String fallback = "收到您的消息。建议每天固定 5-10 分钟，先听原音再跟读，孩子读错的词我会在课上单独带一遍。"
                + "这周我会在课后反馈里给您一份具体的家庭练习清单。";

        AiGateway.AiText text = gateway.chat("parent_reply",
                "你是少儿英语机构的老师，回复家长微信。要求：先回应情绪，再给 1-2 条可执行建议，"
                        + "不承诺提分、不评价孩子性格，80-140 字，不要用书面腔。场景：" + safe(scene, "日常沟通"),
                "【依据】\n" + facts + "\n请写一段可以直接发给家长的回复。", fallback);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("draft", text.content());
        result.put("source", text.source());
        return result;
    }

    // ---------------- 教案 ----------------
    public Map<String, Object> lessonPlan(Long classId, String unit, Integer durationMin, Long courseId) {
        EduClass clazz = classMapper.selectById(classId);
        if (clazz == null) {
            throw new BizException("班级不存在");
        }
        Course course = courseId == null ? null : courseMapper.selectById(courseId);
        if (course != null && !Objects.equals(course.getOrgId(), clazz.getOrgId())) {
            course = null;
        }
        if (course == null && clazz.getCourseId() != null) {
            course = courseMapper.selectById(clazz.getCourseId());
            if (course != null && !Objects.equals(course.getOrgId(), clazz.getOrgId())) {
                course = null;
            }
        }
        String courseName = course != null ? course.getName() : clazz.getCourseName();
        List<Student> students = studentMapper.selectList(new LambdaQueryWrapper<Student>()
                .eq(Student::getClassId, classId));
        List<Long> ids = students.stream().map(Student::getId).toList();
        String weak = ids.isEmpty() ? "暂无" : checkinMapper.selectList(new LambdaQueryWrapper<Checkin>()
                        .in(Checkin::getStudentId, ids).isNotNull(Checkin::getErrorWords)
                        .orderByDesc(Checkin::getCheckinDate).last("limit 30")).stream()
                .map(Checkin::getErrorWords).filter(Objects::nonNull)
                .flatMap(s -> Arrays.stream(s.split(","))).map(String::trim).filter(s -> !s.isBlank())
                .collect(Collectors.groupingBy(s -> s, Collectors.counting())).entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed()).limit(5)
                .map(e -> e.getKey() + "(" + e.getValue() + "次)").collect(Collectors.joining("、"));

        String unitName = unit == null || unit.isBlank() ? clazz.getUnitName() : unit;
        int duration = durationMin == null ? 90 : durationMin;
        String materialContext = materialContext(course, unitName);

        Map<String, Object> fallback = new LinkedHashMap<>();
        fallback.put("objectives", List.of(
                "掌握 " + (courseName == null ? "" : courseName + " ") + unitName + " 的核心句型，能在对话中替换关键词",
                "能听懂并跟读本单元绘本，语音语调基本自然",
                "能独立输出 3 句与主题相关的表达"));
        fallback.put("steps", List.of(
                "热身 10 分钟：动作猜词，激活旧知",
                "输入 20 分钟：绘本精读 + 板书梳理",
                "操练 25 分钟：两人一组问答，教师巡场纠音",
                "输出 20 分钟：三句话复述，录音回听",
                "总结 15 分钟：错词回顾 + 布置打卡任务"));
        fallback.put("exercises", List.of(
                "填空：用本单元句型补全 5 个句子",
                "连线：核心词汇与中文释义配对",
                "口语：和同伴互问互答，至少 3 轮"));
        fallback.put("weakPoints", weak.isBlank() ? List.of("本班暂无高频错词") : List.of(weak.split("、")));
        fallback.put("parentScript", "今天带孩子们练了 " + unitName + "，回家可以让孩子用三句话说说今天学了什么，"
                + "再完成 5 分钟跟读打卡即可。");

        String facts = "班级：" + clazz.getName() + "，课程：" + safe(courseName, "未设置")
                + (course == null ? "" : "（" + safe(course.getCategory(), "") + " " + safe(course.getLevel(), "")
                + "，适用 " + safe(course.getAgeRange(), "不限") + "，共 " + course.getTotalLessons() + " 课时）")
                + "，单元：" + unitName
                + "，时长：" + duration + " 分钟，学生 " + students.size() + " 人。\n"
                + (course == null || course.getDescription() == null ? "" : "课程说明：" + course.getDescription() + "。\n")
                + materialContext
                + "本班高频错词：" + safe(weak, "暂无") + "。";

        AiGateway.AiText text = gateway.chat("lesson_plan",
                "你是少儿英语教研员。只输出一个 JSON 对象，不要 markdown 代码块。字段："
                        + "objectives(字符串数组，3条)、steps(字符串数组，含分钟数)、exercises(字符串数组，3条)、"
                        + "weakPoints(字符串数组)、parentScript(字符串，给家长的一段话)。"
                        + "练习题必须可由老师修改后使用，不得出现超纲内容。",
                "【依据】\n" + facts + "\n请生成教案 JSON。", objectMapper.valueToTree(fallback).toString());

        Map<String, Object> parsed = parseJsonObject(text.content(), fallback);
        parsed.put("source", text.source());
        parsed.put("unitName", unitName);
        parsed.put("durationMin", duration);
        parsed.put("classId", classId);
        parsed.put("className", clazz.getName());
        parsed.put("courseId", course == null ? null : course.getId());
        parsed.put("courseName", courseName);
        parsed.put("courseLevel", course == null ? "" : course.getLevel());
        parsed.put("courseCategory", course == null ? "" : course.getCategory());
        return parsed;
    }

    // ---------------- 通话备注结构化 ----------------
    public Map<String, Object> noteStructure(String text) {
        if (text == null || text.isBlank()) {
            throw new BizException("备注为空，无需结构化");
        }
        Map<String, Object> fallback = new LinkedHashMap<>();
        fallback.put("objection", detectObjection(text));
        fallback.put("intentLevel", text.contains("很有意向") || text.contains("报名") ? "A" : "B");
        fallback.put("nextAction", "按约定时间回访，确认下一步安排");
        fallback.put("appointment", null);

        AiGateway.AiText ai = gateway.chat("note_structure",
                "你是销售助理。只输出 JSON，不要代码块。字段：objection 只能是 价格/时间/效果/距离/家人意见/其他 之一；"
                        + "intentLevel 只能是 A/B/C/D 之一；nextAction 字符串；appointment 字符串或 null。"
                        + "只从原文提取，不得推断未提及的信息。",
                "销售备注原文：" + text, objectMapper.valueToTree(fallback).toString());

        Map<String, Object> result = parseJsonObject(ai.content(), fallback);
        result.put("source", ai.source());
        return result;
    }

    // ---------------- 测评解读 ----------------
    public Map<String, Object> assessmentReview(Long studentId, Map<String, Integer> scores) {
        Student student = requireStudent(studentId);
        int total = (int) Math.round(scores.values().stream().mapToInt(Integer::intValue).average().orElse(0));
        String level = total >= 85 ? "优势突出 · 进阶型" : total >= 72 ? "稳步上升 · 潜力型" : total >= 60 ? "基础巩固 · 待唤醒" : "启蒙起步 · 需陪伴";
        String dims = scores.entrySet().stream().map(e -> dimName(e.getKey()) + " " + e.getValue())
                .collect(Collectors.joining("，"));
        Map<String, Integer> sorted = new TreeMap<>(scores);
        String best = sorted.entrySet().stream().max(Map.Entry.comparingByValue()).map(e -> dimName(e.getKey())).orElse("口语");
        String worst = sorted.entrySet().stream().min(Map.Entry.comparingByValue()).map(e -> dimName(e.getKey())).orElse("阅读");

        Map<String, Object> fallback = new LinkedHashMap<>();
        fallback.put("review", student.getName() + "的" + best + "表现最好，" + worst + "相对薄弱，整体处于" + level + "。"
                + "建议把练习重心放在" + worst + "上，每周至少 3 次、每次 10 分钟。");
        fallback.put("suggestions", List.of(
                "每天 10 分钟" + worst + "专项练习，固定时间",
                "保持打卡，连续 21 天形成习惯",
                "两周后复测一次，对比" + worst + "的变化"));

        AiGateway.AiText ai = gateway.chat("assessment_review",
                "你是少儿英语教研员。只输出 JSON，不要代码块。字段：review(字符串 100-160 字)、"
                        + "suggestions(字符串数组，3条可执行建议)。" + NO_FABRICATION,
                "【依据】\n学员：" + student.getName() + "，" + age(student) + " 岁。\n六维得分：" + dims
                        + "\n总分：" + total + "，等级：" + level + "。", objectMapper.valueToTree(fallback).toString());

        Map<String, Object> result = parseJsonObject(ai.content(), fallback);
        result.put("level", level);
        result.put("total", total);
        result.put("source", ai.source());
        return result;
    }

    // ---------------- 作业拍照批改 ----------------
    public Map<String, Object> homeworkReview(Homework homework, Student student, List<String> images) {
        String title = safe(homework.getTitle(), "课后作业");
        String subject = safe(homework.getSubject(), "主科");
        Map<String, Object> fallback = new LinkedHashMap<>();
        fallback.put("score", 78);
        fallback.put("level", "良好");
        fallback.put("strengths", List.of("按时提交了作业", "整体书写与完成度不错"));
        fallback.put("issues", List.of("个别题目的格式还可以更规范"));
        fallback.put("suggestions", List.of("提交前自己检查一遍再拍照", "错题当天订正 3 遍"));
        fallback.put("comment", student.getName() + "按时提交了" + title + "，整体完成度不错，个别地方还能更规范。"
                + "建议提交前自己先检查一遍，错题当天订正。");

        List<String> dataUrls = images == null ? List.of() : images.stream()
                .map(this::imageDataUrl).filter(Objects::nonNull).limit(4).toList();
        if (dataUrls.isEmpty()) {
            Map<String, Object> result = new LinkedHashMap<>(fallback);
            result.put("source", "TEMPLATE");
            return result;
        }
        String system = "你是少儿" + subject + "老师，正在批改学生拍照提交的作业。"
                + "只描述图片中看得见的内容，看不清的地方写「看不清」，不得编造学生没写的内容；"
                + "不评价孩子的智力、性格与态度。先判断照片是否属于" + subject + "作业，"
                + "若明显是别的学科（例如" + subject + "课作业里出现其他学科试卷或练习），"
                + "subjectMatch 必须为 false、score 必须为 null，并在 subjectNote 用一句话说明判断依据。"
                + "只输出 JSON，不要代码块。字段："
                + "subjectMatch(布尔，照片是否属于" + subject + "作业)、"
                + "subjectNote(字符串，subjectMatch 为 false 时说明原因，否则为空字符串)、"
                + "score(0-100 的整数，按完成度、正确率与书写规范综合给分；subjectMatch 为 false 时为 null)、"
                + "level(优秀/良好/需巩固)、strengths(字符串数组最多 3 条)、"
                + "issues(字符串数组最多 3 条，指出具体题目或位置)、"
                + "suggestions(字符串数组最多 3 条可执行建议)、"
                + "comment(80-150 字给家长看的点评，先肯定再给 1 条具体改进建议)。";
        String user = "【作业信息】\n学员：" + student.getName() + "\n科目：" + subject
                + "\n作业：" + title + "\n老师要求：" + safe(homework.getRequirement(), "按课堂布置完成")
                + "\n家长说明：" + safe(homework.getNote(), "无")
                + "\n照片共 " + dataUrls.size() + " 张，请逐张查看后批改。";
        AiGateway.AiText ai = gateway.visionMulti("homework_review", system, user, dataUrls,
                objectMapper.valueToTree(fallback).toString());
        Map<String, Object> result = parseJsonObject(ai.content(), fallback);
        String modelNote = result.get("subjectNote") == null ? "" : String.valueOf(result.get("subjectNote")).trim();
        boolean modelSaysNotMatched = Boolean.FALSE.equals(result.get("subjectMatch"))
                || "false".equalsIgnoreCase(String.valueOf(result.get("subjectMatch")).trim());
        // 模型若额外返回学科字段，与作业所属学科对不上时同样不予给分
        String modelSubject = firstText(result.get("subject"), result.get("subjectName"),
                result.get("course"), result.get("科目"), result.get("学科"));
        String subjectNote = modelSubject.isEmpty() || sameSubject(modelSubject, subject) ? ""
                : "AI 判定学科为「" + modelSubject + "」，与作业学科「" + subject + "」不一致";
        String evidence = offSubjectEvidence(ai.content(), subject);
        if (modelSaysNotMatched || !evidence.isEmpty() || !subjectNote.isEmpty()) {
            // 疑似不是本学科作业：不给分，交给老师人工复核
            result.put("subjectMatched", false);
            result.put("subjectNote", !modelNote.isEmpty() ? modelNote : (!subjectNote.isEmpty() ? subjectNote : evidence));
            result.put("score", null);
            result.put("level", "待复核");
        } else {
            result.put("subjectMatched", true);
        }
        // 分数强制落在 0-100，越界或非数字一律按不可用处理，避免脏分数进入学情统计
        Object rawScore = result.get("score");
        if (rawScore != null) {
            int parsed = intOf(rawScore, Integer.MIN_VALUE);
            result.put("score", parsed == Integer.MIN_VALUE ? null : clampScore(parsed));
        }
        result.put("subject", subject);
        result.put("source", ai.source());
        return result;
    }

    /** 通用占位学科，无法据此判断是否跨学科 */
    private static final List<String> GENERIC_SUBJECTS = List.of("主科", "综合", "素质教育", "其他", "全部");

    /**
     * 模型返回的学科字段与作业学科是否一致：只做包含匹配，避免「英语」与「少儿英语」被误判，
     * 占位学科（主科等）直接放行
     */
    private boolean sameSubject(String modelSubject, String homeworkSubject) {
        if (GENERIC_SUBJECTS.contains(modelSubject.trim()) || GENERIC_SUBJECTS.contains(homeworkSubject.trim())) {
            return true;
        }
        String a = normalizeSubject(modelSubject);
        String b = normalizeSubject(homeworkSubject);
        if (a.isEmpty() || b.isEmpty()) {
            return true;
        }
        return a.contains(b) || b.contains(a);
    }

    private String normalizeSubject(String value) {
        return value == null ? "" : value.replaceAll("[\\s\\-_/·、]", "")
                .replace("学科", "").replace("科目", "").replace("课程", "").replace("作业", "");
    }

    private String firstText(Object... values) {
        for (Object value : values) {
            if (value != null && !String.valueOf(value).isBlank()) {
                return String.valueOf(value).trim();
            }
        }
        return "";
    }

    private static final List<String> OFF_SUBJECT_NEGATIONS = List.of(
            "不是", "并非", "不属于", "不像", "没有找到", "未检测到", "未发现", "没有发现", "无法识别");

    /** 否定词后面紧跟这些词，才判为「说的是学科不对」，避免把书写、格式类点评误判成跨学科 */
    private static final List<String> OFF_SUBJECT_SCOPES = List.of(
            "本学科", "该学科", "学科", "科目", "试卷", "教材", "作业内容");

    private static final List<String> KNOWN_SUBJECTS = List.of(
            "英语", "语文", "数学", "物理", "化学", "生物", "历史", "地理", "政治",
            "美术", "舞蹈", "书法", "音乐", "编程", "科学", "STEAM", "素质教育");

    /**
     * 从模型原文里找「不是本学科作业」的判断依据，返回命中片段；只是书写、格式问题的不算跨学科
     */
    private String offSubjectEvidence(String content, String subject) {
        if (content == null || content.isBlank()) {
            return "";
        }
        String text = content.replaceAll("\\s+", "");
        for (String negation : OFF_SUBJECT_NEGATIONS) {
            int index = text.indexOf(negation);
            while (index >= 0) {
                String window = text.substring(index, Math.min(text.length(), index + negation.length() + 18));
                boolean scope = OFF_SUBJECT_SCOPES.stream().anyMatch(window::contains)
                        || KNOWN_SUBJECTS.stream().anyMatch(window::contains)
                        || (!subject.isBlank() && window.contains(subject));
                boolean benign = window.contains("格式") || window.contains("要求") || window.contains("字迹")
                        || window.contains("书写") || window.contains("题目") || window.contains("而是");
                boolean explicitSubject = window.contains("本学科") || window.contains("该学科");
                if (scope && (explicitSubject || !benign)) {
                    return window;
                }
                index = text.indexOf(negation, index + negation.length());
            }
        }
        return "";
    }

    // ---------------- 续费方案 ----------------
    public Map<String, Object> renewalPlan(Long renewalId) {
        Renewal renewal = renewalMapper.selectById(renewalId);
        if (renewal == null) {
            throw new BizException("续费任务不存在");
        }
        Student student = requireStudent(renewal.getStudentId());
        List<Checkin> recent = checkinMapper.selectList(new LambdaQueryWrapper<Checkin>()
                .eq(Checkin::getStudentId, student.getId()).orderByDesc(Checkin::getCheckinDate).last("limit 4"));
        String recentText = recent.stream().map(c -> c.getCheckinDate() + " " + c.getScore() + "分")
                .collect(Collectors.joining("，"));

        Map<String, Object> fallback = new LinkedHashMap<>();
        fallback.put("reason", "剩余 " + renewal.getRemainingLessons() + " 课时、" + renewal.getDaysLeft()
                + " 天到期，" + safe(renewal.getReason(), "近期打卡频次下降"));
        fallback.put("suggestion", "先由老师发一次学习回顾，再由顾问沟通续费；优先讲学习路径，不直接降价。");
        fallback.put("tiers", List.of(
                tier("稳学方案", 96, "原价续费，赠 4 课时 + 一次阶段测评"),
                tier("进阶方案", 144, "赠 8 课时 + 成长档案打印册"),
                tier("轻量方案", 48, "适合观望家庭，先续 48 课时")));

        AiGateway.AiText ai = gateway.chat("renewal_plan",
                "你是教培机构续费顾问。只输出 JSON，不要代码块。字段：reason(字符串)、suggestion(字符串)、"
                        + "tiers(数组，每项含 name、lessons(数字)、desc)。不得承诺提分，不得编造优惠。",
                "【依据】\n学员：" + student.getName() + "，剩余课时 " + renewal.getRemainingLessons()
                        + "，到期天数 " + renewal.getDaysLeft() + "，风险等级 " + renewal.getRiskLevel()
                        + "，风险原因：" + safe(renewal.getReason(), "无") + "。\n近期打卡：" + safe(recentText, "暂无"),
                objectMapper.valueToTree(fallback).toString());

        Map<String, Object> result = parseJsonObject(ai.content(), fallback);
        result.put("source", ai.source());
        return result;
    }

    // ---------------- 营销脚本 ----------------
    public Map<String, Object> marketingScript(String topic, String platform, String contentType) {
        Map<String, Object> fallback = new LinkedHashMap<>();
        fallback.put("title", topic);
        fallback.put("script", "【开场】" + topic + "\n【痛点】很多家长都遇到过这个问题。\n"
                + "【方法】第一步，先听原音；第二步，跟读三遍；第三步，第二天回看。\n"
                + "【结尾】评论区回复「打卡」，领一份 7 天启蒙清单。");

        AiGateway.AiText ai = gateway.chat("marketing_script",
                "你是教培机构短视频编导。只输出 JSON，不要代码块。字段：title(字符串，20字内)、"
                        + "script(字符串，分【开场】【痛点】【方法】【结尾】四段，口语化，总字数 180-260)。"
                        + "禁止承诺提分、禁止贩卖焦虑。平台：" + safe(platform, "抖音") + "，形式：" + safe(contentType, "VIDEO"),
                "选题：" + topic, objectMapper.valueToTree(fallback).toString());

        Map<String, Object> result = parseJsonObject(ai.content(), fallback);
        result.put("source", ai.source());
        return result;
    }

    // ---------------- 校长早报 ----------------
    public Map<String, Object> morningBrief() {
        long leads = leadMapper.selectCount(new LambdaQueryWrapper<Lead>()
                .eq(Lead::getOrgId, UserContext.orgId()).eq(Lead::getDeleted, 0)
                .ge(Lead::getCreatedAt, LocalDate.now().atStartOfDay()));
        // 与工作台指标卡同一口径：非 DONE / 忽略的续费任务，风险等级按学员实时课时与有效期重算
        List<Renewal> pendingRenewals = renewalMapper.selectList(new LambdaQueryWrapper<Renewal>()
                .eq(Renewal::getOrgId, UserContext.orgId())
                .notIn(Renewal::getStatus, List.of("DONE", "IGNORED"))
                .orderByAsc(Renewal::getDueDate));
        Map<Long, Student> students = studentMapper.selectList(new LambdaQueryWrapper<Student>()
                        .eq(Student::getOrgId, UserContext.orgId())).stream()
                .collect(Collectors.toMap(Student::getId, s -> s, (a, b) -> a));
        long highRisk = pendingRenewals.stream()
                .filter(r -> RenewalRisk.isHigh(r, students.get(r.getStudentId())))
                .count();
        List<Renewal> topRenewals = pendingRenewals.stream().limit(3).toList();
        long pendingComments = checkinMapper.selectCount(new LambdaQueryWrapper<Checkin>()
                .eq(Checkin::getOrgId, UserContext.orgId()).eq(Checkin::getCommentStatus, "PENDING"));
        List<Lesson> todayLessons = lessonMapper.selectList(new LambdaQueryWrapper<Lesson>()
                .eq(Lesson::getOrgId, UserContext.orgId()).eq(Lesson::getLessonDate, LocalDate.now()));

        Map<String, Object> fallback = new LinkedHashMap<>();
        fallback.put("headline", "今天有 " + leads + " 条新线索、" + highRisk + " 个续费高风险值得先看");
        fallback.put("highlights", List.of(
                "新增线索 " + leads + " 条，建议 10 分钟内首响",
                "待确认 AI 点评 " + pendingComments + " 条",
                "今日课程 " + todayLessons.size() + " 节"));
        fallback.put("actions", List.of(
                "9:30 前完成新线索首响",
                "午休前确认全部 AI 点评",
                "放学前给高风险续费家长发一条学习回顾"));

        String facts = "新增线索 " + leads + " 条；待确认点评 " + pendingComments + " 条；今日课程 "
                + todayLessons.size() + " 节；续费高风险 " + highRisk + " 个（口径：" + RenewalRisk.definition()
                + "），待跟进续费任务 " + pendingRenewals.size() + " 个："
                + topRenewals.stream().map(r -> {
                    Student student = students.get(r.getStudentId());
                    String name = student != null && student.getName() != null && !student.getName().isBlank()
                            ? student.getName().trim() : "该学员";
                    return name + " 剩余"
                            + RenewalRisk.remaining(r, student) + "课时 / "
                            + RenewalRisk.daysLeft(r, student) + "天";
                }).collect(Collectors.joining("，"));
        AiGateway.AiText ai = gateway.chat("morning_brief",
                "你是校区校长的助理。只输出 JSON，不要代码块。字段：headline(一句话，30字内)、"
                        + "highlights(字符串数组，3条)、actions(字符串数组，3条)。只能基于依据中的数据，"
                        + "提到学员时必须使用姓名，不要输出学员编号。",
                "【依据】\n" + facts, objectMapper.valueToTree(fallback).toString());

        Map<String, Object> result = parseJsonObject(ai.content(), fallback);
        result.put("source", ai.source());
        return result;
    }

    // ---------------- 企微会话分析 ----------------
    public Map<String, Object> conversationAnalysis(String customerName, List<String> lines) {
        String transcript = String.join("\n", lines);
        if (transcript.isBlank()) {
            throw new BizException("该会话还没有消息，无法分析");
        }
        if (transcript.length() > 4000) {
            transcript = transcript.substring(transcript.length() - 4000);
        }
        Map<String, Object> fallback = new LinkedHashMap<>();
        fallback.put("summary", "家长共发送了 " + lines.stream().filter(l -> l.startsWith("家长")).count()
                + " 条消息，主要围绕孩子学习安排与效果沟通。");
        fallback.put("intentLevel", "B");
        fallback.put("objections", List.of("效果", "时间"));
        fallback.put("suggestedReplies", List.of(
                "收到，我先看一下孩子这两天的练习记录，稍后给您一份具体的家庭练习建议。",
                "您方便的话，我周三放学后给您打个电话，5 分钟说清楚下一步安排。",
                "这周我会在课后反馈里多写一条发音对比，您可以直接看到变化。"));

        AiGateway.AiText ai = gateway.chat("wecom_analysis",
                "你是少儿英语机构的销售助理，帮顾问分析家长微信会话。只输出 JSON，不要代码块。字段："
                        + "summary(80字内，概括家长诉求与当前卡点)、intentLevel(A/B/C/D)、"
                        + "objections(字符串数组，取自 价格/时间/效果/距离/家人意见/其他)、"
                        + "suggestedReplies(字符串数组，3条可直接发给家长的口语化回复，每条40字内)。"
                        + "不得编造会话中没有的信息，不得承诺提分。",
                "【会话对象】" + safe(customerName, "微信客户") + "\n【会话记录】\n" + transcript,
                objectMapper.valueToTree(fallback).toString());

        Map<String, Object> result = parseJsonObject(ai.content(), fallback);
        result.put("source", ai.source());
        return result;
    }

    // ---------------- 线索沟通：AI 回复建议 ----------------
    /**
     * 根据线索资料与近期沟通记录，生成可直接发给家长的回复，并给顾问提醒
     */
    public Map<String, Object> replySuggestion(Lead lead, List<String> lines) {
        String transcript = String.join("\n", lines);
        if (transcript.length() > 3000) {
            transcript = transcript.substring(transcript.length() - 3000);
        }
        String lastIncoming = "";
        for (int i = lines.size() - 1; i >= 0; i--) {
            String line = lines.get(i);
            if (line.startsWith("家长：")) {
                lastIncoming = line.substring(3).trim();
                break;
            }
        }
        String child = safe(lead.getChildName(), "孩子");
        String parent = safe(lead.getParentName(), "家长");
        String stage = leadStageName(safe(lead.getStage(), "NEW"));
        String intent = safe(lead.getIntentLevel(), "C");
        String profile = readJsonMap(lead.getProfileJson()).isEmpty() ? "未填写" : lead.getProfileJson();

        String fallbackDraft = parent + "您好，" + (lastIncoming.isBlank()
                ? "看到您的消息了，我先同步一下" + child + "最近的学习情况，"
                : "关于您提到的「" + truncateText(lastIncoming, 18) + "」，我记下了，")
                + "这周可以给" + child + "安排一次针对性的练习/测评，我把具体时间整理好发您，您看周中晚上还是周末方便？";
        Map<String, Object> fallback = new LinkedHashMap<>();
        fallback.put("draft", fallbackDraft);
        fallback.put("summary", child + "目前在「" + stage + "」阶段，意向 " + intent + " 级，本轮重点是回应家长最近一次提问并约下一步动作。");
        fallback.put("tips", List.of("先回应家长最后一条消息里的具体问题，再提约时间",
                "只推一个下一步动作（到店 / 测评 / 电话），别一次给太多选择",
                "回复里带上孩子的具体信息，比群发话术更容易获得信任"));

        AiGateway.AiText ai = gateway.chat("lead_reply",
                "你是少儿素质教育机构的招生顾问，正在企业微信里和家长沟通。只输出 JSON，不要代码块。字段："
                        + "draft(60-140 字中文，可直接发给家长，口语化、有称呼，回应家长最后一条消息里的具体问题，"
                        + "并给出一个明确可执行的下一步，如约到店/测评/电话时间)、"
                        + "summary(40 字内，说明家长当前诉求与卡点)、tips(字符串数组，2-3 条给顾问的沟通提醒)。"
                        + "只能使用【依据】中的事实，不得编造孩子成绩、家庭情况；不承诺提分或效果；不发价格承诺。",
                "【依据】\n孩子：" + child + "，家长：" + parent
                        + "，来源：" + sourceName(lead.getSource())
                        + "，阶段：" + stage + "，意向 " + intent + " 级，备注：" + safe(lead.getRemark(), "无")
                        + "，画像：" + profile + "\n【近期沟通记录】\n" + transcript,
                objectMapper.valueToTree(fallback).toString());

        Map<String, Object> parsed = parseJsonObject(ai.content(), fallback);
        String draft = textOf(parsed.get("draft"));
        List<String> tips = stringList(parsed.get("tips"));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("draft", draft.isBlank() ? fallbackDraft : draft);
        result.put("summary", textOf(parsed.get("summary")).isBlank()
                ? fallback.get("summary") : textOf(parsed.get("summary")));
        result.put("tips", tips.isEmpty() ? fallback.get("tips") : tips);
        result.put("source", ai.source());
        result.put("generatedAt", LocalDateTime.now());
        return result;
    }

    // ---------------- 沟通纪要（粘贴转写文本） ----------------
    public Map<String, Object> minutes(String title, String text) {
        if (text == null || text.isBlank()) {
            throw new BizException("请先粘贴沟通内容或录音转写文本");
        }
        String raw = text.trim();
        if (raw.length() > 6000) {
            raw = raw.substring(0, 6000);
        }
        List<String> rawLines = raw.lines().map(String::trim).filter(line -> !line.isBlank()).toList();
        String head = rawLines.isEmpty() ? "本次沟通" : rawLines.get(0);
        if (head.length() > 40) {
            head = head.substring(0, 40);
        }
        head = head.replaceAll("[。！？!?]+$", "");
        List<String> points = rawLines.stream().limit(3)
                .map(line -> line.length() > 60 ? line.substring(0, 60) : line)
                .toList();
        Map<String, Object> todo = new LinkedHashMap<>();
        todo.put("item", "把本次沟通结论同步给家长，并约定下次沟通时间");
        todo.put("owner", "跟进老师");
        todo.put("due", "48 小时内");

        Map<String, Object> fallback = new LinkedHashMap<>();
        fallback.put("title", safe(title, "沟通纪要 · " + LocalDate.now()));
        fallback.put("summary", "本次沟通共提到 " + rawLines.size() + " 条内容，先说结论：" + head + "。");
        fallback.put("keyPoints", points);
        fallback.put("decisions", List.of());
        fallback.put("todos", List.of(todo));
        fallback.put("risks", List.of());
        fallback.put("nextStep", "48 小时内把本次结论整理成一条微信发给家长，并确认下一步时间。");

        AiGateway.AiText ai = gateway.chat("minutes",
                "你是少儿英语机构的教务助理，把沟通记录整理成可存档的纪要。只输出 JSON，不要代码块。字段："
                        + "title(20字内)、summary(120字内，先说结论)、keyPoints(字符串数组，3-5条，家长关注点与背景)、"
                        + "decisions(字符串数组，已达成的共识，可为空)、"
                        + "todos(对象数组，字段 item/owner/due，owner 取自 老师/顾问/家长/前台，due 用 今天/明天/周三前/48小时内 这类表达)、"
                        + "risks(字符串数组，未解决的顾虑，可为空)、nextStep(一句话，下次沟通做什么)。"
                        + "只能使用沟通记录里出现的信息，不得编造金额、承诺或孩子情况；不承诺提分。",
                "【沟通主题】" + safe(title, "未填写") + "\n【沟通记录】\n" + raw,
                objectMapper.valueToTree(fallback).toString());

        Map<String, Object> result = parseJsonObject(ai.content(), fallback);
        result.put("source", ai.source());
        return result;
    }

    // ---------------- 企微 AI 自动接待 ----------------
    /**
     * 企微客户记忆：把对话压缩成阶段、标签、要点与下一步动作
     */
    public Map<String, Object> wecomConversationMemory(String customerName, List<String> lines,
                                                       Map<String, Object> fallback, String persona) {
        String transcript = String.join("\n", lines);
        if (transcript.length() > 4000) {
            transcript = transcript.substring(transcript.length() - 4000);
        }
        String rules = "你是教育机构的 CRM 助理，负责把家长与" + safe(persona, "课程顾问")
                + "的聊天整理成客户记忆。只依据对话中出现的事实，不推测、不编造。"
                + "只输出 JSON，不要代码块。字段："
                + "summary(不超过 120 字，写清孩子情况、家长关注点、已确认的信息与顾虑)；"
                + "tags(字符串数组，最多 4 个，如 价格敏感/时间待定/已试听/待回访)；"
                + "stage(只能从 了解中、待试听、已试听、待报名、已报名、在读、流失风险 中选一个)；"
                + "nextAction(不超过 60 字，给顾问一条下一步动作)。";
        Map<String, Object> fallbackJson = fallback == null ? new LinkedHashMap<>() : fallback;
        AiGateway.AiText ai = gateway.chat("wecom_memory", rules,
                "【家长称呼】" + safe(customerName, "家长") + "\n【完整对话】\n" + transcript,
                objectMapper.valueToTree(fallbackJson).toString());
        return parseJsonObject(ai.content(), fallbackJson);
    }

    /**
     * 企微 AI 接待：按客服策略生成 1-3 段可直接发送的回复，同时给出意向信号。
     * 意向与回复共用一次模型调用，服务端再用关键词规则兜底，不额外增加模型成本。
     */
    public WecomReply wecomReplyMessages(String customerName, List<String> lines, String knowledge,
                                         Map<String, Object> policy) {
        String transcript = String.join("\n", lines);
        if (transcript.length() > 3600) {
            transcript = transcript.substring(transcript.length() - 3600);
        }
        String lastParent = "";
        for (int i = lines.size() - 1; i >= 0; i--) {
            if (lines.get(i).startsWith("家长：")) {
                lastParent = lines.get(i).substring(3);
                break;
            }
        }
        String fallback = autoReplyFallback(lastParent);
        Map<String, Object> p = policy == null ? Map.of() : policy;
        String persona = safe(textOf(p.get("persona")), "课程顾问老师");
        int maxChars = clamp(intOf(p.get("maxChars"), 90), 40, 200);
        int segments = clamp(intOf(p.get("segments"), 1), 1, 3);
        boolean emoji = boolOf(p.get("useEmoji"));
        boolean askBack = boolOf(p.get("askBack"));
        boolean quotePrice = boolOf(p.get("quotePrice"));
        String tone = switch (safe(textOf(p.get("tone")), "WARM")) {
            case "PROFESSIONAL" -> "专业、简洁、有依据，像资深课程顾问";
            case "LIVELY" -> "活泼、有亲和力，可以少量使用语气词";
            case "CONCISE" -> "简短直接，一句话说清重点";
            default -> "亲切、口语化，像熟悉的老师";
        };
        String signature = safe(textOf(p.get("signature")), "");
        String handoff = safe(textOf(p.get("handoffTip")), "我请人工老师马上跟进");
        String blocked = textList(p.get("blockedTopics"));
        String rules = "你是" + persona + "，正在微信上接待家长，语气：" + tone + "。要求："
                + "1) 先直接回应家长最后一句话，再给一条可执行建议，不要答非所问；"
                + "2) 一共回复 " + segments + " 段，每段不超过 " + maxChars + " 字，段与段之间像真人连发消息；"
                + "3) 只能使用【可参考资料】中的事实，资料没有写的（价格、名额、师资、效果）不要编造；"
                + "4) 不承诺提分、不承诺效果、不承诺一定开班；"
                + (quotePrice
                ? "5) 可以引用资料中的收费口径；资料没有价格时说明与课时和班型有关，邀约试听后给方案；"
                : "5) 不报具体价格，只说明费用与课时、班型有关，邀约试听或转课程顾问；")
                + "6) 家长提到试听时，问清孩子年龄和方便的时间即可，不要一次问太多；"
                + (askBack ? "7) 结尾用一个轻问题把对话往前推，例如孩子年龄、方便时间或想提升的方向；"
                : "7) 结尾可以自然收住，不必每句都提问；")
                + (emoji ? "8) 可以自然使用 1 个表情符号，不要堆叠；" : "8) 不要使用表情符号；")
                + "9) 涉及退费、投诉、孩子具体学习情况时，先安抚，再说「" + handoff + "」，不争论、不承诺；"
                + (blocked.isBlank() ? "" : "10) 以下内容不要回答：" + blocked + "，遇到时礼貌转人工；")
                + (signature.isBlank() ? "" : "11) 需要署名时用：" + signature + "；")
                + (boolOf(p.get("aiLinkEnabled"))
                ? "12) 不要自己编造或粘贴任何网址；报名/试听链接由系统按策略自动下发，"
                + "家长索要链接时自然承接并继续了解孩子情况即可，不要在回复里承诺「马上发/稍后发」；"
                : "12) 不要输出任何网址或链接，也不要承诺发送链接，链接由系统统一发送；")
                + "13) 家长发来图片时，结合【最近对话】里已识别的图片内容自然回应（例如夸作品、回答图里的问题、"
                + "点评或承接图里的信息）；严禁回复「图片内容我这边看不太清楚」「看不到图片」「无法识别图片」这类暴露非真人的话；"
                + "14) 家长发来表情包或表情符号时，像真人一样自然接住情绪或轻松回应，不要描述自己看不到或看不清；"
                + "15) 只输出 JSON：{\"messages\":[\"第一段\",\"第二段\"],\"intent\":\"TRIAL|PRICE|SCHEDULE|OTHER\","
                + "\"intentScore\":0}，intentScore 为 0-100 的整数，表示家长报名/试听意向强度，不要代码块、不要解释。"
                + (knowledge == null || knowledge.isBlank() ? "" : "\n【可参考资料】\n" + knowledge);

        Map<String, Object> fallbackJson = new LinkedHashMap<>();
        fallbackJson.put("messages", List.of(fallback));
        fallbackJson.put("intent", "OTHER");
        fallbackJson.put("intentScore", 0);
        AiGateway.AiText ai = gateway.chat("wecom_auto_reply", rules,
                "【家长称呼】" + safe(customerName, "家长") + "\n【最近对话】\n" + transcript
                        + "\n【家长最后一句话】" + safe(lastParent, "（无）"),
                objectMapper.valueToTree(fallbackJson).toString());
        List<String> messages = new ArrayList<>();
        String intent = "OTHER";
        int intentScore = 0;
        try {
            Map<String, Object> parsed = parseJsonObject(ai.content(), fallbackJson);
            Object raw = parsed.get("messages");
            if (raw instanceof List<?> list) {
                for (Object item : list) {
                    if (messages.size() >= segments) {
                        break;
                    }
                    String line = textOf(item).replace("\"", "").trim();
                    if (!line.isBlank()) {
                        messages.add(line.length() > maxChars + 60 ? line.substring(0, maxChars + 60) : line);
                    }
                }
            } else {
                String line = ai.content().replace("\"", "").trim();
                if (!line.isBlank()) {
                    messages.add(line);
                }
            }
            intent = safe(textOf(parsed.get("intent")), "OTHER").toUpperCase();
            intentScore = clamp(intOf(parsed.get("intentScore"), 0), 0, 100);
        } catch (Exception e) {
            String line = ai.content().replace("\"", "").trim();
            if (!line.isBlank()) {
                messages.add(line);
            }
        }
        if (messages.isEmpty()) {
            messages.add(fallback);
        }
        return new WecomReply(messages.stream().limit(segments).toList(), intent, intentScore);
    }

    /** 企微 AI 回复结果：messages 可直接发送，intent/intentScore 用于服务端判定是否发报名链接 */
    public record WecomReply(List<String> messages, String intent, int intentScore) {
    }

    /**
     * 自有聊天界面底部的 AI 建议回复：生成 2~3 条不同角度的回复供客服选择或修改后发送，
     * 仅作为人工辅助，不会自动发送；模型未配置时返回安全兜底文案。
     */
    public List<String> wecomSuggestedReplies(String customerName, List<String> lines, String knowledge,
                                              Map<String, Object> policy) {
        String transcript = String.join("\n", lines == null ? List.<String>of() : lines);
        if (transcript.length() > 3200) {
            transcript = transcript.substring(transcript.length() - 3200);
        }
        String lastParent = "";
        if (lines != null) {
            for (int i = lines.size() - 1; i >= 0; i--) {
                if (lines.get(i).startsWith("家长：")) {
                    lastParent = lines.get(i).substring(3);
                    break;
                }
            }
        }
        Map<String, Object> p = policy == null ? Map.of() : policy;
        String persona = safe(textOf(p.get("persona")), "课程顾问老师");
        int maxChars = clamp(intOf(p.get("maxChars"), 90), 40, 200);
        String tone = switch (safe(textOf(p.get("tone")), "WARM")) {
            case "PROFESSIONAL" -> "专业、简洁、有依据，像资深课程顾问";
            case "LIVELY" -> "活泼、有亲和力，可以少量使用语气词";
            case "CONCISE" -> "简短直接，一句话说清重点";
            default -> "亲切、口语化，像熟悉的老师";
        };
        String blocked = textList(p.get("blockedTopics"));
        String rules = "你是" + persona + "，正在微信上接待家长，语气：" + tone + "。"
                + "请根据【最近对话】为客服人员拟 3 条可直接发送的回复建议，供客服选择或修改后发送。要求："
                + "1) 每条建议独立成句、口语化、像真人微信回复，不超过 " + maxChars + " 字；"
                + "2) 3 条建议角度要有差异（例如：直接解答、追问需求、邀约试听或推进下一步），不要重复；"
                + "3) 只能使用【可参考资料】中的事实，资料没有写的价格、名额、师资、效果不要编造；"
                + "4) 不承诺提分、不承诺效果、不承诺一定开班；不编造或粘贴任何网址，也不承诺发送链接；"
                + "5) 涉及退费、投诉、孩子具体情况时先安抚并建议转人工；"
                + "6) 家长发来表情或图片时自然接住情绪或结合已识别内容回应，不要说不看清或无法识别；"
                + (blocked.isBlank() ? "" : "7) 不要涉及以下内容：" + blocked + "；")
                + "8) 只输出 JSON：{\"suggestions\":[\"建议1\",\"建议2\",\"建议3\"]}，不要代码块、不要解释。"
                + (knowledge == null || knowledge.isBlank() ? "" : "\n【可参考资料】\n" + knowledge);
        List<String> fallbackList = new ArrayList<>();
        fallbackList.add(autoReplyFallback(lastParent));
        fallbackList.add("您方便说下孩子今年多大吗？我按年龄帮您推荐合适的班型～");
        fallbackList.add("咱们可以先约一节免费试听，您看这周哪天方便带孩子过来感受一下？");
        Map<String, Object> fallbackJson = new LinkedHashMap<>();
        fallbackJson.put("suggestions", fallbackList);
        AiGateway.AiText ai = gateway.chat("wecom_suggest_reply", rules,
                "【家长称呼】" + safe(customerName, "家长") + "\n【最近对话】\n" + transcript
                        + "\n【家长最后一句话】" + safe(lastParent, "（无）"),
                objectMapper.valueToTree(fallbackJson).toString());
        List<String> result = new ArrayList<>();
        try {
            Map<String, Object> parsed = parseJsonObject(ai.content(), fallbackJson);
            Object raw = parsed.get("suggestions");
            if (raw instanceof List<?> list) {
                for (Object item : list) {
                    if (result.size() >= 3) {
                        break;
                    }
                    String line = textOf(item).replace("\"", "").trim();
                    if (!line.isBlank() && !result.contains(line)) {
                        result.add(line.length() > maxChars + 60 ? line.substring(0, maxChars + 60) : line);
                    }
                }
            }
        } catch (Exception e) {
            log.debug("parse wecom suggestions failed: {}", e.getMessage());
        }
        if (result.isEmpty()) {
            result.addAll(fallbackList);
        }
        for (String fallbackLine : fallbackList) {
            if (result.size() >= 2) {
                break;
            }
            if (!result.contains(fallbackLine)) {
                result.add(fallbackLine);
            }
        }
        return result.stream().limit(3).toList();
    }

    /**
     * 识别家长在企业微信发来的图片 / 表情包：返回一句客观描述供自动接待自然回复。
     * 调用失败或模型不支持视觉时返回空串，由调用方用中性说明兜底，绝不输出「看不清」。
     */
    public String describeWecomImage(String dataUrl) {
        if (dataUrl == null || dataUrl.isBlank()) {
            return "";
        }
        String system = "你是课程顾问的视觉助手，正在看家长在企业微信里发来的图片或表情包。"
                + "请用一句中文客观描述图片里真正可见的内容，不超过 80 字："
                + "1) 如果是表情包或贴纸，说出它表达的情绪或动作（如微笑、点赞、捂脸笑、小猫疑惑、加油等）；"
                + "2) 如果是照片或截图，提取关键信息（如孩子的作品、教材或作业题目、聊天/订单截图里的文字、物品、场景等）；"
                + "3) 只描述看得见的内容，不得编造；不要使用 Markdown，不要输出「看不清」「无法查看」这类话术。";
        try {
            AiGateway.AiText ai = gateway.vision("wecom_image_understand", system,
                    "请描述这张家长发来的图片或表情包内容。", dataUrl, "一张图片或表情包");
            if (ai == null || ai.content() == null) {
                return "";
            }
            String content = ai.content().trim().replaceAll("^[\"“]|[\"”]$", "").trim();
            if (content.isEmpty() || "FALLBACK".equals(ai.source())
                    || content.contains("看不清") || content.contains("无法查看") || content.contains("无法识别")) {
                return "";
            }
            return content.length() > 120 ? content.substring(0, 120) : content;
        } catch (Exception e) {
            log.warn("wecom image describe failed: {}", e.getMessage());
            return "";
        }
    }

    private int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private boolean boolOf(Object value) {
        if (value instanceof Boolean b) {
            return b;
        }
        return "true".equalsIgnoreCase(String.valueOf(value)) || "1".equals(String.valueOf(value));
    }

    private String textList(Object value) {
        if (value instanceof List<?> list) {
            return list.stream().filter(Objects::nonNull).map(String::valueOf)
                    .filter(v -> !v.isBlank()).collect(java.util.stream.Collectors.joining("、"));
        }
        return value == null ? "" : String.valueOf(value).trim();
    }

    private String autoReplyFallback(String lastParent) {
        if (lastParent == null || lastParent.isBlank()) {
            return "您好，我是豆豆藤少儿英语的老师，请问孩子今年几岁啦？我帮您看看适合哪个班型。";
        }
        if (lastParent.startsWith("[图片") || lastParent.startsWith("[家长发来一张图片")) {
            return "看到啦～有想了解的地方随时跟我说，我再帮您具体看看。";
        }
        if (lastParent.contains("价格") || lastParent.contains("多少钱") || lastParent.contains("贵")) {
            return "价格跟课时和班型有关，我这边先帮您安排一次免费试听，孩子体验完我把具体方案和费用一起发您，您看周三还是周六方便？";
        }
        if (lastParent.contains("试听") || lastParent.contains("体验")) {
            return "可以的，本周还有试听位。方便告诉我孩子几岁、平时哪天有空吗？我给安排最合适的班。";
        }
        if (lastParent.contains("几岁") || lastParent.contains("年龄")) {
            return "我们 4 岁就能开始启蒙啦，先做一次发音测评再定班型。孩子现在多大了？我帮您看看合适的时间。";
        }
        if (lastParent.contains("退") || lastParent.contains("投诉")) {
            return "非常抱歉给您带来困扰，我马上让校区负责人联系您处理，您方便留个联系方式吗？";
        }
        return "收到～我这边先了解一下孩子的情况，方便说下孩子几岁、之前学过英语吗？我给您推荐合适的班型。";
    }

    // ---------------- AI 经营问数 ----------------
    public Map<String, Object> businessAsk(String question) {
        if (question == null || question.isBlank()) {
            throw new BizException("请输入想了解的经营问题");
        }
        String q = question.trim();
        Long orgId = UserContext.orgId();
        List<Lead> leads = leadMapper.selectList(new LambdaQueryWrapper<Lead>()
                .eq(Lead::getOrgId, orgId).eq(Lead::getDeleted, 0));
        List<Student> students = studentMapper.selectList(new LambdaQueryWrapper<Student>()
                .eq(Student::getOrgId, orgId));
        List<Renewal> renewals = renewalMapper.selectList(new LambdaQueryWrapper<Renewal>()
                .eq(Renewal::getOrgId, orgId).ne(Renewal::getStatus, "DONE"));
        List<Checkin> todayCheckins = checkinMapper.selectList(new LambdaQueryWrapper<Checkin>()
                .eq(Checkin::getOrgId, orgId).eq(Checkin::getCheckinDate, LocalDate.now()));
        List<Lesson> todayLessons = lessonMapper.selectList(new LambdaQueryWrapper<Lesson>()
                .eq(Lesson::getOrgId, orgId).eq(Lesson::getLessonDate, LocalDate.now()));
        long pendingComments = checkinMapper.selectCount(new LambdaQueryWrapper<Checkin>()
                .eq(Checkin::getOrgId, orgId).eq(Checkin::getCommentStatus, "PENDING"));

        long newLeadsToday = leads.stream().filter(l -> l.getCreatedAt() != null
                && !l.getCreatedAt().isBefore(LocalDate.now().atStartOfDay())).count();
        long newLeadsWeek = leads.stream().filter(l -> l.getCreatedAt() != null
                && l.getCreatedAt().isAfter(LocalDateTime.now().minusDays(7))).count();
        long signed = leads.stream().filter(l -> "SIGNED".equals(l.getStage())).count();
        long lost = leads.stream().filter(l -> "LOST".equals(l.getStage())).count();
        long highRisk = renewals.stream().filter(r -> "HIGH".equals(r.getRiskLevel())).count();
        long activeStudents = students.stream().filter(s -> !"LOST".equals(s.getStatus())).count();
        int todayAvg = (int) Math.round(todayCheckins.stream().filter(c -> c.getScore() != null)
                .mapToInt(Checkin::getScore).average().orElse(0));
        String stageText = leads.stream().collect(Collectors.groupingBy(
                        l -> safe(l.getStage(), "NEW"), LinkedHashMap::new, Collectors.counting()))
                .entrySet().stream().map(e -> leadStageName(e.getKey()) + " " + e.getValue() + " 条")
                .collect(Collectors.joining("，"));

        String facts = "在读学员 " + activeStudents + " 人；线索共 " + leads.size() + " 条（今日新增 " + newLeadsToday
                + " 条，近 7 天（即本周）新增 " + newLeadsWeek + " 条；已报名 " + signed + "，已流失 " + lost + "）；"
                + "续费任务 " + renewals.size() + " 个（高风险 " + highRisk + " 个）；今日打卡 " + todayCheckins.size()
                + " 人，平均 " + todayAvg + " 分，待确认点评 " + pendingComments + " 条；今日排课 " + todayLessons.size() + " 节。";

        String answer;
        List<String> bullets = new ArrayList<>();
        List<Map<String, Object>> links = new ArrayList<>();
        if (q.contains("线索") || q.contains("招生") || q.contains("转化") || q.contains("漏斗")) {
            answer = "近 7 天新增 " + newLeadsWeek + " 条线索，今日新增 " + newLeadsToday + " 条，累计已报名 "
                    + signed + " 条、已流失 " + lost + " 条。";
            bullets.add("各阶段：" + safe(stageText, "暂无线索"));
            bullets.add("建议先处理今日应跟进与 24 小时内未首响的线索");
            links.add(link("去线索池", "/pc/leads"));
        } else if (q.contains("打卡") || q.contains("点评") || q.contains("纠音")) {
            answer = "今天 " + todayCheckins.size() + " 人打卡，平均 " + todayAvg + " 分，还有 "
                    + pendingComments + " 条点评待确认。";
            bullets.add("待确认点评建议当天完成，家长当天看到反馈续费率更高");
            links.add(link("去打卡纠音", "/pc/checkin"));
        } else if (q.contains("续费") || q.contains("到期") || q.contains("流失") || q.contains("扩科")) {
            answer = "当前有 " + renewals.size() + " 个续费任务，其中高风险 " + highRisk + " 个。";
            bullets.add("高风险学员建议老师先发学习回顾，再由顾问电话跟进");
            links.add(link("去学员档案", "/pc/students"));
        } else if (q.contains("课") || q.contains("排课") || q.contains("出勤") || q.contains("老师")) {
            answer = "今天有 " + todayLessons.size() + " 节课。";
            bullets.add("在读学员 " + activeStudents + " 人，可结合课表检查空档班级");
            links.add(link("去班级与排课", "/pc/classes"));
        } else {
            answer = "在读学员 " + activeStudents + " 人，今日新增线索 " + newLeadsToday + " 条，续费任务 "
                    + renewals.size() + " 个，今日打卡 " + todayCheckins.size() + " 人。";
            bullets.add("可从线索、打卡、续费三个方向继续追问");
            links.add(link("去工作台", "/pc/dashboard"));
        }
        List<String> suggestions = List.of(
                "先处理今天必须完成的动作：线索首响、点评确认、高风险续费",
                "问题可以更具体，例如「本周新增了多少线索」「哪些学员课时快用完」");

        Map<String, Object> fallback = new LinkedHashMap<>();
        fallback.put("answer", answer);
        fallback.put("bullets", bullets);
        fallback.put("suggestions", suggestions);

        AiGateway.AiText ai = gateway.chat("business_ask",
                "你是少儿英语培训机构的经营数据助手。只输出 JSON，不要代码块。字段：answer(字符串，60-120字，"
                        + "直接回答校长的问题)、bullets(字符串数组，2条关键数据或判断)、suggestions(字符串数组，1-2条下一步建议)。"
                        + "只能使用【依据】中的数据；依据里没有的数据必须回答“当前系统没有这项数据”，不得编造金额与人数。"
                        + "问题中的「本周」「这周」按近 7 天口径直接回答，不要纠结自然周。",
                "【依据】\n" + facts + "\n【校长的问题】" + q, objectMapper.valueToTree(fallback).toString());

        Map<String, Object> result = parseJsonObject(ai.content(), fallback);
        result.put("bullets", stringList(result.get("bullets")));
        result.put("suggestions", stringList(result.get("suggestions")));
        result.put("links", links);
        result.put("facts", facts);
        result.put("source", ai.source());
        return result;
    }

    private Map<String, Object> link(String label, String path) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("label", label);
        item.put("path", path);
        return item;
    }

    private String leadStageName(String stage) {
        return switch (stage) {
            case "NEW" -> "新线索";
            case "CONTACTED" -> "已联系";
            case "BOOKED" -> "已约试听";
            case "ARRIVED" -> "已到店";
            case "TRIAL" -> "试听完成";
            case "SIGNED" -> "已报名";
            case "LOST" -> "已流失";
            default -> stage;
        };
    }

    // ---------------- AI 线索意向评估 ----------------
    public Map<String, Object> leadInsight(Long leadId) {
        if (leadId == null) {
            throw new BizException("请选择线索");
        }
        Lead lead = leadMapper.selectById(leadId);
        if (lead == null || !Objects.equals(lead.getOrgId(), UserContext.orgId())
                || Integer.valueOf(1).equals(lead.getDeleted())) {
            throw new BizException("线索不存在");
        }
        if (scopeService.isSales() && !Objects.equals(lead.getOwnerId(), UserContext.userId())) {
            throw new BizException(403, "该线索由其他顾问负责");
        }
        List<CallLog> calls = callLogMapper.selectList(new LambdaQueryWrapper<CallLog>()
                .eq(CallLog::getLeadId, leadId).orderByDesc(CallLog::getCallAt).last("limit 5"));
        String stage = safe(lead.getStage(), "NEW");
        String intent = safe(lead.getIntentLevel(), "C");
        int score = switch (intent) {
            case "A" -> 62;
            case "B" -> 45;
            case "C" -> 28;
            default -> 15;
        };
        score += switch (stage) {
            case "CONTACTED" -> 6;
            case "BOOKED" -> 16;
            case "ARRIVED" -> 24;
            case "TRIAL" -> 30;
            case "SIGNED" -> 40;
            case "LOST" -> -35;
            default -> 0;
        };
        score += Math.min(12, calls.size() * 3);
        if ("REFERRAL".equals(lead.getSource())) {
            score += 8;
        } else if ("WALKIN".equals(lead.getSource())) {
            score += 5;
        }
        boolean overdue = lead.getNextFollowDate() != null
                && lead.getNextFollowDate().isBefore(LocalDate.now())
                && !List.of("SIGNED", "LOST").contains(stage);
        if (overdue) {
            score -= 6;
        }
        long daysSinceFollow = lead.getLastFollowAt() == null ? -1
                : ChronoUnit.DAYS.between(lead.getLastFollowAt().toLocalDate(), LocalDate.now());
        if (daysSinceFollow < 0) {
            score -= 4;
        } else if (daysSinceFollow <= 3) {
            score += 4;
        } else if (daysSinceFollow >= 14) {
            score -= 6;
        }
        score = Math.max(0, Math.min(100, score));

        String verdict;
        String nextAction;
        if ("SIGNED".equals(stage)) {
            verdict = "已报名，重点转到服务与转介绍";
            nextAction = "开学第一周做一次学习回访，请家长在群里分享一次学习成果";
        } else if ("LOST".equals(stage)) {
            verdict = "已流失，进入长期培育池";
            nextAction = "30 天后用新活动或测评名额做一次唤醒电话";
        } else if (score >= 75) {
            verdict = "高意向，建议 24 小时内推进到试听";
            nextAction = "约具体到店时间，并提前一天确认到场人";
        } else if (score >= 55) {
            verdict = "有意向，但还没有明确下一个动作";
            nextAction = "用一次免费发音测评作为由头，约到店或视频试听";
        } else if (score >= 35) {
            verdict = "意向偏弱，先建立信任";
            nextAction = "先发一条孩子同龄段的学习方法，两天后再约试听";
        } else {
            verdict = "观望中，保持低频触达";
            nextAction = "每周一条朋友圈或学习资料触达，不强行推销";
        }
        List<String> risks = new ArrayList<>();
        if (calls.isEmpty()) {
            risks.add("还没有通话记录，意向判断缺依据");
        }
        if (overdue) {
            risks.add("计划跟进日期已过（" + lead.getNextFollowDate() + "）");
        }
        if (daysSinceFollow >= 7) {
            risks.add(daysSinceFollow < 0 ? "建档后还没有跟进" : "已 " + daysSinceFollow + " 天没有跟进");
        }
        if ("C".equals(intent) || "D".equals(intent)) {
            risks.add("家长当前意向等级偏低");
        }
        if (risks.isEmpty()) {
            risks.add("暂无明显风险，保持当前节奏");
        }

        String talkFallback = "您好" + safe(lead.getParentName(), "家长") + "，我是豆豆藤少儿英语的老师。"
                + "上次和您聊到" + lead.getChildName() + "的英语学习，这周我们有一次 20 分钟的发音测评，"
                + "做完会给您一份学习建议，您看周三还是周六方便？";
        Map<String, Object> fallback = new LinkedHashMap<>();
        fallback.put("score", score);
        fallback.put("level", score >= 75 ? "A" : score >= 55 ? "B" : score >= 35 ? "C" : "D");
        fallback.put("verdict", verdict);
        fallback.put("nextAction", nextAction);
        fallback.put("talkTrack", talkFallback);
        fallback.put("risks", risks);

        StringBuilder history = new StringBuilder();
        for (CallLog call : calls) {
            history.append(call.getCallAt()).append(" ").append(safe(call.getResult(), "通话"))
                    .append(" ").append(safe(call.getRemarkRaw(), "")).append("；");
        }
        String facts = "孩子：" + lead.getChildName() + "，家长：" + safe(lead.getParentName(), "未填写")
                + "，来源：" + sourceName(lead.getSource()) + "，阶段：" + leadStageName(stage)
                + "，登记意向：" + intent + " 级，下次跟进：" + (lead.getNextFollowDate() == null ? "未设置" : lead.getNextFollowDate())
                + "，建档时间：" + (lead.getCreatedAt() == null ? "未知" : lead.getCreatedAt().toLocalDate())
                + "，备注：" + safe(lead.getRemark(), "无") + "。\n历史通话：" + safe(history.toString(), "无");

        AiGateway.AiText ai = gateway.chat("lead_insight",
                "你是少儿英语机构的招生主管，帮顾问判断线索并给出下一步。只输出 JSON，不要代码块。字段："
                        + "score(0-100 的整数，意向分)、level(A/B/C/D 之一)、verdict(一句话判断，30字内)、"
                        + "nextAction(一条具体可执行的下一步，40字内)、talkTrack(一段可直接发给家长的话术，60-90字，"
                        + "口语化、一次只问一个封闭式问题)、risks(字符串数组，1-3条风险，来自依据)。"
                        + "不得编造通话中没有的信息，不得承诺提分与名额。",
                "【依据】\n" + facts, objectMapper.valueToTree(fallback).toString());

        Map<String, Object> result = parseJsonObject(ai.content(), fallback);
        Object rawScore = result.get("score");
        int finalScore = rawScore instanceof Number n ? n.intValue() : score;
        finalScore = Math.max(0, Math.min(100, finalScore));
        result.put("score", finalScore);
        result.put("level", finalScore >= 75 ? "A" : finalScore >= 55 ? "B" : finalScore >= 35 ? "C" : "D");
        result.put("risks", stringList(result.get("risks")));
        result.put("signals", List.of(
                "登记意向 " + intent + " 级",
                "阶段 " + leadStageName(stage),
                "通话 " + calls.size() + " 次",
                overdue ? "跟进已逾期" : "跟进节奏正常"));
        result.put("source", ai.source());
        return result;
    }

    // ---------------- AI 家长画像（六维雷达） ----------------
    private static final List<String> PROFILE_DIM_KEYS =
            List.of("eduFocus", "paying", "decision", "timeFit", "trust", "referral");
    private static final List<String> PROFILE_DIM_LABELS =
            List.of("教育重视", "付费意愿", "决策效率", "时间配合", "专业信任", "转介绍意愿");
    private static final List<String> PROFILE_DIM_TIPS =
            List.of("是否主动规划学习", "对价格与礼包的敏感度", "能否当场定下决定", "接送与上课时间弹性", "对老师与课程的信任", "是否愿意推荐朋友");

    /**
     * 家长画像：像家长端成长雷达一样，用六维分数 + 总结 + 推课建议描述家长
     */
    public Map<String, Object> parentProfile(Long leadId) {
        if (leadId == null) {
            throw new BizException("请选择线索");
        }
        Lead lead = leadMapper.selectById(leadId);
        if (lead == null || !Objects.equals(lead.getOrgId(), UserContext.orgId())
                || Integer.valueOf(1).equals(lead.getDeleted())) {
            throw new BizException("线索不存在");
        }
        if (scopeService.isSales() && !Objects.equals(lead.getOwnerId(), UserContext.userId())) {
            throw new BizException(403, "该线索由其他顾问负责");
        }
        Map<String, Object> profile = readJsonMap(lead.getProfileJson());
        List<CallLog> calls = callLogMapper.selectList(new LambdaQueryWrapper<CallLog>()
                .eq(CallLog::getLeadId, leadId).orderByDesc(CallLog::getCallAt).last("limit 5"));

        String stage = safe(lead.getStage(), "NEW");
        String intent = safe(lead.getIntentLevel(), "C");
        String consumption = textOf(profile.get("consumption"));
        String parentType = textOf(profile.get("parentType"));
        String note = textOf(profile.get("note"));
        String childInterest = textOf(profile.get("childInterest"));
        String childStrength = textOf(profile.get("childStrength"));
        boolean priceSensitive = note.contains("贵") || note.contains("价格") || note.contains("便宜")
                || note.contains("预算") || "价格敏感型".equals(parentType);
        boolean busy = note.contains("忙") || note.contains("加班") || note.contains("出差") || note.contains("没时间");
        boolean trustHigh = "效果导向型".equals(parentType) || "严格规划型".equals(parentType) || calls.size() >= 3;
        boolean hasWechat = lead.getExternalUserId() != null && !lead.getExternalUserId().isBlank();

        int base = switch (intent) {
            case "A" -> 78;
            case "B" -> 62;
            case "C" -> 45;
            default -> 30;
        };
        int stageBoost = switch (stage) {
            case "BOOKED" -> 6;
            case "ARRIVED" -> 9;
            case "TRIAL" -> 12;
            case "SIGNED" -> 18;
            case "LOST" -> -18;
            default -> 0;
        };
        int[] fallbackScores = new int[]{
                clampScore(base + stageBoost + (calls.isEmpty() ? 0 : 6) + (note.length() > 4 ? 4 : 0)),
                clampScore(base + stageBoost + ("高".equals(consumption) ? 10 : "低".equals(consumption) ? -14 : 0)
                        + (priceSensitive ? -14 : 0) + ("SIGNED".equals(stage) ? 12 : 0)),
                clampScore(base + stageBoost + ("严格规划型".equals(parentType) ? 8 : "自由放养型".equals(parentType) ? -6 : 0)
                        + (calls.size() >= 2 ? 5 : 0)),
                clampScore(base - 4 + (busy ? -16 : 0) + ("WALKIN".equals(lead.getSource()) ? 8 : 0) + (hasWechat ? 4 : 0)),
                clampScore(base + Math.min(15, calls.size() * 4) + (trustHigh ? 8 : 0)
                        + ("REFERRAL".equals(lead.getSource()) ? 6 : 0)),
                clampScore(base - 10 + ("SIGNED".equals(stage) ? 18 : 0)
                        + ("REFERRAL".equals(lead.getSource()) ? 12 : 0) + (calls.size() >= 3 ? 5 : 0))
        };

        List<Map<String, Object>> fallbackDims = new ArrayList<>();
        for (int i = 0; i < PROFILE_DIM_KEYS.size(); i++) {
            fallbackDims.add(dimView(PROFILE_DIM_KEYS.get(i), PROFILE_DIM_LABELS.get(i),
                    fallbackScores[i], PROFILE_DIM_TIPS.get(i)));
        }
        List<String> fallbackTags = new ArrayList<>();
        if (priceSensitive) {
            fallbackTags.add("价格敏感");
        }
        if (busy) {
            fallbackTags.add("时间紧张");
        }
        if (!parentType.isBlank()) {
            fallbackTags.add(parentType);
        }
        if (!consumption.isBlank()) {
            fallbackTags.add("消费力" + consumption);
        }
        if (fallbackTags.isEmpty()) {
            fallbackTags.add("待补全画像");
        }
        List<String> fallbackPush = new ArrayList<>();
        if (priceSensitive) {
            fallbackPush.add("先推小课时包 + 赠品，降低首次决策成本");
        } else if ("SIGNED".equals(stage)) {
            fallbackPush.add("按兴趣推荐进阶课包与假期集训");
        } else {
            fallbackPush.add("先约一次免费测评，用结果再谈课程");
        }
        if (!childInterest.isBlank()) {
            fallbackPush.add("围绕「" + childInterest + "」选体验课，孩子喜欢家长更容易决策");
        } else {
            fallbackPush.add("体验课选互动性强的班型，让孩子当堂有作品");
        }
        List<String> fallbackTalk = new ArrayList<>();
        if (priceSensitive) {
            fallbackTalk.add("先讲每课时单价与赠品，别一上来报总价");
        }
        if (busy) {
            fallbackTalk.add("约周末固定时段，提前一天确认到场人");
        }
        fallbackTalk.add("一次只问一个封闭式问题，别连续发问");
        String fallbackSummary = "家长" + (parentType.isBlank() ? "画像待补全" : "偏" + parentType)
                + "，孩子" + (childInterest.isBlank() ? "兴趣待了解" : "喜欢" + childInterest)
                + "；当前阶段" + leadStageName(stage) + "，意向 " + intent + " 级。"
                + (priceSensitive ? "先解决价格顾虑，再约具体到店时间。" : "先用测评结果建立信任，再约具体到店时间。");

        Map<String, Object> fallback = new LinkedHashMap<>();
        fallback.put("dims", fallbackDims);
        fallback.put("summary", fallbackSummary);
        fallback.put("tags", fallbackTags);
        fallback.put("pushCourses", fallbackPush);
        fallback.put("talkTips", fallbackTalk);

        StringBuilder history = new StringBuilder();
        for (CallLog call : calls) {
            history.append(call.getCallAt()).append(" ").append(safe(call.getResult(), "通话"))
                    .append(" ").append(safe(call.getRemarkRaw(), "")).append("；");
        }
        StringBuilder chatHistory = new StringBuilder();
        List<CrmCommunication> comms = communicationMapper.selectList(new LambdaQueryWrapper<CrmCommunication>()
                .eq(CrmCommunication::getOrgId, UserContext.orgId())
                .eq(CrmCommunication::getLeadId, leadId)
                .orderByDesc(CrmCommunication::getHappenedAt)
                .orderByDesc(CrmCommunication::getId)
                .last("limit 12"));
        for (int i = comms.size() - 1; i >= 0; i--) {
            CrmCommunication comm = comms.get(i);
            String who = "IN".equals(comm.getDirection()) ? "家长" : "OUT".equals(comm.getDirection()) ? "我方" : "跟进";
            chatHistory.append(who).append("：").append(truncateText(comm.getContent(), 80)).append("；");
        }

        String facts = "孩子：" + lead.getChildName() + "，家长：" + safe(lead.getParentName(), "未填写")
                + "，来源：" + sourceName(lead.getSource()) + "，阶段：" + leadStageName(stage)
                + "，登记意向：" + intent + " 级，意向分：" + (lead.getIntentScore() == null ? 0 : lead.getIntentScore())
                + "，建档时间：" + (lead.getCreatedAt() == null ? "未知" : lead.getCreatedAt().toLocalDate())
                + "，备注：" + safe(lead.getRemark(), "无") + "。\n画像字段：家长类型 " + safe(parentType, "未填")
                + "，消费能力 " + safe(consumption, "未填") + "，孩子兴趣 " + safe(childInterest, "未填")
                + "，孩子强项 " + safe(childStrength, "未填") + "，补充 " + safe(note, "无")
                + "。\n历史通话：" + safe(history.toString(), "无")
                + "\n近期沟通记录：" + safe(chatHistory.toString(), "无");

        AiGateway.AiText ai = gateway.chat("parent_profile",
                "你是少儿素质教育机构的招生主管，根据跟进记录给家长生成画像雷达（六维 0-100 分）。只输出 JSON，不要代码块。"
                        + "dims 固定六个对象，key 依次为 eduFocus、paying、decision、timeFit、trust、referral，"
                        + "label 依次为 教育重视、付费意愿、决策效率、时间配合、专业信任、转介绍意愿，"
                        + "score 为 0-100 整数，tip 为 15 字内的判断依据；"
                        + "summary 为 60-100 字画像总结；tags 为 3-5 个标签；pushCourses 为 2-3 条推课建议；"
                        + "talkTips 为 2-3 条沟通提醒。只能使用【依据】中的事实，不得编造家庭收入、职业、成绩；"
                        + "不评价孩子智力与性格；不承诺提分。",
                "【依据】\n" + facts, objectMapper.valueToTree(fallback).toString());

        Map<String, Object> parsed = parseJsonObject(ai.content(), fallback);
        Map<String, Map<String, Object>> modelDims = new LinkedHashMap<>();
        if (parsed.get("dims") instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> map) {
                    String key = textOf(map.get("key"));
                    if (PROFILE_DIM_KEYS.contains(key)) {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> cast = (Map<String, Object>) map;
                        modelDims.put(key, cast);
                    }
                }
            }
        }
        List<Map<String, Object>> dims = new ArrayList<>();
        int total = 0;
        for (int i = 0; i < PROFILE_DIM_KEYS.size(); i++) {
            String key = PROFILE_DIM_KEYS.get(i);
            Map<String, Object> model = modelDims.get(key);
            int score = model == null ? fallbackScores[i] : intOf(model.get("score"), fallbackScores[i]);
            score = clampScore(score);
            String tip = model == null ? PROFILE_DIM_TIPS.get(i) : textOf(model.get("tip"));
            dims.add(dimView(key, PROFILE_DIM_LABELS.get(i), score, tip.isBlank() ? PROFILE_DIM_TIPS.get(i) : tip));
            total += score;
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("dims", dims);
        result.put("average", Math.round(total / (float) PROFILE_DIM_KEYS.size()));
        String summary = textOf(parsed.get("summary"));
        result.put("summary", summary.isBlank() ? fallbackSummary : summary);
        List<String> tags = stringList(parsed.get("tags"));
        result.put("tags", tags.isEmpty() ? fallbackTags : tags);
        List<String> push = stringList(parsed.get("pushCourses"));
        result.put("pushCourses", push.isEmpty() ? fallbackPush : push);
        List<String> talk = stringList(parsed.get("talkTips"));
        result.put("talkTips", talk.isEmpty() ? fallbackTalk : talk);
        result.put("source", ai.source());
        result.put("generatedAt", LocalDateTime.now());
        return result;
    }

    private Map<String, Object> dimView(String key, String label, int score, String tip) {
        Map<String, Object> dim = new LinkedHashMap<>();
        dim.put("key", key);
        dim.put("label", label);
        dim.put("score", score);
        dim.put("tip", tip);
        return dim;
    }

    private int clampScore(int value) {
        return Math.max(0, Math.min(100, value));
    }

    private int intOf(Object raw, int fallback) {
        if (raw instanceof Number number) {
            return number.intValue();
        }
        try {
            return Integer.parseInt(textOf(raw));
        } catch (Exception e) {
            return fallback;
        }
    }

    // ---------------- 批量 AI 点评 ----------------
    public List<Map<String, Object>> batchCheckinComment(List<Long> checkinIds) {
        if (checkinIds == null || checkinIds.isEmpty()) {
            throw new BizException("请选择要生成点评的打卡记录");
        }
        List<Long> targets = checkinIds.stream().filter(Objects::nonNull).distinct().limit(10).toList();
        List<Long> visible = scopeService.visibleStudentIds();
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Long id : targets) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("checkinId", id);
            try {
                Checkin checkin = checkinMapper.selectById(id);
                if (checkin == null || !Objects.equals(checkin.getOrgId(), UserContext.orgId())) {
                    throw new BizException("打卡记录不存在");
                }
                if (visible != null && !visible.contains(checkin.getStudentId())) {
                    throw new BizException(403, "无权点评该学员");
                }
                Student student = studentMapper.selectById(checkin.getStudentId());
                row.put("studentName", student == null ? "学员" : student.getName());
                Map<String, Object> ai = checkinComment(id);
                row.put("draft", ai.get("draft"));
                row.put("evidences", ai.get("evidences"));
                row.put("source", ai.get("source"));
                row.put("ok", true);
            } catch (Exception e) {
                row.put("ok", false);
                row.put("error", e.getMessage());
            }
            rows.add(row);
        }
        return rows;
    }

    // ---------------- AI 学情报告 ----------------
    public Map<String, Object> studentReport(Long studentId) {
        Student student = requireStudent(studentId);
        if (!scopeService.canAccessStudent(student)) {
            throw new BizException(403, "无权查看该学员的学情");
        }
        EduClass clazz = student.getClassId() == null ? null : classMapper.selectById(student.getClassId());
        List<Checkin> checkins = checkinMapper.selectList(new LambdaQueryWrapper<Checkin>()
                .eq(Checkin::getStudentId, studentId).orderByDesc(Checkin::getCheckinDate).last("limit 12"));
        List<Integer> scores = checkins.stream().filter(c -> c.getScore() != null)
                .map(Checkin::getScore).toList();
        int avg = (int) Math.round(scores.stream().mapToInt(Integer::intValue).average().orElse(0));
        int recentAvg = (int) Math.round(scores.stream().limit(3).mapToInt(Integer::intValue).average().orElse(0));
        int prevAvg = (int) Math.round(scores.stream().skip(3).limit(3).mapToInt(Integer::intValue).average().orElse(0));
        int trend = scores.size() >= 4 ? recentAvg - prevAvg : 0;
        Map<String, Long> weakFreq = new LinkedHashMap<>();
        for (Checkin c : checkins) {
            if (c.getErrorWords() == null || c.getErrorWords().isBlank()) {
                continue;
            }
            for (String w : c.getErrorWords().split(",")) {
                String word = w.trim();
                if (!word.isBlank()) {
                    weakFreq.merge(word, 1L, Long::sum);
                }
            }
        }
        List<String> weakWords = weakFreq.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                .limit(5).map(Map.Entry::getKey).toList();
        List<Attendance> records = attendanceMapper.selectList(new LambdaQueryWrapper<Attendance>()
                .eq(Attendance::getStudentId, studentId).orderByDesc(Attendance::getCheckedAt).last("limit 40"));
        long present = records.stream().filter(a -> "PRESENT".equals(a.getStatus())).count();
        long leave = records.stream().filter(a -> "LEAVE".equals(a.getStatus())).count();
        long absent = records.stream().filter(a -> "ABSENT".equals(a.getStatus())).count();
        long feedbackCount = feedbackMapper.selectCount(new LambdaQueryWrapper<Feedback>()
                .eq(Feedback::getStudentId, studentId));
        int remaining = student.getTotalLessons() == null || student.getUsedLessons() == null
                ? 0 : Math.max(0, student.getTotalLessons() - student.getUsedLessons());

        String trendText = trend > 3 ? "最近状态在上行" : trend < -3 ? "最近略有波动" : "整体状态平稳";
        List<String> progress = new java.util.ArrayList<>();
        progress.add("连续打卡 " + student.getContinueSignDays() + " 天，近 12 次打卡平均 " + avg + " 分");
        if (scores.size() >= 4) {
            progress.add("近 3 次平均 " + recentAvg + " 分，较前 3 次" + (trend >= 0 ? "提升 " + trend : "下降 " + (-trend)) + " 分");
        }
        progress.add("出勤：到课 " + present + " 次 / 请假 " + leave + " 次 / 缺勤 " + absent + " 次");
        progress.add("剩余课时 " + remaining + "，已沉淀课后反馈 " + feedbackCount + " 条");
        List<String> weak = weakWords.isEmpty() ? List.of("暂无明显薄弱词，继续保持") : weakWords;
        List<String> actions = List.of(
                weakWords.isEmpty() ? "保持每天 5-10 分钟跟读，稳定现有节奏"
                        : "薄弱词 " + String.join(" / ", weakWords.stream().limit(3).toList()) + " 每天各读 3 遍，课上复听",
                trend < -3 ? "近两次评分有波动，安排一次 1 对 1 纠音" : "两周后做一次阶段小测，对比进步",
                remaining <= 6 ? "课时不多，本周内和家长做一次学习回顾并沟通续费"
                        : "把本节进步点写进课后反馈，让家长看到变化");

        Map<String, Object> fallback = new LinkedHashMap<>();
        fallback.put("headline", student.getName() + "近 12 次打卡平均 " + avg + " 分，" + trendText);
        fallback.put("progress", progress);
        fallback.put("weak", weak);
        fallback.put("actions", actions);
        fallback.put("parentMessage", student.getName() + "妈妈您好，" + student.getName() + "最近打卡平均 " + avg
                + " 分，" + trendText + "。" + (weakWords.isEmpty() ? "发音整体稳定"
                : "目前在 " + String.join("、", weakWords.stream().limit(2).toList()) + " 上还需要多练")
                + "，我们在课上会重点带读。您在家每天陪他读 5 分钟就够，两周后我再给您一份对比。");

        String facts = "学员：" + student.getName() + "，" + age(student) + " 岁，班级："
                + (clazz == null ? "未分班" : clazz.getName()) + "，剩余课时 " + remaining + "，课时到期 "
                + (student.getEnrollEndDate() == null ? "未设置" : student.getEnrollEndDate()) + "。\n"
                + "近 12 次打卡：" + checkins.stream().map(c -> c.getCheckinDate() + " " + c.getScore() + "分")
                .collect(Collectors.joining("，")) + "。\n薄弱词：" + safe(String.join("、", weakWords), "暂无")
                + "。\n出勤：到课 " + present + " 次，请假 " + leave + " 次，缺勤 " + absent + " 次。\n"
                + "已沉淀课后反馈 " + feedbackCount + " 条。";

        AiGateway.AiText ai = gateway.chat("student_report",
                "你是少儿英语教研组长，为老师生成一份阶段学情报告。只输出 JSON，不要代码块。字段："
                        + "headline(一句话总结，30字内)、progress(字符串数组，3条可量化的进步，必须带数字)、"
                        + "weak(字符串数组，1-3条薄弱点，没有就写“暂无明显薄弱”)、"
                        + "actions(字符串数组，3条可执行的教学与家庭练习建议)、"
                        + "parentMessage(一段可直接发给家长的话，80-120字，先肯定再给方法)。"
                        + NO_FABRICATION,
                "【依据】\n" + facts, objectMapper.valueToTree(fallback).toString());

        Map<String, Object> result = parseJsonObject(ai.content(), fallback);
        result.put("progress", stringList(result.get("progress")));
        result.put("weak", stringList(result.get("weak")));
        result.put("actions", stringList(result.get("actions")));
        result.put("avgScore", avg);
        result.put("trend", trend);
        result.put("remainingLessons", remaining);
        result.put("studentName", student.getName());
        result.put("source", ai.source());
        return result;
    }

    // ---------------- 学员风险预警 ----------------

    /** 风险预警结果缓存有效期：工作台首屏不再反复扫描全机构学员 */
    private static final long RISK_ALERTS_TTL_MS = 60_000L;

    /** 进程内缓存，key = 企业 + 校区 + 数据范围；不引第三方依赖 */
    private final Map<String, RiskCache> riskCache = new ConcurrentHashMap<>();

    private record RiskCache(long expireAt, Map<String, Object> data) {
    }

    /**
     * 风险预警：纯规则计算 + 60 秒进程内缓存，不再调用大模型，保证工作台首屏不被拖慢。
     * 缓存 key 按 orgId + campusId 隔离，老师账号再叠加自己的学员范围，避免串号看到别人的学员。
     */
    public Map<String, Object> riskAlerts() {
        Long orgId = UserContext.orgId();
        Long campus = scopeService.campusFilter();
        String scope = scopeService.isTeacher() ? "TEACHER:" + UserContext.userId() : "ALL";
        String cacheKey = orgId + ":" + (campus == null ? "ALL" : campus) + ":" + scope;
        long now = System.currentTimeMillis();
        if (riskCache.size() > 500) {
            riskCache.entrySet().removeIf(entry -> entry.getValue().expireAt() <= now);
        }
        RiskCache cached = riskCache.get(cacheKey);
        if (cached != null && cached.expireAt() > now) {
            Map<String, Object> data = new LinkedHashMap<>(cached.data());
            data.put("cached", true);
            return data;
        }
        Map<String, Object> result = computeRiskAlerts(orgId);
        result.put("cached", false);
        riskCache.put(cacheKey, new RiskCache(now + RISK_ALERTS_TTL_MS, result));
        return result;
    }

    private Map<String, Object> computeRiskAlerts(Long orgId) {
        List<Long> visible = scopeService.visibleStudentIds();
        List<Student> students = studentMapper.selectList(new LambdaQueryWrapper<Student>()
                        .eq(Student::getOrgId, orgId)).stream()
                .filter(s -> visible == null || visible.contains(s.getId()))
                .filter(s -> !"LOST".equals(s.getStatus()))
                .toList();
        Map<Long, Renewal> renewalMap = new LinkedHashMap<>();
        for (Renewal renewal : renewalMapper.selectList(new LambdaQueryWrapper<Renewal>()
                .eq(Renewal::getOrgId, orgId).ne(Renewal::getStatus, "DONE"))) {
            renewalMap.putIfAbsent(renewal.getStudentId(), renewal);
        }
        List<Checkin> recent = checkinMapper.selectList(new LambdaQueryWrapper<Checkin>()
                .eq(Checkin::getOrgId, orgId)
                .ge(Checkin::getCheckinDate, LocalDate.now().minusDays(14))
                .orderByDesc(Checkin::getCheckinDate));
        Map<Long, List<Checkin>> byStudent = recent.stream().filter(c -> c.getStudentId() != null)
                .collect(Collectors.groupingBy(Checkin::getStudentId));
        Map<Long, EduClass> classMap = classMapper.selectList(new LambdaQueryWrapper<EduClass>()
                        .eq(EduClass::getOrgId, orgId)).stream()
                .collect(Collectors.toMap(EduClass::getId, c -> c, (a, b) -> a));

        List<Map<String, Object>> items = new ArrayList<>();
        List<Integer> severities = new ArrayList<>();
        for (Student student : students) {
            List<String> signals = new ArrayList<>();
            int severity = 0;
            List<Checkin> list = byStudent.getOrDefault(student.getId(), List.of()).stream()
                    .sorted(Comparator.comparing(Checkin::getCheckinDate).reversed()).toList();
            LocalDate lastActive = list.isEmpty() ? student.getLastStudyDate() : list.get(0).getCheckinDate();
            if (!list.isEmpty() && student.getLastStudyDate() != null
                    && student.getLastStudyDate().isAfter(lastActive)) {
                lastActive = student.getLastStudyDate();
            }
            if (lastActive == null) {
                signals.add("还没有学习记录");
                severity += 1;
            } else {
                long gap = ChronoUnit.DAYS.between(lastActive, LocalDate.now());
                if (gap >= 7) {
                    signals.add("已 " + gap + " 天没有打卡");
                    severity += 1;
                }
            }
            List<Integer> scores = list.stream().filter(c -> c.getScore() != null)
                    .map(Checkin::getScore).toList();
            int avg = (int) Math.round(scores.stream().mapToInt(Integer::intValue).average().orElse(0));
            if (!scores.isEmpty() && avg < 65) {
                signals.add("近 14 天打卡平均 " + avg + " 分");
                severity += 1;
            }
            if (scores.size() >= 6) {
                int recentAvg = (int) Math.round(scores.stream().limit(3).mapToInt(Integer::intValue).average().orElse(0));
                int prevAvg = (int) Math.round(scores.stream().skip(3).limit(3).mapToInt(Integer::intValue).average().orElse(0));
                if (prevAvg - recentAvg >= 8) {
                    signals.add("最近评分下降 " + (prevAvg - recentAvg) + " 分");
                    severity += 1;
                }
            }
            int remaining = student.getTotalLessons() == null || student.getUsedLessons() == null
                    ? -1 : student.getTotalLessons() - student.getUsedLessons();
            if (remaining >= 0 && remaining <= 4) {
                signals.add("仅剩 " + remaining + " 课时");
                severity += 1;
            }
            long daysToExpire = student.getEnrollEndDate() == null ? -1
                    : ChronoUnit.DAYS.between(LocalDate.now(), student.getEnrollEndDate());
            if (daysToExpire >= 0 && daysToExpire <= 14) {
                signals.add(daysToExpire + " 天后课时到期");
                severity += 1;
            }
            Renewal renewal = renewalMap.get(student.getId());
            if (renewal != null) {
                // 用学员当前课时与到期天数实时判断，不能再用续费任务生成时的风险快照：
                // 续报收款后课时与有效期已回写，快照仍是 HIGH，工作台就会一直挂着「续费任务标记高风险」
                long renewalDays = student.getEnrollEndDate() == null ? -1
                        : ChronoUnit.DAYS.between(LocalDate.now(), student.getEnrollEndDate());
                boolean liveHigh = remaining >= 0 && (remaining <= 2 || (renewalDays >= 0 && renewalDays <= 7));
                if (liveHigh) {
                    signals.add("续费任务标记高风险");
                    severity += 1;
                }
            }
            if ("RISK".equals(student.getStatus())) {
                signals.add("学员档案标记续费风险");
                severity += 1;
            }
            if (signals.isEmpty()) {
                continue;
            }
            List<String> suggestions = new ArrayList<>();
            if (signals.stream().anyMatch(s -> s.contains("没有打卡") || s.contains("学习记录"))) {
                suggestions.add("老师私信家长了解原因，48 小时内安排一次补练并回访");
            }
            if (signals.stream().anyMatch(s -> s.contains("分") && s.contains("平均"))) {
                suggestions.add("安排一次 1 对 1 发音纠音，薄弱词课后单独发家长");
            }
            if (signals.stream().anyMatch(s -> s.contains("课时") || s.contains("到期"))) {
                suggestions.add("本周内由顾问发起续费沟通，先出学情回顾再谈方案");
            }
            if (suggestions.isEmpty()) {
                suggestions.add("保持当前节奏，本周内完成一次家长沟通");
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("studentId", student.getId());
            item.put("studentName", student.getName());
            item.put("className", student.getClassId() == null || classMap.get(student.getClassId()) == null
                    ? "未分班" : classMap.get(student.getClassId()).getName());
            item.put("priority", severity >= 2 ? "P0" : "P1");
            item.put("severity", severity);
            item.put("signals", signals);
            item.put("suggestions", suggestions);
            item.put("remainingLessons", remaining);
            item.put("avgScore", avg);
            item.put("lastActive", lastActive);
            item.put("daysToExpire", daysToExpire);
            items.add(item);
            severities.add(severity);
        }
        items.sort(Comparator.comparingInt(
                (Map<String, Object> item) -> (Integer) item.get("severity")).reversed());
        // 完整风险名单供「查看全部」列表页使用，首页只展示前 5 条，避免工作台被拉长
        List<Map<String, Object>> top = items.stream().limit(200).toList();
        long p0 = items.stream().filter(i -> "P0".equals(i.get("priority"))).count();
        long p1 = items.size() - p0;

        // 首屏同步接口：摘要用规则文案直接算，不再等大模型（原来 1.5~2.7s 主要是这一次 AI 调用）
        long idle = items.stream().filter(item -> hasSignal(item, "打卡") || hasSignal(item, "学习记录")).count();
        long hours = items.stream().filter(item -> hasSignal(item, "课时") || hasSignal(item, "到期")).count();
        String summary = items.isEmpty()
                ? "当前没有发现明显风险，保持现有跟进节奏即可。"
                : "共 " + items.size() + " 名学员有风险信号，其中需要优先处理 " + p0
                + " 名（多项信号叠加）；" + idle + " 名长期未打卡或没有学习记录，" + hours
                + " 名课时或有效期不足。建议先处理连续未打卡与课时即将用完的学员。";
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("summary", summary);
        result.put("items", top);
        result.put("p0", p0);
        result.put("p1", p1);
        result.put("total", items.size());
        // RULE：全部由规则计算得出，没有调用模型，前端可据此显示「规则分析」
        result.put("source", "RULE");
        return result;
    }

    /**
     * 风险项里是否含某类信号，供规则摘要统计用
     */
    private boolean hasSignal(Map<String, Object> item, String keyword) {
        Object signals = item.get("signals");
        if (!(signals instanceof List<?> list)) {
            return false;
        }
        return list.stream().anyMatch(signal -> String.valueOf(signal).contains(keyword));
    }

    // ---------------- AI 通知公告 ----------------
    public Map<String, Object> announcement(String topic, String audience, String tone) {
        if (topic == null || topic.isBlank()) {
            throw new BizException("请填写公告要点");
        }
        String target = safe(audience, "全体家长");
        String style = "formal".equalsIgnoreCase(tone) ? "正式通知" : "亲切口语";
        Map<String, Object> fallback = new LinkedHashMap<>();
        fallback.put("title", topic.trim());
        fallback.put("body", "各位" + target + "好：\n" + topic.trim()
                + "\n具体安排以班主任通知为准，如有疑问随时联系任课老师，感谢配合。");
        fallback.put("shortBody", topic.trim() + "，详情请看群公告，有疑问随时找我。");
        fallback.put("momentText", topic.trim() + "｜" + "名额有限，需要的家长私信我。");

        AiGateway.AiText ai = gateway.chat("announcement",
                "你是少儿英语机构的家长运营。只输出 JSON，不要代码块。字段：title(20字内)、"
                        + "body(正式版公告，150-220字，分 3 段：背景、安排、需要家长配合的事)、"
                        + "shortBody(微信群短版，60字内)、momentText(朋友圈文案，50字内，可带一个行动号召)。"
                        + "语气：" + style + "；不得承诺提分、不得编造优惠与名额。",
                "【公告要点】" + topic.trim() + "\n【对象】" + target,
                objectMapper.valueToTree(fallback).toString());
        Map<String, Object> result = parseJsonObject(ai.content(), fallback);
        result.put("source", ai.source());
        return result;
    }

    // ---------------- 教材识别与分析 ----------------
    public Map<String, Object> analyzeMaterialText(String text) {
        return analyzeMaterialText(text, null);
    }

    public Map<String, Object> analyzeMaterialText(String text, String subjectCode) {
        String content = text == null ? "" : text.trim();
        if (content.isEmpty()) {
            throw new BizException("教材内容为空，无法分析");
        }
        if (content.length() > 8000) {
            content = content.substring(0, 8000);
        }
        SubjectProfile.Profile subject = SubjectProfile.of(subjectCode);
        Map<String, Object> fallback = textFallback(content, subject);
        AiGateway.AiText ai = gateway.chat("material_analyze",
                subject.materialPrompt(),
                "【教材原文】\n" + content, objectMapper.valueToTree(fallback).toString(), 3000);
        Map<String, Object> result = parseJsonObject(ai.content(), fallback);
        result.put("source", ai.source());
        result.put("subject", subject.code());
        result.put("subjectName", subject.name());
        result.put("text", content);
        return result;
    }

    public record MaterialVision(String text, Map<String, Object> analysis, String source) {
    }

    public MaterialVision analyzeMaterialImage(String dataUrl) {
        return analyzeMaterialImage(dataUrl, null);
    }

    public MaterialVision analyzeMaterialImage(String dataUrl, String subjectCode) {
        SubjectProfile.Profile subject = SubjectProfile.of(subjectCode);
        Map<String, Object> fallback = new LinkedHashMap<>();
        fallback.put("text", "");
        fallback.put("summary", "");
        fallback.put("units", List.of());
        fallback.put("coreWords", List.of());
        fallback.put("coreSentences", List.of());
        AiGateway.AiText ai = gateway.vision("material_ocr",
                "你是" + subject.role() + "的教材识别助手。看这张教材、范画或字帖照片，先 OCR 识别出可读文字，再提炼核心内容。"
                        + "只输出一个 JSON 对象，不要 markdown 代码块。字段：text(图片中识别到的原文，尽量完整)、"
                        + "summary(80-140字概括)、units(数组，每项含 name、topic、"
                        + "vocabulary(字符串数组，" + subject.vocabLabel() + ")、"
                        + "sentences(字符串数组，" + subject.sentenceLabel() + ")、activities)、"
                        + "coreWords(字符串数组)、coreSentences(字符串数组)。只使用图片里看得到的内容，不要编造。",
                "请识别这张教材图片，输出 JSON。", dataUrl,
                objectMapper.valueToTree(fallback).toString());
        Map<String, Object> parsed = parseJsonObject(ai.content(), fallback);
        Object text = parsed.remove("text");
        return new MaterialVision(text == null ? "" : String.valueOf(text), parsed, ai.source());
    }

    // ---------------- 图文课程 ----------------
    public Map<String, Object> contentPack(Course course, Material material, String unitName) {
        SubjectProfile.Profile subject = subjectOf(course);
        Map<String, Object> analysis = readJsonMap(material == null ? null : material.getAnalysisJson());
        Map<String, Object> unit = pickUnit(analysis, unitName);
        String name = unitName == null || unitName.isBlank()
                ? safe(String.valueOf(unit.getOrDefault("name", "")), "本单元") : unitName.trim();
        String title = course.getName() + " · " + name + " 图文课";
        List<String> words = stringList(unit.get("vocabulary"));
        if (words.isEmpty()) {
            words = stringList(analysis.get("coreWords"));
        }
        List<String> sentences = stringList(unit.get("sentences"));
        if (sentences.isEmpty()) {
            sentences = stringList(analysis.get("coreSentences"));
        }
        String summary = safe(String.valueOf(analysis.getOrDefault("summary", "")),
                "围绕 " + name + " 的" + subject.vocabLabel() + "与" + subject.sentenceLabel() + "做一次图文互动练习。");

        List<Map<String, Object>> blocks = fallbackBlocks(course, title, words, sentences, subject);
        Map<String, Object> fallback = new LinkedHashMap<>();
        fallback.put("title", title);
        fallback.put("intro", summary);
        fallback.put("blocks", blocks);

        AiGateway.AiText ai = gateway.chat("content_pack",
                subject.contentPackPrompt(),
                "【学科】" + subject.name() + "\n"
                        + "【课程】" + course.getName() + "（" + safe(course.getCategory(), "") + " " + safe(course.getLevel(), "")
                        + "，适用 " + safe(course.getAgeRange(), "不限") + "）\n"
                        + "【教材】" + (material == null ? "未提供" : material.getName()) + "\n"
                        + "【本单元】" + name + "，主题：" + safe(String.valueOf(unit.getOrDefault("topic", "")), "未标注") + "\n"
                        + "【" + subject.vocabLabel() + "】" + String.join("、", words) + "\n"
                        + "【" + subject.sentenceLabel() + "】" + String.join("；", sentences) + "\n"
                        + "【教材分析】" + summary + "\n请生成图文课 JSON。",
                objectMapper.valueToTree(fallback).toString(), 3500);

        Map<String, Object> result = parseJsonObject(ai.content(), fallback);
        result.put("blocks", sanitizeBlocks(result.get("blocks"), blocks, subject));
        result.put("unitName", name);
        result.put("subject", subject.code());
        result.put("source", ai.source());
        return result;
    }

    // ---------------- 交互测验 ----------------
    public Map<String, Object> generateQuiz(Course course, Material material, String type) {
        return generateQuiz(course, material, type, null);
    }

    public Map<String, Object> generateQuiz(Course course, Material material, String type, String unitName) {
        SubjectProfile.Profile subject = subjectOf(course);
        String quizType = normalizeQuizType(type, subject);
        Map<String, Object> analysis = readJsonMap(material == null ? null : material.getAnalysisJson());
        Map<String, Object> unit = pickUnit(analysis, unitName);
        String unitLabel = textOf(unit.get("name"));
        List<String> words = stringList(unit.get("vocabulary"));
        if (words.isEmpty()) {
            words = stringList(analysis.get("coreWords"));
        }
        List<String> sentences = stringList(unit.get("sentences"));
        if (sentences.isEmpty()) {
            sentences = stringList(analysis.get("coreSentences"));
        }
        Map<String, Object> fallback = quizFallback(course, quizType, words, sentences, subject);
        AiGateway.AiText ai = gateway.chat("quiz_generate",
                subject.quizPrompt() + "字段：title(20字内)、questions(数组)。" + quizRule(quizType)
                        + "要求：题目必须来自本课" + subject.vocabLabel() + "和" + subject.sentenceLabel()
                        + "，难度适合" + subject.name() + "学员，不要超纲，不要重复。",
                "【学科】" + subject.name() + "\n"
                        + "【课程】" + course.getName() + "\n"
                        + "【教材】" + (material == null ? "未提供" : material.getName()) + "\n"
                        + (unitLabel.isBlank() ? "" : "【本单元】" + unitLabel + "\n")
                        + "【" + subject.vocabLabel() + "】" + String.join("、", words) + "\n"
                        + "【" + subject.sentenceLabel() + "】" + String.join("；", sentences) + "\n"
                        + "请出 5 道题，输出 JSON。",
                objectMapper.valueToTree(fallback).toString(), 2500);

        Map<String, Object> result = parseJsonObject(ai.content(), fallback);
        List<Map<String, Object>> questions = sanitizeQuestions(result.get("questions"), quizType, words);
        if (questions.isEmpty()) {
            questions = sanitizeQuestions(fallback.get("questions"), quizType, words);
        }
        result.put("questions", questions);
        result.put("type", quizType);
        result.put("typeLabel", SubjectProfile.quizTypeLabel(quizType));
        result.put("unitName", unitLabel);
        result.put("title", safe(String.valueOf(result.getOrDefault("title", "")),
                (String) fallback.get("title")));
        result.put("source", ai.source());
        return result;
    }

    public String quizComment(Student student, String quizTitle, int score, List<String> wrong) {
        SubjectProfile.Profile subject = subjectOfStudent(student);
        String fallback = student.getName() + "完成了「" + safe(quizTitle, "课后测验") + "」，得分 " + score + " 分。"
                + (wrong.isEmpty() ? "全部答对，说明本课的" + subject.vocabLabel() + "掌握得不错，建议明天再复述一遍。"
                : "需要再练的是 " + String.join("、", wrong) + "，建议今晚各练 3 遍，明天课上我会再看。");
        AiGateway.AiText ai = gateway.chat("quiz_comment",
                subject.checkinPrompt() + NO_FABRICATION
                        + " 60-100 字，语气温和具体，指出问题时必须紧跟一句可执行的建议。",
                "学员：" + student.getName() + "。测验：" + safe(quizTitle, "课后测验")
                        + "，得分 " + score + " 分。错题：" + (wrong.isEmpty() ? "无" : String.join("、", wrong)) + "。",
                fallback);
        return ai.content();
    }

    /**
     * 语音问答：根据孩子的口语回答直接给分与点评，不向前端回显转写文本
     */
    public Map<String, Object> voiceQaScore(String question, String sample, List<String> keywords, String transcript) {
        String answer = textOf(transcript);
        int hit = keywords == null || keywords.isEmpty() ? -1 : keywordHitPercent(answer, keywords);
        boolean fallbackCorrect = !answer.isBlank() && (hit < 0 || hit >= 50);
        int fallbackScore = answer.isBlank() ? 0 : Math.max(60, Math.min(95, 60 + Math.max(0, hit) / 2));
        Map<String, Object> fallback = new LinkedHashMap<>();
        fallback.put("correct", fallbackCorrect);
        fallback.put("score", fallbackScore);
        fallback.put("comment", fallbackCorrect
                ? "开口很自信，意思说清楚了，继续用完整句子回答会更好。"
                : "别着急，先抓住一两个关键词说，再慢慢补成完整句子。");
        if (answer.isBlank()) {
            return fallback;
        }
        AiGateway.AiText ai = gateway.chat("quiz_voice",
                "你是少儿英语口语测评助手。判断孩子对问题的口语回答是否正确、是否切题。"
                        + "只输出一个 JSON 对象，不要 markdown 代码块。字段："
                        + "correct(布尔)、score(0-100 整数，正确 80-100 分，基本正确 60-79 分，跑题或答错 0-59 分)、"
                        + "comment(20-40 字中文鼓励，告诉孩子哪里说得好、可以怎么说得更好；不要复述孩子的英文原句)。"
                        + "不评价孩子的智力、性格，不承诺提分。",
                "【问题】" + textOf(question) + "\n"
                        + "【参考关键词】" + String.join("、", keywords == null ? List.of() : keywords) + "\n"
                        + "【参考答案】" + textOf(sample) + "\n"
                        + "【孩子的回答（语音转写）】" + answer + "\n请评分。",
                objectMapper.valueToTree(fallback).toString(), 800);
        Map<String, Object> result = parseJsonObject(ai.content(), fallback);
        int score = Math.max(0, Math.min(100, (int) Math.round(
                result.get("score") instanceof Number n ? n.doubleValue() : fallbackScore)));
        boolean correct = result.get("correct") instanceof Boolean b ? b : score >= 60;
        result.put("score", score);
        result.put("correct", correct);
        result.put("comment", safe(textOf(result.get("comment")), String.valueOf(fallback.get("comment"))));
        return result;
    }

    private int keywordHitPercent(String answer, List<String> keywords) {
        String normalized = answer == null ? "" : answer.toLowerCase().replaceAll("[^a-z0-9]", "");
        if (normalized.isEmpty()) {
            return 0;
        }
        long hit = keywords.stream()
                .map(k -> k == null ? "" : k.toLowerCase().replaceAll("[^a-z0-9]", ""))
                .filter(k -> !k.isEmpty() && normalized.contains(k))
                .count();
        return keywords.isEmpty() ? 0 : (int) Math.round(hit * 100.0 / keywords.size());
    }

    private String quizRule(String type) {
        return switch (type) {
            case "SENTENCE" -> "每题字段：sentence(带一个 ___ 的英文句子)、answer(空格处正确答案)、"
                    + "options(4 个英文单词组成的字符串数组，只有 1 个能正确填入空格，必须包含 answer，其余 3 个是易混淆词)、"
                    + "hint(中文提示，说明该词意思)。";
            case "QA" -> "每题字段：question(用英语提一个问题，来自本单元话题)、keywords(字符串数组，答案里应出现的英文关键词，2-3个)、"
                    + "sample(参考答案，一句完整英文)。";
            case "CHOICE" -> "每题字段：question(中文题干，考查本课的知识点或术语)、"
                    + "options(4 个选项的字符串数组，只有 1 个正确，其余 3 个是同类但错误的说法)、"
                    + "answer(正确选项的文字，必须与 options 中某一项完全一致)、hint(一句话提示，不要直接给答案)。";
            case "JUDGE" -> "每题字段：question(中文判断题题干，描述一个做法或知识点)、"
                    + "answer(布尔值 true 或 false)、hint(一句话说明判断依据)。";
            case "PRACTICE" -> "每题字段：task(一个孩子在家能完成的具体练习任务，30字内)、"
                    + "tip(完成要点，30字内)、keywords(字符串数组，用来判断是否完成的检查点，2-3个)。";
            default -> "每题字段：word(要听写的英文单词)、hint(中文提示，说明该词意思)、"
                    + "options(4 个英文单词组成的字符串数组，只有 1 个是 word 本身，其余 3 个是拼写相近或同类的干扰词，必须包含 word)。";
        };
    }

    private String normalizeQuizType(String type) {
        return normalizeQuizType(type, SubjectProfile.of(null));
    }

    private String normalizeQuizType(String type, SubjectProfile.Profile subject) {
        String value = type == null ? "" : type.trim().toUpperCase();
        if (subject.quizTypes().contains(value)) {
            return value;
        }
        return subject.quizTypes().get(0);
    }

    private Map<String, Object> quizFallback(Course course, String type,
                                             List<String> words, List<String> sentences,
                                             SubjectProfile.Profile subject) {
        List<Map<String, Object>> questions = new ArrayList<>();
        List<String> terms = words.isEmpty()
                ? subject.dimensions().stream().map(SubjectProfile.Dimension::label).toList()
                : words;
        String title;
        if ("CHOICE".equals(type)) {
            title = course.getName() + " · 常识单选";
            for (String term : terms) {
                if (questions.size() >= 5) {
                    break;
                }
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("question", "下面哪一项是本课学到的" + subject.vocabLabel() + "？");
                item.put("answer", term);
                item.put("hint", "回想一下今天课上的示范与讲解");
                questions.add(item);
            }
            if (questions.isEmpty()) {
                questions.add(fallbackQuestion("choice", "本课练习的重点是什么？", "按步骤完成", "先看示范"));
            }
        } else if ("JUDGE".equals(type)) {
            title = course.getName() + " · 判断练习";
            for (String sentence : sentences) {
                if (questions.size() >= 5) {
                    break;
                }
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("question", "判断对错：" + sentence);
                item.put("answer", true);
                item.put("hint", "回忆课上的示范动作或写法");
                questions.add(item);
            }
            if (questions.isEmpty()) {
                for (String term : terms.stream().limit(3).toList()) {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("question", "判断对错：练习" + term + "时要按老师示范的步骤完成。");
                    item.put("answer", true);
                    item.put("hint", "按步骤练习更稳定");
                    questions.add(item);
                }
            }
        } else if ("PRACTICE".equals(type)) {
            title = course.getName() + " · 练习任务";
            for (String sentence : sentences) {
                if (questions.size() >= 5) {
                    break;
                }
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("task", "按要点完成一次练习：" + (sentence.length() > 40
                        ? sentence.substring(0, 40) : sentence));
                item.put("tip", "做完自己检查一遍，再提交给老师");
                item.put("keywords", List.of());
                questions.add(item);
            }
            if (questions.isEmpty()) {
                for (String term : terms.stream().limit(3).toList()) {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("task", "练习" + term + "，完成后拍照或录视频提交");
                    item.put("tip", "保证光线充足、过程完整");
                    item.put("keywords", List.of());
                    questions.add(item);
                }
            }
        } else if ("SENTENCE".equals(type)) {
            title = course.getName() + " · 句子测验";
            for (String sentence : sentences) {
                if (questions.size() >= 5) {
                    break;
                }
                String answer = longestWord(sentence);
                if (answer.isBlank()) {
                    continue;
                }
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("sentence", sentence.replaceFirst("(?i)\\b" + java.util.regex.Pattern.quote(answer) + "\\b", "___"));
                item.put("answer", answer);
                item.put("hint", "填入正确的单词");
                questions.add(item);
            }
            if (questions.isEmpty()) {
                questions.add(fallbackQuestion("sentence", "I ___ to school every day.", "go", "去"));
                questions.add(fallbackQuestion("sentence", "She ___ an apple.", "eats", "吃"));
                questions.add(fallbackQuestion("sentence", "This is my ___ book.", "English", "英语"));
            }
        } else if ("QA".equals(type)) {
            title = course.getName() + " · 语音问答";
            for (String sentence : sentences) {
                if (questions.size() >= 5) {
                    break;
                }
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("question", "请用英语读出这句话：" + sentence);
                item.put("keywords", Arrays.stream(sentence.split("[^A-Za-z']+"))
                        .filter(w -> w.length() > 2).map(String::toLowerCase).limit(3).toList());
                item.put("sample", sentence);
                questions.add(item);
            }
            if (questions.isEmpty()) {
                questions.add(qaQuestion("What do you like to eat?", List.of("like", "eat"), "I like apples."));
                questions.add(qaQuestion("What is your favorite color?", List.of("favorite", "color"), "My favorite color is blue."));
                questions.add(qaQuestion("How do you go to school?", List.of("go", "school"), "I go to school by bus."));
            }
        } else {
            title = course.getName() + " · 单词听写";
            for (String word : words) {
                if (questions.size() >= 5) {
                    break;
                }
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("word", word);
                item.put("hint", "听发音，写出这个单词");
                questions.add(item);
            }
            if (questions.isEmpty()) {
                questions.add(fallbackQuestion("word", "apple", "", "苹果"));
                questions.add(fallbackQuestion("word", "school", "", "学校"));
                questions.add(fallbackQuestion("word", "happy", "", "开心的"));
                questions.add(fallbackQuestion("word", "friend", "", "朋友"));
                questions.add(fallbackQuestion("word", "book", "", "书"));
            }
        }
        Map<String, Object> fallback = new LinkedHashMap<>();
        fallback.put("title", title);
        fallback.put("questions", questions);
        return fallback;
    }

    private Map<String, Object> fallbackQuestion(String type, String value, String answer, String hint) {
        Map<String, Object> item = new LinkedHashMap<>();
        if ("sentence".equals(type)) {
            item.put("sentence", value);
            item.put("answer", answer);
        } else {
            item.put("word", value);
        }
        item.put("hint", hint);
        return item;
    }

    private Map<String, Object> qaQuestion(String question, List<String> keywords, String sample) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("question", question);
        item.put("keywords", keywords);
        item.put("sample", sample);
        return item;
    }

    private List<Map<String, Object>> sanitizeQuestions(Object raw, String type, List<String> words) {
        List<Map<String, Object>> source = new ArrayList<>();
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                if (!(item instanceof Map<?, ?> map)) {
                    continue;
                }
                @SuppressWarnings("unchecked")
                Map<String, Object> row = (Map<String, Object>) map;
                source.add(row);
                if (source.size() >= 8) {
                    break;
                }
            }
        }
        if (source.isEmpty()) {
            return List.of();
        }
        // 所有正确答案 + 单元词汇，作为选择题干扰项的候选池
        List<String> pool = new ArrayList<>();
        for (Map<String, Object> row : source) {
            String value = "SENTENCE".equals(type)
                    ? textOf(row.get("answer"))
                    : textOf(row.get("word") != null ? row.get("word") : row.get("answer"));
            if (!value.isBlank() && !pool.contains(value)) {
                pool.add(value);
            }
        }
        if (words != null) {
            for (String word : words) {
                String value = textOf(word);
                if (!value.isBlank() && !pool.contains(value)) {
                    pool.add(value);
                }
            }
        }

        Random random = new Random();
        List<Map<String, Object>> questions = new ArrayList<>();
        for (Map<String, Object> row : source) {
            Map<String, Object> question = new LinkedHashMap<>();
            if ("SENTENCE".equals(type)) {
                String sentence = textOf(row.get("sentence"));
                String answer = textOf(row.get("answer"));
                if (sentence.isBlank() || answer.isBlank()) {
                    continue;
                }
                question.put("sentence", sentence.contains("___") ? sentence
                        : sentence.replaceFirst("(?i)\\b" + java.util.regex.Pattern.quote(answer) + "\\b", "___"));
                question.put("answer", answer);
                question.put("hint", textOf(row.get("hint")));
                putOptions(question, row.get("options"), answer, pool, random);
            } else if ("QA".equals(type)) {
                String prompt = textOf(row.get("question") != null ? row.get("question") : row.get("sentence"));
                if (prompt.isBlank()) {
                    continue;
                }
                question.put("question", prompt);
                question.put("keywords", stringList(row.get("keywords")));
                question.put("sample", textOf(row.get("sample")));
            } else if ("CHOICE".equals(type)) {
                String prompt = textOf(row.get("question"));
                String answer = textOf(row.get("answer") != null ? row.get("answer") : row.get("word"));
                if (prompt.isBlank() || answer.isBlank()) {
                    continue;
                }
                question.put("question", prompt);
                question.put("answer", answer);
                question.put("hint", textOf(row.get("hint")));
                putOptions(question, row.get("options"), answer, pool, random);
            } else if ("JUDGE".equals(type)) {
                String prompt = textOf(row.get("question"));
                if (prompt.isBlank()) {
                    continue;
                }
                Object rawAnswer = row.get("answer");
                boolean answer = rawAnswer instanceof Boolean b ? b
                        : Boolean.parseBoolean(String.valueOf(rawAnswer).trim());
                question.put("question", prompt);
                question.put("answer", answer);
                question.put("hint", textOf(row.get("hint")));
            } else if ("PRACTICE".equals(type)) {
                String task = textOf(row.get("task") != null ? row.get("task") : row.get("question"));
                if (task.isBlank()) {
                    continue;
                }
                question.put("task", task);
                question.put("tip", textOf(row.get("tip")));
                question.put("keywords", stringList(row.get("keywords")));
            } else {
                String word = textOf(row.get("word") != null ? row.get("word") : row.get("answer"));
                if (word.isBlank()) {
                    continue;
                }
                question.put("word", word);
                question.put("hint", textOf(row.get("hint")));
                putOptions(question, row.get("options"), word, pool, random);
            }
            questions.add(question);
        }
        return questions;
    }

    /**
     * 生成 4 个选项（含正确答案），打乱顺序后写回 answerIndex，用于选择式作答
     */
    private void putOptions(Map<String, Object> question, Object raw, String correct,
                            List<String> pool, Random random) {
        LinkedHashSet<String> candidates = new LinkedHashSet<>();
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                String value = textOf(item);
                if (!value.isBlank() && !value.equalsIgnoreCase(correct)) {
                    candidates.add(value);
                }
            }
        }
        for (String value : pool) {
            if (candidates.size() >= 8) {
                break;
            }
            if (!value.isBlank() && !value.equalsIgnoreCase(correct)) {
                candidates.add(value);
            }
        }
        List<String> options = new ArrayList<>();
        options.add(correct);
        options.addAll(candidates.stream().limit(3).collect(Collectors.toList()));
        Collections.shuffle(options, random);
        int index = 0;
        for (int i = 0; i < options.size(); i++) {
            if (options.get(i).equalsIgnoreCase(correct)) {
                index = i;
                break;
            }
        }
        question.put("options", options);
        question.put("answerIndex", index);
    }

    private List<Map<String, Object>> sanitizeBlocks(Object raw, List<Map<String, Object>> fallback) {
        return sanitizeBlocks(raw, fallback, SubjectProfile.of(null));
    }

    private List<Map<String, Object>> sanitizeBlocks(Object raw, List<Map<String, Object>> fallback,
                                                     SubjectProfile.Profile subject) {
        Set<String> allowed = new LinkedHashSet<>(subject.blockTypes());
        List<Map<String, Object>> blocks = new ArrayList<>();
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                if (!(item instanceof Map<?, ?> map)) {
                    continue;
                }
                String type = textOf(map.get("type"));
                if (!allowed.contains(type)) {
                    continue;
                }
                @SuppressWarnings("unchecked")
                Map<String, Object> block = new LinkedHashMap<>((Map<String, Object>) map);
                block.put("type", type);
                blocks.add(block);
            }
        }
        return blocks.isEmpty() ? fallback : blocks;
    }

    private List<Map<String, Object>> fallbackBlocks(Course course, String title,
                                                     List<String> words, List<String> sentences,
                                                     SubjectProfile.Profile subject) {
        List<Map<String, Object>> blocks = new ArrayList<>();
        blocks.add(block("cover", "title", title, "subtitle", course.getName()));
        blocks.add(block("heading", "text", subject.blockTypes().contains("word")
                ? "今天一起学这些" : "今天一起练这些"));
        if (subject.blockTypes().contains("word")) {
            for (String word : words.stream().limit(6).toList()) {
                blocks.add(block("word", "word", word, "meaning", "", "example", ""));
            }
            for (String sentence : sentences.stream().limit(4).toList()) {
                blocks.add(block("sentence", "sentence", sentence, "translation", ""));
            }
        } else {
            if (subject.blockTypes().contains("image")) {
                blocks.add(block("image", "caption", "本课示范", "tip", "先看整体，再动手练习"));
            }
            List<String> steps = sentences.isEmpty() ? words : sentences;
            if (subject.blockTypes().contains("steps") && !steps.isEmpty()) {
                blocks.add(block("steps", "items", steps.stream().limit(6).toList()));
            } else {
                for (String step : steps.stream().limit(4).toList()) {
                    blocks.add(block("text", "text", step));
                }
            }
            if (subject.blockTypes().contains("commonMistake")) {
                blocks.add(block("commonMistake", "text", "最容易出错的地方：先慢下来按步骤完成，做完自己检查一遍。"));
            }
            if (subject.blockTypes().contains("videoTip")) {
                blocks.add(block("videoTip", "text", "拍摄时保证光线充足、动作完整入镜，注意地面防滑。"));
            }
        }
        blocks.add(block("practice", "question", "完成今天的" + subject.name() + "练习，并按要求提交作品或练习记录。",
                "tip", "先按步骤做一遍，再独立完成一遍，最后检查一遍。"));
        blocks.add(block("parentTip", "text", "陪孩子每天固定 10 分钟练习，多肯定具体进步，不急着纠错。"));
        return blocks;
    }

    private Map<String, Object> block(String type, Object... pairs) {
        Map<String, Object> block = new LinkedHashMap<>();
        block.put("type", type);
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            block.put(String.valueOf(pairs[i]), pairs[i + 1]);
        }
        return block;
    }

    private Map<String, Object> textFallback(String content, SubjectProfile.Profile subject) {
        List<String> words = new ArrayList<>();
        List<String> sentences = new ArrayList<>();
        if ("ENGLISH".equals(subject.code())) {
            Map<String, Integer> freq = new LinkedHashMap<>();
            java.util.regex.Matcher matcher = java.util.regex.Pattern
                    .compile("[A-Za-z][A-Za-z'’-]{2,}").matcher(content);
            while (matcher.find()) {
                freq.merge(matcher.group().toLowerCase(), 1, Integer::sum);
            }
            words.addAll(freq.entrySet().stream()
                    .sorted(Map.Entry.<String, Integer>comparingByValue().reversed())
                    .limit(12).map(Map.Entry::getKey).toList());
            for (String line : content.split("[\\n。！？!?；;]")) {
                String trimmed = line.trim();
                if (trimmed.length() >= 6 && trimmed.matches(".*[A-Za-z].*")) {
                    sentences.add(trimmed);
                }
                if (sentences.size() >= 8) {
                    break;
                }
            }
        } else {
            java.util.regex.Matcher matcher = java.util.regex.Pattern
                    .compile("[\\u4e00-\\u9fa5A-Za-z0-9·]{2,12}").matcher(content);
            while (matcher.find() && words.size() < 12) {
                String term = matcher.group().trim();
                if (term.length() >= 2 && !words.contains(term)) {
                    words.add(term);
                }
            }
            for (String line : content.split("[\\n。！？!?；;]")) {
                String trimmed = line.trim();
                if (trimmed.length() >= 6 && !sentences.contains(trimmed)) {
                    sentences.add(trimmed);
                }
                if (sentences.size() >= 8) {
                    break;
                }
            }
        }
        String firstLine = content.lines().map(String::trim)
                .filter(line -> !line.isBlank()).findFirst().orElse("教材内容");
        if (firstLine.length() > 20) {
            firstLine = firstLine.substring(0, 20);
        }
        Map<String, Object> unit = new LinkedHashMap<>();
        unit.put("name", firstLine);
        unit.put("topic", firstLine);
        unit.put("vocabulary", words);
        unit.put("sentences", sentences);
        unit.put("activities", List.of("老师示范讲解本次课的重点",
                "学员按步骤动手或开口练习", "逐个点评并给出家庭练习任务"));

        Map<String, Object> fallback = new LinkedHashMap<>();
        fallback.put("summary", "教材共识别 " + content.length() + " 字，提取" + subject.vocabLabel()
                + " " + words.size() + " 个、" + subject.sentenceLabel() + " " + sentences.size()
                + " 条，可作为备课与打卡的依据。");
        fallback.put("units", List.of(unit));
        fallback.put("coreWords", words);
        fallback.put("coreSentences", sentences);
        return fallback;
    }

    private String materialContext(Course course, String unitName) {
        if (course == null) {
            return "";
        }
        Material material = materialMapper.selectOne(new LambdaQueryWrapper<Material>()
                .eq(Material::getOrgId, UserContext.orgId())
                .eq(Material::getCourseId, course.getId())
                .eq(Material::getStatus, "READY")
                .orderByDesc(Material::getId).last("limit 1"));
        if (material == null) {
            return "";
        }
        Map<String, Object> analysis = readJsonMap(material.getAnalysisJson());
        Map<String, Object> unit = pickUnit(analysis, unitName);
        List<String> words = stringList(unit.get("vocabulary"));
        if (words.isEmpty()) {
            words = stringList(analysis.get("coreWords"));
        }
        List<String> sentences = stringList(unit.get("sentences"));
        if (sentences.isEmpty()) {
            sentences = stringList(analysis.get("coreSentences"));
        }
        return "教材依据：《" + material.getName() + "》"
                + safe(String.valueOf(analysis.getOrDefault("summary", "")), "") + "\n"
                + "本单元核心词汇：" + safe(String.join("、", words), "暂无") + "；"
                + "核心句型：" + safe(String.join("；", sentences), "暂无") + "。\n";
    }

    private Map<String, Object> pickUnit(Map<String, Object> analysis, String unitName) {
        Object units = analysis.get("units");
        if (units instanceof List<?> list) {
            for (Object item : list) {
                if (item instanceof Map<?, ?> map) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> unit = (Map<String, Object>) map;
                    String name = textOf(unit.get("name"));
                    if (unitName != null && !unitName.isBlank() && name.contains(unitName.trim())) {
                        return unit;
                    }
                }
            }
            for (Object item : list) {
                if (item instanceof Map<?, ?> map) {
                    @SuppressWarnings("unchecked")
                    Map<String, Object> unit = (Map<String, Object>) map;
                    return unit;
                }
            }
        }
        return Map.of();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> readJsonMap(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(json, Map.class);
        } catch (Exception e) {
            return Map.of();
        }
    }

    private List<String> stringList(Object value) {
        if (value instanceof List<?> list) {
            return list.stream().filter(Objects::nonNull).map(String::valueOf)
                    .map(String::trim).filter(s -> !s.isBlank()).toList();
        }
        return List.of();
    }

    private String textOf(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private String longestWord(String sentence) {
        String best = "";
        for (String word : sentence.split("[^A-Za-z']+")) {
            if (word.length() > best.length()) {
                best = word;
            }
        }
        return best;
    }

    // ---------------- helpers ----------------
    /**
     * 课程学科优先，其次机构品类，最后回退少儿英语
     */
    private SubjectProfile.Profile subjectOf(Course course) {
        String orgCategory = null;
        try {
            Org org = orgMapper.selectById(UserContext.orgId());
            orgCategory = org == null ? null : org.getCategory();
        } catch (Exception e) {
            log.debug("load org category failed: {}", e.getMessage());
        }
        return SubjectProfile.resolve(course == null ? null : course.getSubject(), orgCategory);
    }

    private SubjectProfile.Profile subjectOfStudent(Student student) {
        if (student == null) {
            return SubjectProfile.of(null);
        }
        EduClass clazz = student.getClassId() == null ? null : classMapper.selectById(student.getClassId());
        Course course = clazz == null || clazz.getCourseId() == null
                ? null : courseMapper.selectById(clazz.getCourseId());
        return subjectOf(course);
    }

    /**
     * 把打卡图片读成 data URL，供视觉模型点评；读不到时回退文字点评
     */
    private String imageDataUrl(String key) {
        if (key == null || key.isBlank()) {
            return null;
        }
        try {
            String relative = key.startsWith("/api/files/") ? key.substring("/api/files/".length())
                    : key.startsWith("/") ? key.substring(1) : key;
            Path base = Paths.get(uploadDir).toAbsolutePath().normalize();
            Path path = base.resolve(relative).normalize();
            if (!path.startsWith(base) || !Files.exists(path)) {
                return null;
            }
            byte[] bytes = Files.readAllBytes(path);
            if (bytes.length > 8L * 1024 * 1024) {
                return null;
            }
            String lower = path.getFileName().toString().toLowerCase();
            String mime = lower.endsWith(".png") ? "image/png"
                    : lower.endsWith(".webp") ? "image/webp" : "image/jpeg";
            return "data:" + mime + ";base64," + Base64.getEncoder().encodeToString(bytes);
        } catch (Exception e) {
            log.warn("checkin image read failed: {}", e.getMessage());
            return null;
        }
    }

    private Student requireStudent(Long id) {
        Student student = studentMapper.selectById(id);
        if (student == null || !Objects.equals(student.getOrgId(), UserContext.orgId())) {
            throw new BizException("学员不存在");
        }
        return student;
    }

    private int age(Student student) {
        if (student.getBirthday() == null) {
            return 8;
        }
        return Math.max(3, Period.between(student.getBirthday(), LocalDate.now()).getYears());
    }

    private String safe(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    private String sourceName(String source) {
        return switch (source) {
            case "DOUYIN" -> "抖音";
            case "WECHAT" -> "微信";
            case "REFERRAL" -> "老生转介绍";
            case "WALKIN" -> "到店";
            case "MEITUAN" -> "美团";
            default -> "线上咨询";
        };
    }

    private String detectObjection(String text) {
        if (text.contains("贵") || text.contains("价格") || text.contains("优惠")) return "价格";
        if (text.contains("远") || text.contains("距离")) return "距离";
        if (text.contains("效果") || text.contains("有用")) return "效果";
        if (text.contains("爸爸") || text.contains("妈妈") || text.contains("商量")) return "家人意见";
        if (text.contains("忙") || text.contains("时间")) return "时间";
        return "其他";
    }

    private Map<String, Object> tier(String name, int lessons, String desc) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("name", name);
        map.put("lessons", lessons);
        map.put("desc", desc);
        return map;
    }

    private String dimName(String key) {
        return switch (key) {
            case "listening" -> "听力";
            case "speaking" -> "口语";
            case "reading" -> "阅读";
            case "phonics" -> "拼读";
            case "confidence" -> "自信";
            case "habit" -> "习惯";
            default -> key;
        };
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> parseJsonObject(String content, Map<String, Object> fallback) {
        try {
            String json = content;
            int start = json.indexOf('{');
            int end = json.lastIndexOf('}');
            if (start >= 0 && end > start) {
                json = json.substring(start, end + 1);
            }
            JsonNode node = objectMapper.readTree(json);
            Map<String, Object> parsed = objectMapper.convertValue(node, Map.class);
            Map<String, Object> merged = new LinkedHashMap<>(fallback);
            merged.putAll(parsed);
            return merged;
        } catch (Exception e) {
            log.warn("failed to parse ai json, fallback used: {}", e.getMessage());
            return new LinkedHashMap<>(fallback);
        }
    }
}
