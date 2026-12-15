package com.qiming.ai.controller;

import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.Student;
import com.qiming.ai.mapper.StudentMapper;
import com.qiming.ai.service.WrongbookService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 错题本：老师 / 校长在学员档案里看错题与掌握情况；家长端走 /api/parent/wrongbook（家长账号只能访问家长端接口）
 */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class WrongbookController {

    private final WrongbookService wrongbookService;
    private final ScopeService scopeService;
    private final StudentMapper studentMapper;

    public record MasteredRequest(Boolean mastered) {
    }

    // ---------------- 老师 / 校长 ----------------

    /**
     * 错题列表：不传 studentId 时按数据权限列出可见学员的错题
     */
    @GetMapping("/wrongbook")
    public Result<Map<String, Object>> list(@RequestParam(required = false) Long studentId,
                                            @RequestParam(required = false) String sourceType,
                                            @RequestParam(required = false) Boolean mastered,
                                            @RequestParam(required = false) Integer page,
                                            @RequestParam(required = false) Integer size) {
        requireStaff();
        if (studentId != null) {
            requireAccessibleStudent(studentId);
        }
        return Result.ok(wrongbookService.list(studentId, sourceType, mastered, page, size));
    }

    @GetMapping("/wrongbook/{id}")
    public Result<Map<String, Object>> detail(@PathVariable Long id) {
        requireStaff();
        return Result.ok(wrongbookService.detail(id, null));
    }

    @GetMapping("/wrongbook/summary")
    public Result<Map<String, Object>> summary(@RequestParam(required = false) Long studentId) {
        requireStaff();
        if (studentId != null) {
            requireAccessibleStudent(studentId);
        }
        return Result.ok(wrongbookService.summary(studentId));
    }

    /**
     * 标记已掌握 / 未掌握：不传 mastered 时按当前状态取反
     */
    @PutMapping("/wrongbook/{id}/mastered")
    public Result<Map<String, Object>> mastered(@PathVariable Long id,
                                                @RequestBody(required = false) MasteredRequest request) {
        requireStaff();
        return Result.ok(wrongbookService.setMastered(id, null, request == null ? null : request.mastered()));
    }

    // ---------------- 家长端 ----------------

    /**
     * 孩子的错题本：汇总 + 最近错题，只能看自己孩子
     */
    @GetMapping("/parent/wrongbook")
    public Result<Map<String, Object>> parentList(@RequestParam(required = false) Long studentId) {
        Student student = parentStudent();
        if (studentId != null && !Objects.equals(studentId, student.getId())) {
            throw new BizException(403, "只能查看自己孩子的错题本");
        }
        return Result.ok(wrongbookService.parentView(student.getId()));
    }

    @GetMapping("/parent/wrongbook/{id}")
    public Result<Map<String, Object>> parentDetail(@PathVariable Long id) {
        Student student = parentStudent();
        return Result.ok(wrongbookService.detail(id, student.getId()));
    }

    @PutMapping("/parent/wrongbook/{id}/mastered")
    public Result<Map<String, Object>> parentMastered(@PathVariable Long id,
                                                      @RequestBody(required = false) MasteredRequest request) {
        Student student = parentStudent();
        return Result.ok(wrongbookService.setMastered(id, student.getId(),
                request == null ? null : request.mastered()));
    }

    // ---------------- 权限与范围 ----------------

    private void requireStaff() {
        if (scopeService.isParent()) {
            throw new BizException(403, "家长账号仅可访问家长端");
        }
        if (scopeService.isSales()) {
            throw new BizException(403, "招生顾问暂不查看错题本");
        }
    }

    private Student requireAccessibleStudent(Long studentId) {
        Student student = studentMapper.selectById(studentId);
        if (student == null || !Objects.equals(student.getOrgId(), UserContext.orgId())) {
            throw new BizException("学员不存在");
        }
        if (!scopeService.canAccessStudent(student)) {
            throw new BizException(403, "该学员不在你负责的班级");
        }
        return student;
    }

    /**
     * 家长端：只认自己孩子（sys_user.student_id），未绑定直接拒绝
     */
    private Student parentStudent() {
        List<Long> bound = scopeService.visibleStudentIds();
        if (bound == null || bound.isEmpty()) {
            throw new BizException(403, "家长账号未绑定学员，请联系校区");
        }
        Student student = studentMapper.selectById(bound.get(0));
        if (student == null || !Objects.equals(student.getOrgId(), UserContext.orgId())) {
            throw new BizException("学员不存在，请联系校区");
        }
        return student;
    }
}
