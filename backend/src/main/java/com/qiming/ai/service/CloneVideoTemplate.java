package com.qiming.ai.service;

import java.util.List;

/**
 * 预置的克隆人视频模板：画面风格、默认口播文案与前端预览配色
 */
public final class CloneVideoTemplate {

    private CloneVideoTemplate() {
    }

    public record Template(
            String code,
            /** 实际渲染风格：warm / advisor / festival / story */
            String engineStyle,
            String name,
            String tag,
            String description,
            String badge,
            String defaultTitle,
            String defaultScript,
            String defaultPresenter,
            String fromColor,
            String toColor,
            String accentColor,
            String textColor,
            /** 是否作为示例参考片展示（用户提供的可灵AI示例视频） */
            boolean sample
    ) {
    }

    private static final List<Template> TEMPLATES = List.of(
            new Template("example", "warm", "可灵同款示例", "参考片",
                    "按您提供的可灵AI示例片风格生成：暖光室内、竖屏口播、自然亲切",
                    "启明AI · 每日口播",
                    "可灵同款示例 · 每日分享",
                    "家长朋友们好，我是启明AI的王老师。孩子学英语总是记不住单词？其实方法比努力更重要。关注我，每天分享一个实用的英语学习小技巧。",
                    "王老师", "#3a2a1e", "#100b07", "#e6b16a", "#fff6ea", true),
            new Template("warm", "warm", "暖光口播", "日常口播",
                    "暖色书房氛围，像面对面聊天，适合观点分享与品牌介绍",
                    "启明AI · 每日口播",
                    "暖光口播 · 每日分享",
                    "大家好，我是启明AI的王老师。很多家长问我，孩子英语启蒙到底从几岁开始比较好？其实比年龄更重要的，是让孩子先喜欢上英语。",
                    "王老师", "#3a2a1e", "#100b07", "#e6b16a", "#fff6ea", false),
            new Template("advisor", "advisor", "招生顾问", "招生转化",
                    "蓝白清爽风格，适合课程介绍、活动邀约与试听转化",
                    "启明AI · 招生顾问",
                    "招生顾问 · 课程推荐",
                    "家长朋友们好，我是启明AI的王老师。孩子零基础能不能学好英语？我们的建议是先试听、再决定。现在预约试听，还能免费领取一次英语能力测评。",
                    "王老师", "#1e3a8a", "#0b1736", "#7dd3fc", "#f0f9ff", false),
            new Template("festival", "festival", "节日祝福", "节日关怀",
                    "红金喜庆风格，适合节日问候、开业与周年祝福",
                    "启明AI · 节日祝福",
                    "节日祝福 · 温暖问候",
                    "亲爱的家长朋友们，节日快乐！感谢一路以来的信任与陪伴，启明AI全体老师祝您和家人幸福安康，孩子天天进步！",
                    "启明AI", "#7f1d1d", "#3b0a0a", "#f6c667", "#fff7e6", false),
            new Template("story", "story", "课堂分享", "课堂/故事",
                    "清新课堂风格，适合绘本故事、知识点讲解与课后分享",
                    "启明AI · 课堂分享",
                    "课堂分享 · 英语小故事",
                    "小朋友们好，今天老师给大家讲一个有趣的英语小故事。竖起小耳朵，我们一起来听一听吧！",
                    "王老师", "#0f3d3e", "#071c1d", "#7ee0c3", "#effffb", false)
    );

    public static List<Template> all() {
        return TEMPLATES;
    }

    public static Template find(String code) {
        if (code == null) {
            return null;
        }
        return TEMPLATES.stream()
                .filter(t -> t.code().equalsIgnoreCase(code.trim()))
                .findFirst()
                .orElse(null);
    }
}
