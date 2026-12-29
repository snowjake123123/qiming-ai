package com.qiming.ai.courseware;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.Courseware;
import com.qiming.ai.entity.CoursewareComment;
import com.qiming.ai.entity.CoursewareQuizResponse;
import com.qiming.ai.entity.CoursewareVersion;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.mapper.CoursewareCommentMapper;
import com.qiming.ai.mapper.CoursewareQuizResponseMapper;
import com.qiming.ai.mapper.SysUserMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 课件协作：评论 @ 提及、版本差异对比、课堂答题记录与统计。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CoursewareCollabService {

    private final CoursewareService coursewareService;
    private final CoursewareSceneService sceneService;
    private final CoursewareCommentMapper commentMapper;
    private final CoursewareQuizResponseMapper quizMapper;
    private final SysUserMapper userMapper;
    private final ObjectMapper objectMapper;

    // ---------------- 评论 / @ ----------------

    public List<Map<String, Object>> comments(Long versionId) {
        CoursewareVersion version = coursewareService.requireVersion(versionId);
        Courseware courseware = coursewareService.requireCourseware(version.getCoursewareId());
        coursewareService.requirePlayerAccess(version, courseware);
        List<CoursewareComment> rows = commentMapper.selectList(new LambdaQueryWrapper<CoursewareComment>()
                .eq(CoursewareComment::getVersionId, versionId)
                .orderByAsc(CoursewareComment::getId)
                .last("limit 500"));
        Set<Long> userIds = rows.stream().map(CoursewareComment::getUserId)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        rows.forEach(r -> userIds.addAll(parseMentions(r.getMentionsJson())));
        Map<Long, String> names = userNames(userIds);
        boolean manager = coursewareService.canManage(courseware);
        List<Map<String, Object>> out = new ArrayList<>();
        for (CoursewareComment row : rows) {
            out.add(commentView(row, names, manager));
        }
        return out;
    }

    public Map<String, Object> addComment(Long versionId, Map<String, Object> body) {
        CoursewareVersion version = coursewareService.requireVersion(versionId);
        Courseware courseware = coursewareService.requireCourseware(version.getCoursewareId());
        coursewareService.requirePlayerAccess(version, courseware);
        if (body == null) {
            throw new BizException("评论内容不能为空");
        }
        String content = body.get("content") == null ? "" : String.valueOf(body.get("content")).trim();
        if (content.isEmpty()) {
            throw new BizException("评论内容不能为空");
        }
        if (content.length() > 1000) {
            throw new BizException("评论最多 1000 个字");
        }
        int pageCount = version.getPageCount() == null ? 0 : version.getPageCount();
        Integer pageNo = parseInt(body.get("pageNo"), 1);
        pageNo = Math.max(1, Math.min(Math.max(1, pageCount), pageNo));
        String elementId = body.get("elementId") == null ? null : String.valueOf(body.get("elementId")).trim();
        if (elementId != null && elementId.length() > 80) {
            elementId = elementId.substring(0, 80);
        }
        List<Long> mentions = new ArrayList<>();
        Object rawMentions = body.get("mentions");
        if (rawMentions instanceof Collection<?> col) {
            for (Object item : col) {
                Long id = parseLong(item);
                if (id != null && !mentions.contains(id) && mentions.size() < 20) {
                    mentions.add(id);
                }
            }
        }
        CoursewareComment row = new CoursewareComment();
        row.setOrgId(UserContext.orgId());
        row.setCoursewareId(courseware.getId());
        row.setVersionId(versionId);
        row.setPageNo(pageNo);
        row.setElementId(elementId == null || elementId.isBlank() ? null : elementId);
        row.setUserId(UserContext.userId());
        row.setContent(content);
        try {
            row.setMentionsJson(mentions.isEmpty() ? null : objectMapper.writeValueAsString(mentions));
        } catch (Exception e) {
            row.setMentionsJson(null);
        }
        row.setResolved(0);
        row.setCreatedAt(LocalDateTime.now());
        commentMapper.insert(row);
        Map<Long, String> names = userNames(union(mentions, List.of(UserContext.userId())));
        return commentView(row, names, false);
    }

    public Map<String, Object> resolveComment(Long versionId, Long commentId, boolean resolved) {
        CoursewareVersion version = coursewareService.requireVersion(versionId);
        Courseware courseware = coursewareService.requireCourseware(version.getCoursewareId());
        coursewareService.requirePlayerAccess(version, courseware);
        CoursewareComment row = requireComment(versionId, commentId);
        row.setResolved(resolved ? 1 : 0);
        row.setResolvedBy(resolved ? UserContext.userId() : null);
        row.setResolvedAt(resolved ? LocalDateTime.now() : null);
        commentMapper.updateById(row);
        Map<Long, String> names = userNames(union(parseMentions(row.getMentionsJson()),
                List.of(row.getUserId() == null ? 0L : row.getUserId())));
        return commentView(row, names, coursewareService.canManage(courseware));
    }

    public Map<String, Object> deleteComment(Long versionId, Long commentId) {
        CoursewareVersion version = coursewareService.requireVersion(versionId);
        Courseware courseware = coursewareService.requireCourseware(version.getCoursewareId());
        coursewareService.requirePlayerAccess(version, courseware);
        CoursewareComment row = requireComment(versionId, commentId);
        boolean own = Objects.equals(row.getUserId(), UserContext.userId());
        if (!own && !coursewareService.canManage(courseware)) {
            throw new BizException(403, "只能删除自己发表的评论");
        }
        commentMapper.deleteById(commentId);
        return Map.of("ok", true);
    }

    public List<Map<String, Object>> mentionUsers(Long versionId) {
        CoursewareVersion version = coursewareService.requireVersion(versionId);
        Courseware courseware = coursewareService.requireCourseware(version.getCoursewareId());
        coursewareService.requirePlayerAccess(version, courseware);
        List<SysUser> users = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getOrgId, UserContext.orgId())
                .ne(SysUser::getRole, "PARENT")
                .eq(SysUser::getStatus, "ACTIVE")
                .orderByAsc(SysUser::getId)
                .last("limit 300"));
        List<Map<String, Object>> out = new ArrayList<>();
        for (SysUser user : users) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", user.getId());
            item.put("name", user.getName());
            item.put("role", user.getRole());
            item.put("title", user.getTitle());
            out.add(item);
        }
        return out;
    }

    private CoursewareComment requireComment(Long versionId, Long commentId) {
        CoursewareComment row = commentId == null ? null : commentMapper.selectById(commentId);
        if (row == null || !Objects.equals(row.getVersionId(), versionId)) {
            throw new BizException(404, "评论不存在或已删除");
        }
        return row;
    }

    private Map<String, Object> commentView(CoursewareComment row, Map<Long, String> names, boolean manager) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", row.getId());
        view.put("versionId", row.getVersionId());
        view.put("pageNo", row.getPageNo());
        view.put("elementId", row.getElementId());
        view.put("userId", row.getUserId());
        view.put("userName", names.getOrDefault(row.getUserId(), "老师"));
        view.put("content", row.getContent());
        List<Long> mentions = parseMentions(row.getMentionsJson());
        view.put("mentions", mentions);
        List<Map<String, Object>> mentionViews = new ArrayList<>();
        for (Long id : mentions) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", id);
            m.put("name", names.getOrDefault(id, "同事"));
            mentionViews.add(m);
        }
        view.put("mentionUsers", mentionViews);
        view.put("resolved", row.getResolved() != null && row.getResolved() == 1);
        view.put("resolvedBy", row.getResolvedBy());
        view.put("resolvedAt", row.getResolvedAt());
        view.put("createdAt", row.getCreatedAt());
        view.put("canDelete", manager || Objects.equals(row.getUserId(), UserContext.userId()));
        return view;
    }

    private List<Long> parseMentions(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<List<Long>>() {
            });
        } catch (Exception e) {
            return List.of();
        }
    }

    private Map<Long, String> userNames(Collection<Long> ids) {
        Set<Long> clean = ids == null ? Set.of() : ids.stream().filter(Objects::nonNull)
                .filter(id -> id > 0).collect(Collectors.toCollection(LinkedHashSet::new));
        if (clean.isEmpty()) {
            return new HashMap<>();
        }
        return userMapper.selectBatchIds(clean).stream()
                .collect(Collectors.toMap(SysUser::getId, SysUser::getName, (a, b) -> a));
    }

    private List<Long> union(Collection<Long> a, Collection<Long> b) {
        List<Long> out = new ArrayList<>();
        if (a != null) {
            out.addAll(a);
        }
        if (b != null) {
            out.addAll(b);
        }
        return out;
    }

    // ---------------- 版本对比 ----------------

    public Map<String, Object> diff(Long versionId) {
        CoursewareVersion version = coursewareService.requireVersion(versionId);
        Courseware courseware = coursewareService.requireCourseware(version.getCoursewareId());
        boolean owner = Objects.equals(version.getCreatedBy(), UserContext.userId())
                || Objects.equals(version.getOwnerId(), UserContext.userId());
        if (!owner && !coursewareService.canManage(courseware)) {
            throw new BizException(403, "只能查看自己创建的版本或教研审核范围内的版本对比");
        }
        CoursewareScene mineScene = coursewareService.sceneForVersion(version);
        CoursewareService.VersionContent mineContent = coursewareService.contentForVersion(version);
        CoursewareVersion baseVersion = null;
        if (version.getParentVersionId() != null) {
            baseVersion = coursewareService.requireVersion(version.getParentVersionId());
        } else if (courseware.getLatestBaseVersionId() != null
                && !Objects.equals(courseware.getLatestBaseVersionId(), version.getId())) {
            baseVersion = coursewareService.requireVersion(courseware.getLatestBaseVersionId());
        }
        CoursewareScene baseScene;
        CoursewareService.VersionContent baseContent;
        if (baseVersion != null) {
            baseScene = coursewareService.sceneForVersion(baseVersion);
            baseContent = coursewareService.contentForVersion(baseVersion);
        } else {
            baseScene = sceneService.emptyScene(0);
            baseScene.pages.clear();
            baseContent = new CoursewareService.VersionContent("", new LinkedHashMap<>(), new LinkedHashMap<>());
        }
        Map<String, Object> result = sceneService.diff(baseScene, mineScene);
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("versionId", version.getId());
        view.put("versionNo", version.getVersionNo());
        view.put("baseVersionId", baseVersion == null ? null : baseVersion.getId());
        view.put("baseVersionNo", baseVersion == null ? null : baseVersion.getVersionNo());
        view.put("summary", result.get("summary"));
        view.put("pages", result.get("pages"));
        Map<String, String> baseNotes = baseContent.notes() == null ? Map.of() : baseContent.notes();
        Map<String, String> mineNotes = mineContent.notes() == null ? Map.of() : mineContent.notes();
        Set<String> noteKeys = new LinkedHashSet<>();
        noteKeys.addAll(baseNotes.keySet());
        noteKeys.addAll(mineNotes.keySet());
        List<Map<String, Object>> noteDiffs = new ArrayList<>();
        for (String key : noteKeys) {
            String a = baseNotes.getOrDefault(key, "");
            String b = mineNotes.getOrDefault(key, "");
            if (!Objects.equals(a, b)) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("pageNo", key);
                row.put("base", a);
                row.put("mine", b);
                noteDiffs.add(row);
            }
        }
        view.put("notes", noteDiffs);
        view.put("baseSummary", baseContent.summary() == null ? "" : baseContent.summary());
        view.put("mineSummary", mineContent.summary() == null ? "" : mineContent.summary());
        return view;
    }

    // ---------------- 课堂答题 ----------------

    public Map<String, Object> submitQuizResponse(Long versionId, Map<String, Object> body) {
        CoursewareVersion version = coursewareService.requireVersion(versionId);
        Courseware courseware = coursewareService.requireCourseware(version.getCoursewareId());
        coursewareService.requirePlayerAccess(version, courseware);
        if (body == null) {
            throw new BizException("答题数据不能为空");
        }
        int pageNo = parseInt(body.get("pageNo"), 1);
        String elementId = body.get("elementId") == null ? "" : String.valueOf(body.get("elementId")).trim();
        if (elementId.isEmpty()) {
            throw new BizException("题目参数不完整");
        }
        List<Integer> answers = new ArrayList<>();
        Object raw = body.get("answers");
        if (raw instanceof Collection<?> col) {
            for (Object item : col) {
                Integer v = parseIntObj(item);
                if (v != null) {
                    answers.add(v);
                }
            }
        } else {
            Integer v = parseIntObj(raw);
            if (v != null) {
                answers.add(v);
            }
        }
        CoursewareScene scene = coursewareService.sceneForVersion(version);
        CoursewareScene.Element quiz = null;
        CoursewareScene.Page page = scene.pageAt(pageNo);
        if (page != null && page.elements != null) {
            for (CoursewareScene.Element el : page.elements) {
                if ("quiz".equals(el.type) && Objects.equals(el.id, elementId)) {
                    quiz = el;
                    break;
                }
            }
        }
        if (quiz == null) {
            throw new BizException(404, "该页没有找到对应题目，可能已被修改");
        }
        boolean correct = answers.size() == 1 && answers.get(0) == quiz.answer;
        String answerJson;
        try {
            answerJson = objectMapper.writeValueAsString(answers);
        } catch (Exception e) {
            answerJson = "[]";
        }
        LocalDateTime now = LocalDateTime.now();
        CoursewareQuizResponse row = quizMapper.selectOne(new LambdaQueryWrapper<CoursewareQuizResponse>()
                .eq(CoursewareQuizResponse::getVersionId, versionId)
                .eq(CoursewareQuizResponse::getPageNo, pageNo)
                .eq(CoursewareQuizResponse::getElementId, elementId)
                .eq(CoursewareQuizResponse::getUserId, UserContext.userId())
                .last("limit 1"));
        if (row == null) {
            row = new CoursewareQuizResponse();
            row.setOrgId(UserContext.orgId());
            row.setCoursewareId(courseware.getId());
            row.setVersionId(versionId);
            row.setUserId(UserContext.userId());
            row.setPageNo(pageNo);
            row.setElementId(elementId);
            row.setAnswerJson(answerJson);
            row.setCorrect(correct ? 1 : 0);
            row.setCreatedAt(now);
            row.setUpdatedAt(now);
            quizMapper.insert(row);
        } else {
            row.setAnswerJson(answerJson);
            row.setCorrect(correct ? 1 : 0);
            row.setUpdatedAt(now);
            quizMapper.updateById(row);
        }
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("ok", true);
        view.put("correct", correct);
        view.put("answer", quiz.answer);
        view.put("explain", quiz.explain == null ? "" : quiz.explain);
        return view;
    }

    public Map<String, Object> quizStats(Long versionId) {
        CoursewareVersion version = coursewareService.requireVersion(versionId);
        Courseware courseware = coursewareService.requireCourseware(version.getCoursewareId());
        coursewareService.requirePlayerAccess(version, courseware);
        CoursewareScene scene = coursewareService.sceneForVersion(version);
        List<CoursewareQuizResponse> responses = quizMapper.selectList(new LambdaQueryWrapper<CoursewareQuizResponse>()
                .eq(CoursewareQuizResponse::getVersionId, versionId)
                .last("limit 5000"));
        Map<String, List<CoursewareQuizResponse>> grouped = new HashMap<>();
        for (CoursewareQuizResponse r : responses) {
            grouped.computeIfAbsent(r.getPageNo() + "#" + r.getElementId(), k -> new ArrayList<>()).add(r);
        }
        List<Map<String, Object>> questions = new ArrayList<>();
        int totalResponses = 0;
        for (int i = 0; i < scene.pages.size(); i++) {
            CoursewareScene.Page page = scene.pages.get(i);
            if (page == null || page.elements == null) {
                continue;
            }
            for (CoursewareScene.Element el : page.elements) {
                if (!"quiz".equals(el.type)) {
                    continue;
                }
                String key = (i + 1) + "#" + el.id;
                List<CoursewareQuizResponse> list = grouped.getOrDefault(key, List.of());
                int correct = 0;
                Map<String, Integer> optionCounts = new LinkedHashMap<>();
                for (int o = 0; o < (el.options == null ? 0 : el.options.size()); o++) {
                    optionCounts.put(String.valueOf(o), 0);
                }
                for (CoursewareQuizResponse r : list) {
                    if (r.getCorrect() != null && r.getCorrect() == 1) {
                        correct++;
                    }
                    List<Integer> ans = parseAnswers(r.getAnswerJson());
                    for (Integer a : ans) {
                        optionCounts.merge(String.valueOf(a), 1, Integer::sum);
                    }
                }
                totalResponses += list.size();
                Map<String, Object> q = new LinkedHashMap<>();
                q.put("pageNo", i + 1);
                q.put("elementId", el.id);
                q.put("question", el.question == null ? "" : el.question);
                q.put("options", el.options == null ? List.of() : el.options);
                q.put("answer", el.answer);
                q.put("total", list.size());
                q.put("correct", correct);
                q.put("correctRate", list.isEmpty() ? 0 : Math.round(correct * 100.0 / list.size()));
                q.put("optionCounts", optionCounts);
                questions.add(q);
            }
        }
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("totalResponses", totalResponses);
        view.put("questions", questions);
        return view;
    }

    private List<Integer> parseAnswers(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return objectMapper.readValue(json, new TypeReference<List<Integer>>() {
            });
        } catch (Exception e) {
            return List.of();
        }
    }

    private Integer parseInt(Object value, int fallback) {
        Integer v = parseIntObj(value);
        return v == null ? fallback : v;
    }

    private Integer parseIntObj(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return Integer.valueOf(String.valueOf(value).trim());
        } catch (Exception e) {
            return null;
        }
    }

    private Long parseLong(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return Long.valueOf(String.valueOf(value).trim());
        } catch (Exception e) {
            return null;
        }
    }
}
