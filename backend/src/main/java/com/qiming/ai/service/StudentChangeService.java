package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.EduClass;
import com.qiming.ai.entity.EduStudentChange;
import com.qiming.ai.entity.Renewal;
import com.qiming.ai.entity.Student;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.mapper.EduClassMapper;
import com.qiming.ai.mapper.EduStudentChangeMapper;
import com.qiming.ai.mapper.RenewalMapper;
import com.qiming.ai.mapper.StudentMapper;
import com.qiming.ai.mapper.SysUserMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 学员异动闭环：转班 / 退班 / 休学 / 复学，提交后校长审批，通过才真正改学籍
 */
@Service
@RequiredArgsConstructor
public class StudentChangeService {

    private final EduStudentChangeMapper changeMapper;
    private final StudentMapper studentMapper;
    private final EduClassMapper classMapper;
    private final RenewalMapper renewalMapper;
    private final SysUserMapper userMapper;
    private final com.qiming.ai.mapper.EduOrderMapper orderMapper;
    private final ContractService contractService;
    private final ScopeService scopeService;

    private static final List<String> TYPES = List.of("TRANSFER", "QUIT", "SUSPEND", "RESUME");

    public List<Map<String, Object>> list(String status) {
        Long orgId = UserContext.orgId();
        LambdaQueryWrapper<EduStudentChange> query = new LambdaQueryWrapper<EduStudentChange>()
                .eq(EduStudentChange::getOrgId, orgId)
                .orderByDesc(EduStudentChange::getId);
        if (status != null && !status.isBlank() && !"ALL".equalsIgnoreCase(status)) {
            query.eq(EduStudentChange::getStatus, status.trim().toUpperCase());
        }
        List<Long> visible = scopeService.visibleStudentIds();
        if (visible != null) {
            if (visible.isEmpty()) {
                return List.of();
            }
            query.in(EduStudentChange::getStudentId, visible);
        }
        List<EduStudentChange> records = changeMapper.selectList(query.last("limit 300"));
        if (records.isEmpty()) {
            return List.of();
        }
        Map<Long, Student> students = studentMapper.selectList(new LambdaQueryWrapper<Student>()
                        .eq(Student::getOrgId, orgId)).stream()
                .collect(Collectors.toMap(Student::getId, Function.identity(), (a, b) -> a));
        Map<Long, EduClass> classes = classMapper.selectList(new LambdaQueryWrapper<EduClass>()
                        .eq(EduClass::getOrgId, orgId)).stream()
                .collect(Collectors.toMap(EduClass::getId, Function.identity(), (a, b) -> a));
        Map<Long, SysUser> users = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getOrgId, orgId)).stream()
                .collect(Collectors.toMap(SysUser::getId, Function.identity(), (a, b) -> a));
        return records.stream().map(record -> view(record, students, classes, users)).toList();
    }

    @Transactional
    public Map<String, Object> apply(Long studentId, String type, Long toClassId, LocalDate effectiveDate,
                                     String reason) {
        Long orgId = UserContext.orgId();
        String changeType = type == null ? "" : type.trim().toUpperCase();
        if (!TYPES.contains(changeType)) {
            throw new BizException("异动类型不合法");
        }
        Student student = requireStudent(orgId, studentId);
        Long fromClassId = student.getClassId();
        Long toClass = null;
        if ("TRANSFER".equals(changeType)) {
            if (toClassId == null) {
                throw new BizException("请选择转入班级");
            }
            EduClass clazz = classMapper.selectById(toClassId);
            if (clazz == null || !Objects.equals(clazz.getOrgId(), orgId)) {
                throw new BizException("转入班级不存在");
            }
            if (Objects.equals(clazz.getId(), fromClassId)) {
                throw new BizException("学员已在该班级，无需转班");
            }
            toClass = clazz.getId();
        }
        EduStudentChange change = new EduStudentChange();
        change.setOrgId(orgId);
        change.setStudentId(student.getId());
        change.setType(changeType);
        change.setFromClassId(fromClassId);
        change.setToClassId(toClass);
        change.setEffectiveDate(effectiveDate == null ? LocalDate.now() : effectiveDate);
        change.setReason(reason);
        change.setStatus("PENDING");
        change.setApplicantId(UserContext.userId());
        change.setCreatedAt(LocalDateTime.now());
        changeMapper.insert(change);
        return view(change);
    }

    @Transactional
    public Map<String, Object> review(Long id, boolean approve, String remark) {
        EduStudentChange change = changeMapper.selectById(id);
        if (change == null || !Objects.equals(change.getOrgId(), UserContext.orgId())) {
            throw new BizException("异动申请不存在");
        }
        if (!"PENDING".equals(change.getStatus())) {
            throw new BizException("该异动申请已处理");
        }
        change.setStatus(approve ? "APPROVED" : "REJECTED");
        change.setReviewerId(UserContext.userId());
        change.setReviewedAt(LocalDateTime.now());
        change.setReviewRemark(remark);
        if (approve) {
            applyChange(change);
        }
        changeMapper.updateById(change);
        return view(change);
    }

    /**
     * 审批通过才动学籍：转班同步两边班级人数，退班同步关闭未完成的续费任务
     */
    private void applyChange(EduStudentChange change) {
        Student student = studentMapper.selectById(change.getStudentId());
        if (student == null || !Objects.equals(student.getOrgId(), change.getOrgId())) {
            throw new BizException("学员不存在");
        }
        String type = change.getType();
        if ("TRANSFER".equals(type)) {
            Long fromClassId = student.getClassId();
            student.setClassId(change.getToClassId());
            studentMapper.updateById(student);
            refreshClassCount(change.getOrgId(), fromClassId);
            refreshClassCount(change.getOrgId(), change.getToClassId());
            // 转班属于合同变更：主合同不动，生成补充协议留痕
            supplementLatestOrder(change.getOrgId(), student.getId(),
                    "转班：由班级 " + fromClassId + " 转入班级 " + change.getToClassId());
        } else if ("QUIT".equals(type)) {
            // 退班：清空班级（updateById 会忽略 null，必须走 UpdateWrapper），
            // 并把原班级在读人数重算，班级不会因为流失学员一直挂着人数而无法解散
            Long fromClassId = student.getClassId() != null ? student.getClassId()
                    : change.getFromClassId();
            studentMapper.update(null, new LambdaUpdateWrapper<Student>()
                    .eq(Student::getId, student.getId())
                    .eq(Student::getOrgId, change.getOrgId())
                    .set(Student::getClassId, null)
                    .set(Student::getStatus, "LOST"));
            student.setClassId(null);
            student.setStatus("LOST");
            refreshClassCount(change.getOrgId(), fromClassId);
            closeRenewals(change);
            closePendingPricingOrders(change.getOrgId(), student.getId());
        } else if ("SUSPEND".equals(type)) {
            // 与前端学员状态字典保持一致，休学统一落 LEAVE_SCHOOL
            student.setStatus("LEAVE_SCHOOL");
            studentMapper.updateById(student);
        } else if ("RESUME".equals(type)) {
            student.setStatus("ACTIVE");
            studentMapper.updateById(student);
        } else {
            throw new BizException("异动类型不合法");
        }
    }

    /**
     * 退班自动移出待补录：未定价的 0 元单直接取消，不再占着待补录列表
     */
    private void closePendingPricingOrders(Long orgId, Long studentId) {
        if (studentId == null) {
            return;
        }
        orderMapper.update(null, new LambdaUpdateWrapper<com.qiming.ai.entity.EduOrder>()
                .eq(com.qiming.ai.entity.EduOrder::getOrgId, orgId)
                .eq(com.qiming.ai.entity.EduOrder::getStudentId, studentId)
                .eq(com.qiming.ai.entity.EduOrder::getStatus, "PENDING_PRICING")
                .set(com.qiming.ai.entity.EduOrder::getStatus, "CANCELLED")
                .set(com.qiming.ai.entity.EduOrder::getPricingNote, "学员退班，待补录单自动取消"));
    }

    /**
     * 合同变更兜底：取学员最近一张有效订单生成补充协议，失败不阻断异动主流程
     */
    private void supplementLatestOrder(Long orgId, Long studentId, String reason) {
        try {
            com.qiming.ai.entity.EduOrder order = orderMapper.selectOne(
                    new LambdaQueryWrapper<com.qiming.ai.entity.EduOrder>()
                            .eq(com.qiming.ai.entity.EduOrder::getOrgId, orgId)
                            .eq(com.qiming.ai.entity.EduOrder::getStudentId, studentId)
                            .in(com.qiming.ai.entity.EduOrder::getStatus, List.of("PAID", "PARTIAL"))
                            .orderByDesc(com.qiming.ai.entity.EduOrder::getId)
                            .last("limit 1"));
            if (order != null) {
                contractService.createSupplement(order.getId(), reason, "TRANSFER");
            }
        } catch (Exception e) {
            org.slf4j.LoggerFactory.getLogger(StudentChangeService.class)
                    .warn("supplement contract skipped: {}", e.getMessage());
        }
    }

    /**
     * 班级人数只统计在读（ACTIVE）学员：退班 / 休学学员不再占名额，班级列表与满班率才对得上
     */
    private void refreshClassCount(Long orgId, Long classId) {
        if (classId == null) {
            return;
        }
        Long count = studentMapper.selectCount(new LambdaQueryWrapper<Student>()
                .eq(Student::getOrgId, orgId)
                .eq(Student::getClassId, classId)
                .eq(Student::getStatus, "ACTIVE"));
        classMapper.update(null, new LambdaUpdateWrapper<EduClass>()
                .eq(EduClass::getId, classId)
                .eq(EduClass::getOrgId, orgId)
                .set(EduClass::getStudentCount, count == null ? 0 : count.intValue()));
    }

    /**
     * 退班后该学员的续费任务不再有意义，直接关闭（已手动关闭的 IGNORED 保持原状）
     */
    private void closeRenewals(EduStudentChange change) {
        List<Renewal> renewals = renewalMapper.selectList(new LambdaQueryWrapper<Renewal>()
                .eq(Renewal::getOrgId, change.getOrgId())
                .eq(Renewal::getStudentId, change.getStudentId())
                .notIn(Renewal::getStatus, List.of("DONE", "IGNORED")));
        for (Renewal renewal : renewals) {
            renewal.setStatus("DONE");
            renewal.setDoneLessons(0);
            renewal.setSuggestion("学员退班自动关闭");
            renewalMapper.updateById(renewal);
        }
    }

    private Map<String, Object> view(EduStudentChange change) {
        Map<Long, Student> students = new LinkedHashMap<>();
        Map<Long, EduClass> classes = new LinkedHashMap<>();
        Map<Long, SysUser> users = new LinkedHashMap<>();
        Student student = change.getStudentId() == null ? null : studentMapper.selectById(change.getStudentId());
        if (student != null) {
            students.put(student.getId(), student);
        }
        for (Long classId : new Long[]{change.getFromClassId(), change.getToClassId()}) {
            EduClass clazz = classId == null ? null : classMapper.selectById(classId);
            if (clazz != null) {
                classes.put(clazz.getId(), clazz);
            }
        }
        for (Long userId : new Long[]{change.getApplicantId(), change.getReviewerId()}) {
            SysUser user = userId == null ? null : userMapper.selectById(userId);
            if (user != null) {
                users.put(user.getId(), user);
            }
        }
        return view(change, students, classes, users);
    }

    private Map<String, Object> view(EduStudentChange change, Map<Long, Student> students,
                                     Map<Long, EduClass> classes, Map<Long, SysUser> users) {
        Student student = students.get(change.getStudentId());
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", change.getId());
        view.put("studentId", change.getStudentId());
        view.put("studentName", student == null ? "学员" : student.getName());
        view.put("avatarColor", student == null ? "#17524A" : student.getAvatarColor());
        view.put("type", change.getType());
        view.put("fromClassId", change.getFromClassId());
        view.put("fromClassName", className(classes, change.getFromClassId()));
        view.put("toClassId", change.getToClassId());
        view.put("toClassName", className(classes, change.getToClassId()));
        view.put("effectiveDate", change.getEffectiveDate());
        view.put("reason", change.getReason());
        view.put("status", change.getStatus());
        SysUser applicant = users.get(change.getApplicantId());
        SysUser reviewer = users.get(change.getReviewerId());
        view.put("applicantName", applicant == null ? "" : applicant.getName());
        view.put("reviewerName", reviewer == null ? "" : reviewer.getName());
        view.put("reviewedAt", change.getReviewedAt());
        view.put("reviewRemark", change.getReviewRemark());
        view.put("createdAt", change.getCreatedAt());
        return view;
    }

    private String className(Map<Long, EduClass> classes, Long classId) {
        if (classId == null) {
            return "";
        }
        EduClass clazz = classes.get(classId);
        if (clazz != null) {
            return clazz.getName();
        }
        EduClass loaded = classMapper.selectById(classId);
        return loaded == null ? "" : loaded.getName();
    }

    private Student requireStudent(Long orgId, Long studentId) {
        Student student = studentId == null ? null : studentMapper.selectById(studentId);
        if (student == null || !Objects.equals(student.getOrgId(), orgId)) {
            throw new BizException("学员不存在");
        }
        if (!scopeService.canAccessStudent(student)) {
            throw new BizException(403, "该学员不在你负责的班级");
        }
        return student;
    }
}
