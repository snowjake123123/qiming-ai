package com.qiming.ai.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qiming.ai.ai.AiService;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.EduClass;
import com.qiming.ai.entity.LessonPlan;
import com.qiming.ai.mapper.EduClassMapper;
import com.qiming.ai.mapper.LessonPlanMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class LessonPlanController {

    private final LessonPlanMapper planMapper;
    private final EduClassMapper classMapper;
    private final AiService aiService;
    private final ObjectMapper objectMapper;
    private final ScopeService scopeService;

    @GetMapping("/lesson-plans")
    public Result<List<LessonPlan>> list(@RequestParam(required = false) Long classId) {
        LambdaQueryWrapper<LessonPlan> query = new LambdaQueryWrapper<LessonPlan>()
                .eq(LessonPlan::getOrgId, UserContext.orgId());
        List<Long> visible = scopeService.visibleClassIds();
        if (visible != null) {
            if (visible.isEmpty()) {
                return Result.ok(List.of());
            }
            query.in(LessonPlan::getClassId, visible);
        }
        if (classId != null) {
            query.eq(LessonPlan::getClassId, classId);
        }
        query.orderByDesc(LessonPlan::getId).last("limit 20");
        return Result.ok(planMapper.selectList(query));
    }

    public record GenerateRequest(Long classId, Long courseId, String unit, Integer durationMin) {
    }

    @PostMapping("/ai/lesson-plan")
    public Result<Map<String, Object>> generate(@RequestBody GenerateRequest request) {
        if (request.classId() == null) {
            throw new BizException("请选择班级");
        }
        requireClass(request.classId());
        return Result.ok(aiService.lessonPlan(request.classId(), request.unit(),
                request.durationMin(), request.courseId()));
    }

    @PostMapping("/lesson-plans")
    public Result<LessonPlan> save(@RequestBody Map<String, Object> body) {
        Long classId = body.get("classId") == null ? null : Long.valueOf(body.get("classId").toString());
        if (classId == null) {
            throw new BizException("请选择班级");
        }
        EduClass clazz = requireClass(classId);
        LessonPlan plan = new LessonPlan();
        plan.setOrgId(UserContext.orgId());
        plan.setClassId(classId);
        if (body.get("courseId") != null) {
            plan.setCourseId(Long.valueOf(body.get("courseId").toString()));
        } else {
            plan.setCourseId(clazz.getCourseId());
        }
        plan.setCourseName(Objects.toString(body.get("courseName"), clazz.getCourseName()));
        plan.setUnitName(Objects.toString(body.get("unitName"), clazz.getUnitName()));
        plan.setDurationMin(body.get("durationMin") == null ? 90 : Integer.valueOf(body.get("durationMin").toString()));
        plan.setObjectives(toJson(body.get("objectives")));
        plan.setSteps(toJson(body.get("steps")));
        plan.setExercises(toJson(body.get("exercises")));
        plan.setWeakPoints(toJson(body.get("weakPoints")));
        plan.setParentScript(Objects.toString(body.get("parentScript"), null));
        plan.setStatus("DRAFT");
        plan.setCreatedAt(LocalDateTime.now());
        planMapper.insert(plan);
        return Result.ok(plan);
    }

    @PutMapping("/lesson-plans/{id}")
    public Result<LessonPlan> update(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        LessonPlan plan = planMapper.selectById(id);
        if (plan == null || !Objects.equals(plan.getOrgId(), UserContext.orgId())) {
            throw new BizException("教案不存在");
        }
        if (body.get("objectives") != null) plan.setObjectives(toJson(body.get("objectives")));
        if (body.get("steps") != null) plan.setSteps(toJson(body.get("steps")));
        if (body.get("exercises") != null) plan.setExercises(toJson(body.get("exercises")));
        if (body.get("weakPoints") != null) plan.setWeakPoints(toJson(body.get("weakPoints")));
        if (body.get("parentScript") != null) plan.setParentScript(Objects.toString(body.get("parentScript")));
        if (body.get("courseId") != null) plan.setCourseId(Long.valueOf(body.get("courseId").toString()));
        if (body.get("courseName") != null) plan.setCourseName(Objects.toString(body.get("courseName")));
        if (body.get("status") != null) plan.setStatus(Objects.toString(body.get("status")));
        planMapper.updateById(plan);
        return Result.ok(plan);
    }

    private EduClass requireClass(Long classId) {
        EduClass clazz = classMapper.selectById(classId);
        if (clazz == null || !Objects.equals(clazz.getOrgId(), UserContext.orgId())) {
            throw new BizException("班级不存在");
        }
        List<Long> visible = scopeService.visibleClassIds();
        if (visible != null && !visible.contains(classId)) {
            throw new BizException(403, "只能给自己带的班级备课");
        }
        return clazz;
    }

    private String toJson(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof String text) {
            return text;
        }
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new BizException("教案内容格式不正确");
        }
    }
}
