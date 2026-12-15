package com.qiming.ai.common;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 学科画像：不同培训品类（英语 / 美术 / 舞蹈 / 书法 / 音乐 / STEAM）的成长维度、
 * 打卡形式、图文课内容块、测验题型与 AI 提示词口径都不同，统一在这里定义。
 * 用 Java 常量而不是数据表，避免运营维护成本，新增品类只需在这里加一组配置。
 */
public final class SubjectProfile {

    public record Dimension(String key, String label) {
    }

    public record Profile(String code,
                          String name,
                          String role,
                          String vocabLabel,
                          String sentenceLabel,
                          List<Dimension> dimensions,
                          List<String> quizTypes,
                          List<String> checkinTypes,
                          List<String> blockTypes,
                          String materialPrompt,
                          String contentPackPrompt,
                          String quizPrompt,
                          String checkinPrompt,
                          String feedbackPrompt) {
    }

    private static final Map<String, Profile> PROFILES = new LinkedHashMap<>();

    static {
        register(new Profile("ENGLISH", "少儿英语", "少儿英语教研员", "核心词汇", "核心句型",
                dims("LISTENING", "听力", "SPEAKING", "口语", "READING", "阅读",
                        "CONFIDENCE", "自信", "HABIT", "习惯", "PHONICS", "拼读"),
                List.of("DICTATION", "SENTENCE", "QA"),
                List.of("AUDIO", "QUIZ", "WORD"),
                List.of("cover", "heading", "text", "word", "sentence", "practice", "parentTip"),
                "你是少儿英语教研员，正在整理英语教材。只输出一个 JSON 对象，不要 markdown 代码块。字段："
                        + "summary(80-140字，概括这份教材内容的重点)、"
                        + "units(数组，每项含 name(单元名)、topic(主题)、vocabulary(字符串数组，核心词汇，最多10个)、"
                        + "sentences(字符串数组，核心句型，最多6句)、activities(字符串数组，课堂活动建议，2-3条))、"
                        + "coreWords(字符串数组，最高频核心词汇，最多12个)、"
                        + "coreSentences(字符串数组，最典型句型，最多8句)。"
                        + "只能基于教材原文提取，不要编造教材里没有的单词或句子。",
                "你是少儿英语互动课程设计师。基于教材分析结果，生成一节给家长和孩子共读的图文互动课。"
                        + "只输出一个 JSON 对象，不要 markdown 代码块。字段：title(30字内)、intro(60-100字，给家长看的导读)、"
                        + "blocks(数组，按顺序排列的内容块，每个块必须有 type 字段，type 只能是以下之一："
                        + "cover{title,subtitle}、heading{text}、text{text}、word{word,meaning,example}、"
                        + "sentence{sentence,translation}、practice{question,tip}、parentTip{text})。"
                        + "要求：1) 先 cover 再 heading；2) word 块 4-6 个，meaning 给中文释义，example 用该词造句；"
                        + "3) sentence 块 2-4 个，translation 给中文；4) 至少 2 个 practice，question 是孩子能直接回答的任务；"
                        + "5) 最后 1 个 parentTip，给家长一句可执行的陪伴建议；6) 只用教材里出现的词汇和句型，不要超纲。",
                "你是少儿英语老师，基于教材内容出 5 道课后交互测验。只输出 JSON，不要 markdown 代码块。",
                "你是少儿英语老师的助教，写给家长看的课后点评。",
                "你是少儿英语老师的助教，写课后反馈发给家长。"));

        register(new Profile("ART", "少儿美术", "少儿美术教研员", "核心知识点/术语", "绘画要点与步骤",
                dims("SHAPE", "造型", "COLOR", "色彩", "COMPOSITION", "构图",
                        "CREATIVITY", "创意", "OBSERVATION", "观察", "PATIENCE", "耐心"),
                List.of("CHOICE", "JUDGE", "PRACTICE"),
                List.of("IMAGE", "WORD"),
                List.of("cover", "heading", "text", "image", "steps", "commonMistake", "practice", "parentTip"),
                "你是少儿美术教研员，正在整理美术教材、范画或教案。只输出一个 JSON 对象，不要 markdown 代码块。字段："
                        + "summary(80-140字，概括本次课的绘画主题与训练重点)、"
                        + "units(数组，每项含 name(课次/主题名)、topic(主题)、vocabulary(字符串数组，造型/色彩/构图等知识点或术语，最多10个)、"
                        + "sentences(字符串数组，作画步骤与表现要点，最多6条)、activities(字符串数组，课堂练习建议，2-3条))、"
                        + "coreWords(字符串数组，本课核心知识点，最多12个)、"
                        + "coreSentences(字符串数组，最关键的作画要点，最多8条)。"
                        + "只基于教材与范画里能看到的内容提取，不要编造材料里没有的知识点；不要出现英语单词或句型训练的说法。",
                "你是少儿美术互动课程设计师。基于教材分析结果，生成一节给家长和孩子共看的图文绘画课。"
                        + "只输出一个 JSON 对象，不要 markdown 代码块。字段：title(30字内)、intro(60-100字，给家长看的导读)、"
                        + "blocks(数组，按顺序排列的内容块，每个块必须有 type 字段，type 只能是以下之一："
                        + "cover{title,subtitle}、heading{text}、text{text}、image{caption,tip}、"
                        + "steps{items(字符串数组，3-6 步作画步骤，每步一句可执行动作)}、commonMistake{text}、"
                        + "practice{question,tip}、parentTip{text})。"
                        + "要求：1) 先 cover 再 heading；2) 至少 1 个 image 块，caption 说明看什么，tip 提示观察方法；"
                        + "3) steps 块 1-2 个，步骤必须具体到笔触、颜色或形状；4) 1 个 commonMistake，写孩子最容易画错的地方；"
                        + "5) 至少 1 个 practice，question 是孩子能直接动手完成的任务；6) 最后 1 个 parentTip；"
                        + "7) 只用本课知识点，不要出现英语单词、句型、拼读等语言训练内容。",
                "你是少儿美术老师，基于教材与范画知识点出 5 道课后测验（美术常识 + 练习任务）。只输出 JSON，不要 markdown 代码块。",
                "你是少儿美术老师的助教，给家长写孩子的作品点评。只谈画面表现（造型、色彩、构图、创意、专注与耐心），"
                        + "不评价语言能力、智力与性格。",
                "你是少儿美术老师的助教，写课后反馈发给家长。围绕画面表现、作画习惯与下次练习建议。"));

        register(new Profile("DANCE", "舞蹈", "少儿舞蹈教研员", "动作名称与术语", "动作要领",
                dims("FLEXIBILITY", "软开度", "RHYTHM", "节奏感", "EXPRESSION", "表现力",
                        "COORDINATION", "协调性", "STAMINA", "体能", "PERSISTENCE", "坚持"),
                List.of("CHOICE", "JUDGE", "PRACTICE"),
                List.of("VIDEO", "WORD"),
                List.of("cover", "heading", "text", "steps", "videoTip", "practice", "parentTip"),
                "你是少儿舞蹈教研员，正在整理舞蹈教材或组合教案。只输出一个 JSON 对象，不要 markdown 代码块。字段："
                        + "summary(80-140字，概括本次课的训练目标)、"
                        + "units(数组，每项含 name(组合/课次名)、topic(训练部位或风格)、vocabulary(字符串数组，动作名称与术语，最多10个)、"
                        + "sentences(字符串数组，动作要领，最多6条)、activities(字符串数组，课堂训练建议，2-3条))、"
                        + "coreWords(字符串数组，本课核心动作，最多12个)、"
                        + "coreSentences(字符串数组，最关键的动作要领，最多8条)。"
                        + "只基于教材原文提取，不要编造动作名称；不要出现英语单词或句型训练的说法。",
                "你是少儿舞蹈互动课程设计师。基于教材分析结果，生成一节给家长和孩子共看的动作练习课。"
                        + "只输出一个 JSON 对象，不要 markdown 代码块。字段：title(30字内)、intro(60-100字，给家长看的导读)、"
                        + "blocks(数组，按顺序排列的内容块，每个块必须有 type 字段，type 只能是以下之一："
                        + "cover{title,subtitle}、heading{text}、text{text}、"
                        + "steps{items(字符串数组，3-6 个动作分解步骤)}、videoTip{text}、"
                        + "practice{question,tip}、parentTip{text})。"
                        + "要求：1) 先 cover 再 heading；2) steps 块 1-2 个，每一步写清身体部位与发力方式；"
                        + "3) 1 个 videoTip，提示拍摄角度与安全注意事项；4) 至少 1 个 practice；5) 最后 1 个 parentTip；"
                        + "6) 不出现英语单词、句型、拼读等语言训练内容。",
                "你是少儿舞蹈老师，基于教材与动作要领出 5 道课后测验（舞蹈常识 + 练习任务）。只输出 JSON，不要 markdown 代码块。",
                "你是少儿舞蹈老师的助教，给家长写课后点评。只谈动作完成度、节奏、体能与坚持，不评价智力与性格。",
                "你是少儿舞蹈老师的助教，写课后反馈发给家长。围绕动作完成、练习量与家庭练习建议。"));

        register(new Profile("CALLIGRAPHY", "书法", "少儿书法教研员", "笔画与结构术语", "书写要领",
                dims("STROKE", "笔画", "STRUCTURE", "结构", "LAYOUT", "章法",
                        "FOCUS", "专注", "AESTHETIC", "审美", "HABIT", "书写习惯"),
                List.of("CHOICE", "JUDGE", "PRACTICE"),
                List.of("IMAGE", "WORD"),
                List.of("cover", "heading", "text", "image", "steps", "commonMistake", "practice", "parentTip"),
                "你是少儿书法教研员，正在整理书法教材或字帖。只输出一个 JSON 对象，不要 markdown 代码块。字段："
                        + "summary(80-140字，概括本次课的字帖内容与训练重点)、"
                        + "units(数组，每项含 name(课次/字帖名)、topic(书体与例字)、vocabulary(字符串数组，笔画与结构术语，最多10个)、"
                        + "sentences(字符串数组，书写要领，最多6条)、activities(字符串数组，课堂练习建议，2-3条))、"
                        + "coreWords(字符串数组，本课核心笔画或例字，最多12个)、"
                        + "coreSentences(字符串数组，最关键的书写要领，最多8条)。"
                        + "只基于字帖原文提取，不要编造；不要出现英语单词或句型训练的说法。",
                "你是少儿书法互动课程设计师。基于字帖分析结果，生成一节给家长和孩子共看的练字课。"
                        + "只输出一个 JSON 对象，不要 markdown 代码块。字段：title(30字内)、intro(60-100字，给家长看的导读)、"
                        + "blocks(数组，按顺序排列的内容块，每个块必须有 type 字段，type 只能是以下之一："
                        + "cover{title,subtitle}、heading{text}、text{text}、image{caption,tip}、"
                        + "steps{items(字符串数组，3-6 步书写步骤)}、commonMistake{text}、"
                        + "practice{question,tip}、parentTip{text})。"
                        + "要求：1) 先 cover 再 heading；2) 至少 1 个 image，说明看哪个笔画或结构；"
                        + "3) steps 块 1-2 个，步骤具体到起笔、行笔、收笔；4) 1 个 commonMistake；"
                        + "5) 至少 1 个 practice；6) 最后 1 个 parentTip；7) 不出现英语内容。",
                "你是少儿书法老师，基于字帖与书写要领出 5 道课后测验（书法常识 + 练习任务）。只输出 JSON，不要 markdown 代码块。",
                "你是少儿书法老师的助教，给家长写孩子的书写点评。只谈笔画、结构、章法与专注度，不评价智力与性格。",
                "你是少儿书法老师的助教，写课后反馈发给家长。围绕笔画结构、书写习惯与每天练习量。"));

        register(new Profile("MUSIC", "音乐", "少儿音乐教研员", "乐理术语与音符", "演奏/演唱要点",
                dims("TUNING", "音准", "RHYTHM", "节奏", "SIGHT_READING", "识谱",
                        "EXPRESSION", "表现力", "PRACTICE", "练习习惯", "STAGE", "舞台表现"),
                List.of("CHOICE", "JUDGE", "PRACTICE"),
                List.of("AUDIO", "VIDEO", "WORD"),
                List.of("cover", "heading", "text", "steps", "practice", "parentTip"),
                "你是少儿音乐教研员，正在整理音乐教材或曲谱。只输出一个 JSON 对象，不要 markdown 代码块。字段："
                        + "summary(80-140字，概括本次课的曲目与训练重点)、"
                        + "units(数组，每项含 name(曲目/课次名)、topic(曲目风格)、vocabulary(字符串数组，乐理术语与音符，最多10个)、"
                        + "sentences(字符串数组，演奏或演唱要点，最多6条)、activities(字符串数组，课堂练习建议，2-3条))、"
                        + "coreWords(字符串数组，本课核心术语，最多12个)、"
                        + "coreSentences(字符串数组，最关键的演奏要点，最多8条)。"
                        + "只基于教材与曲谱提取，不要编造；不要出现英语单词或句型训练的说法。",
                "你是少儿音乐互动课程设计师。基于曲谱分析结果，生成一节给家长和孩子共看的音乐练习课。"
                        + "只输出一个 JSON 对象，不要 markdown 代码块。字段：title(30字内)、intro(60-100字，给家长看的导读)、"
                        + "blocks(数组，按顺序排列的内容块，每个块必须有 type 字段，type 只能是以下之一："
                        + "cover{title,subtitle}、heading{text}、text{text}、"
                        + "steps{items(字符串数组，3-6 步练习步骤)}、practice{question,tip}、parentTip{text})。"
                        + "要求：1) 先 cover 再 heading；2) steps 逐步写清节奏、指法或气息；3) 至少 2 个 practice；"
                        + "4) 最后 1 个 parentTip；5) 不出现英语单词、句型、拼读等语言训练内容。",
                "你是少儿音乐老师，基于曲谱与乐理要点出 5 道课后测验（乐理常识 + 练习任务）。只输出 JSON，不要 markdown 代码块。",
                "你是少儿音乐老师的助教，给家长写课后点评。只谈音准、节奏、识谱与练习习惯，不评价智力与性格。",
                "你是少儿音乐老师的助教，写课后反馈发给家长。围绕音准节奏、练习时长与家庭陪练建议。"));

        register(new Profile("STEM", "STEAM 与编程", "少儿 STEAM 教研员", "科学/编程概念", "原理与操作要点",
                dims("LOGIC", "逻辑", "CREATIVITY", "创造力", "HANDS_ON", "动手",
                        "DEBUG", "调试", "COLLABORATION", "协作", "EXPRESSION", "表达"),
                List.of("CHOICE", "JUDGE", "PRACTICE"),
                List.of("IMAGE", "VIDEO", "WORD"),
                List.of("cover", "heading", "text", "steps", "practice", "parentTip"),
                "你是少儿 STEAM 教研员，正在整理科学实验或编程教材。只输出一个 JSON 对象，不要 markdown 代码块。字段："
                        + "summary(80-140字，概括本次课的项目与知识点)、"
                        + "units(数组，每项含 name(项目/课次名)、topic(知识点)、vocabulary(字符串数组，科学或编程概念，最多10个)、"
                        + "sentences(字符串数组，原理说明与操作要点，最多6条)、activities(字符串数组，动手任务建议，2-3条))、"
                        + "coreWords(字符串数组，本课核心概念，最多12个)、"
                        + "coreSentences(字符串数组，最关键的原理或步骤，最多8条)。"
                        + "只基于教材原文提取，不要编造；不要出现英语单词或句型训练的说法。",
                "你是少儿 STEAM 互动课程设计师。基于教材分析结果，生成一节给家长和孩子共做的项目课。"
                        + "只输出一个 JSON 对象，不要 markdown 代码块。字段：title(30字内)、intro(60-100字，给家长看的导读)、"
                        + "blocks(数组，按顺序排列的内容块，每个块必须有 type 字段，type 只能是以下之一："
                        + "cover{title,subtitle}、heading{text}、text{text}、"
                        + "steps{items(字符串数组，3-6 步搭建或编程步骤)}、practice{question,tip}、parentTip{text})。"
                        + "要求：1) 先 cover 再 heading；2) steps 每步写清材料、操作与判断标准；3) 至少 2 个 practice；"
                        + "4) 最后 1 个 parentTip；5) 不出现英语单词、句型、拼读等语言训练内容。",
                "你是少儿 STEAM 老师，基于教材与知识点出 5 道课后测验（科学/编程常识 + 实践任务）。只输出 JSON，不要 markdown 代码块。",
                "你是少儿 STEAM 老师的助教，给家长写课后点评。只谈动手过程、逻辑与调试，不评价智力与性格。",
                "你是少儿 STEAM 老师的助教，写课后反馈发给家长。围绕动手表现、思考过程与家庭延伸任务。"));

        register(new Profile("OTHER", "素质教育", "素质教育教研员", "核心知识点", "要点与步骤",
                dims("INTEREST", "兴趣", "HABIT", "习惯", "CONFIDENCE", "自信",
                        "FOCUS", "专注", "EXPRESSION", "表达", "PRACTICE", "练习"),
                List.of("CHOICE", "JUDGE", "PRACTICE"),
                List.of("IMAGE", "VIDEO", "AUDIO", "WORD"),
                List.of("cover", "heading", "text", "steps", "practice", "parentTip"),
                "你是素质教育教研员，正在整理课程教材。只输出一个 JSON 对象，不要 markdown 代码块。字段："
                        + "summary(80-140字，概括本次课的教学重点)、"
                        + "units(数组，每项含 name(课次名)、topic(主题)、vocabulary(字符串数组，核心知识点，最多10个)、"
                        + "sentences(字符串数组，要点与步骤，最多6条)、activities(字符串数组，课堂活动建议，2-3条))、"
                        + "coreWords(字符串数组，核心知识点，最多12个)、"
                        + "coreSentences(字符串数组，最关键的要点，最多8条)。"
                        + "只基于教材原文提取，不要编造；不要出现英语单词或句型训练的说法。",
                "你是素质教育互动课程设计师。基于教材分析结果，生成一节给家长和孩子共学的图文互动课。"
                        + "只输出一个 JSON 对象，不要 markdown 代码块。字段：title(30字内)、intro(60-100字，给家长看的导读)、"
                        + "blocks(数组，按顺序排列的内容块，每个块必须有 type 字段，type 只能是以下之一："
                        + "cover{title,subtitle}、heading{text}、text{text}、"
                        + "steps{items(字符串数组，3-6 步练习步骤)}、practice{question,tip}、parentTip{text})。"
                        + "要求：1) 先 cover 再 heading；2) 步骤具体可执行；3) 至少 1 个 practice；4) 最后 1 个 parentTip。",
                "你是素质教育老师，基于教材内容出 5 道课后测验（常识 + 练习任务）。只输出 JSON，不要 markdown 代码块。",
                "你是素质教育老师的助教，给家长写课后点评。只谈课堂表现与练习习惯，不评价智力与性格。",
                "你是素质教育老师的助教，写课后反馈发给家长。围绕课堂表现与家庭练习建议。"));
    }

    private SubjectProfile() {
    }

    private static void register(Profile profile) {
        PROFILES.put(profile.code(), profile);
    }

    private static List<Dimension> dims(String... pairs) {
        List<Dimension> dims = new ArrayList<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            dims.add(new Dimension(pairs[i], pairs[i + 1]));
        }
        return dims;
    }

    /**
     * 空值按少儿英语处理（历史数据都是英语机构），未知品类回退到通用画像
     */
    public static Profile of(String code) {
        String value = code == null ? "" : code.trim().toUpperCase();
        if (value.isEmpty()) {
            return PROFILES.get("ENGLISH");
        }
        return PROFILES.getOrDefault(value, PROFILES.get("OTHER"));
    }

    /**
     * 课程学科优先，其次机构品类，最后回退英语
     */
    public static Profile resolve(String courseSubject, String orgCategory) {
        if (courseSubject != null && !courseSubject.isBlank()) {
            return of(courseSubject);
        }
        return of(orgCategory);
    }

    public static List<Profile> all() {
        return new ArrayList<>(PROFILES.values());
    }

    public static boolean exists(String code) {
        return code != null && PROFILES.containsKey(code.trim().toUpperCase());
    }

    public static String quizTypeLabel(String type) {
        return switch (type == null ? "" : type.trim().toUpperCase()) {
            case "DICTATION" -> "听写训练";
            case "SENTENCE" -> "句子填空";
            case "QA" -> "语音问答";
            case "CHOICE" -> "常识单选";
            case "JUDGE" -> "判断练习";
            case "PRACTICE" -> "练习任务";
            default -> "互动测验";
        };
    }

    public static String checkinTypeLabel(String type) {
        return switch (type == null ? "" : type.trim().toUpperCase()) {
            case "AUDIO" -> "语音打卡";
            case "IMAGE" -> "图片打卡";
            case "VIDEO" -> "视频打卡";
            case "QUIZ" -> "互动测验";
            default -> "文字打卡";
        };
    }

    public static Map<String, Object> view(Profile profile) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("code", profile.code());
        view.put("name", profile.name());
        view.put("vocabLabel", profile.vocabLabel());
        view.put("sentenceLabel", profile.sentenceLabel());
        view.put("dimensions", profile.dimensions().stream().map(d -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("key", d.key());
            item.put("label", d.label());
            return item;
        }).toList());
        view.put("quizTypes", profile.quizTypes().stream().map(code -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("code", code);
            item.put("label", quizTypeLabel(code));
            return item;
        }).toList());
        view.put("checkinTypes", profile.checkinTypes());
        view.put("blockTypes", profile.blockTypes());
        return view;
    }
}
