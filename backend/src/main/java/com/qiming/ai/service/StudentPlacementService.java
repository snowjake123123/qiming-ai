package com.qiming.ai.service;

import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.EduClass;
import com.qiming.ai.entity.Student;
import com.qiming.ai.entity.SysTodo;
import com.qiming.ai.mapper.EduClassMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;

/**
 * 学员分班与缴费提醒：试听转化后暂时没分班的学员要有待办驱动分班，
 * 收款到账后要让班主任知道该安排入班与排课，避免「学员建了档、老师看不到」断在这两步。
 */
@Service
@RequiredArgsConstructor
public class StudentPlacementService {

    /** 待分班待办：沿用通用待办类型，待办列表里有中文标签 */
    private static final String PENDING_CLASS_TYPE = "MANUAL";
    /** 缴费到账待办：交给班主任安排入班/排课 */
    private static final String PAYMENT_RECEIVED_TYPE = "PAYMENT_RECEIVED";
    private static final String REF_TYPE = "STUDENT";

    private final EduClassMapper classMapper;
    private final TodoService todoService;

    /**
     * 没有班级的学员生成「待分班：学员X」待办，同一学员只保留一条，重复转化或重复收款不会堆待办
     */
    public SysTodo ensurePendingClassTodo(Student student, Long assigneeId, String reason) {
        if (student == null || student.getClassId() != null) {
            return null;
        }
        Long assignee = assigneeId != null ? assigneeId : student.getOwnerId();
        String content = (reason == null || reason.isBlank() ? "学员已建档但还没有分到班级" : reason)
                + "。请到「学员档案」把学员分到班级，分班后老师才能在「我的班级」里看到学员并排课。";
        return todoService.createIfAbsent(student.getOrgId(), student.getCampusId(), PENDING_CLASS_TYPE,
                "待分班：" + student.getName(), content, REF_TYPE, student.getId(), assignee,
                LocalDateTime.now().plusDays(1));
    }

    /**
     * 收款到账（补录收款 / 续费开单收清）后的分班闭环：
     * 已有班级且班主任存在 → 通知班主任安排入班与排课，并把「待分班」待办收掉；
     * 仍未分班 → 转成待分班待办，交给能分班的人处理。
     */
    public void notifyPaid(Student student, Long operatorId) {
        if (student == null) {
            return;
        }
        EduClass clazz = student.getClassId() == null ? null : classMapper.selectById(student.getClassId());
        Long teacherId = clazz == null ? null : clazz.getTeacherId();
        if (teacherId == null) {
            ensurePendingClassTodo(student, operatorId, "学员已缴费但还没有分到班级");
            return;
        }
        todoService.createIfAbsent(student.getOrgId(), student.getCampusId(), PAYMENT_RECEIVED_TYPE,
                "学员" + student.getName() + " 已缴费，请安排入班/排课",
                "学员已缴费（订单已收款），所在班级「" + (clazz.getName() == null ? "未命名班级" : clazz.getName())
                        + "」。请确认入班名单并尽快安排上课时间，家长端会看到课表与考勤。",
                REF_TYPE, student.getId(), teacherId, LocalDateTime.now().plusDays(1));
        // 已经分到班的学员不再需要「待分班」提醒
        closePendingClassTodo(student.getId());
    }

    /**
     * 分班完成后关闭该学员的待分班待办，待办列表里不会挂着已经做完的事
     */
    public int closePendingClassTodo(Long studentId) {
        if (studentId == null) {
            return 0;
        }
        Long orgId = UserContext.orgId();
        return todoService.closePendingByRef(orgId, PENDING_CLASS_TYPE, REF_TYPE, studentId, UserContext.userId());
    }
}
