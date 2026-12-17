package com.qiming.ai.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.Checkin;
import com.qiming.ai.entity.Homework;
import com.qiming.ai.entity.Lead;
import com.qiming.ai.entity.LeaveRequest;
import com.qiming.ai.entity.Notice;
import com.qiming.ai.entity.SysTodo;
import com.qiming.ai.entity.Trial;
import com.qiming.ai.entity.WecomConversation;
import com.qiming.ai.mapper.CheckinMapper;
import com.qiming.ai.mapper.HomeworkMapper;
import com.qiming.ai.mapper.LeadMapper;
import com.qiming.ai.mapper.LeaveRequestMapper;
import com.qiming.ai.mapper.NoticeMapper;
import com.qiming.ai.mapper.SysTodoMapper;
import com.qiming.ai.mapper.TrialMapper;
import com.qiming.ai.mapper.WecomConversationMapper;
import com.qiming.ai.service.LeadFollowupService;
import com.qiming.ai.service.NotificationService;
import com.qiming.ai.service.TodoService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 手机端底部菜单红点：按角色汇总未读、着急线索、待试听与待处理事项
 */
@RestController
@RequestMapping("/api/mobile")
@RequiredArgsConstructor
public class MobileController {

    private final LeadMapper leadMapper;
    private final WecomConversationMapper conversationMapper;
    private final TrialMapper trialMapper;
    private final HomeworkMapper homeworkMapper;
    private final LeaveRequestMapper leaveRequestMapper;
    private final NoticeMapper noticeMapper;
    private final CheckinMapper checkinMapper;
    private final SysTodoMapper todoMapper;
    private final ScopeService scopeService;
    private final TodoService todoService;
    private final NotificationService notificationService;
    private final LeadFollowupService followupService;
    private final com.qiming.ai.service.WorkbenchSummaryService summaryService;

    @GetMapping("/badges")
    public Result<Map<String, Object>> badges() {
        Long orgId = UserContext.orgId();
        Long me = UserContext.userId();
        LocalDate today = LocalDate.now();
        boolean sales = scopeService.isSales();
        boolean teacher = scopeService.isTeacher();
        boolean parent = scopeService.isParent();

        Map<String, Object> result = new LinkedHashMap<>();
        long leadsUrgent = 0;
        long leadsToday = 0;
        long leadsNew = 0;
        long leadsTodo = 0;
        long leadsFirstResponse = 0;
        long publicCount = 0;
        if (!teacher && !parent) {
            // 与 PC 线索页、首页共用同一套统计字段：个人待办只算自己负责的线索，
            // 公海只作为「可认领」单独展示，不进入个人逾期
            Map<String, Object> leadStats = followupService.stats(orgId, scopeService.campusFilter(), me);
            boolean team = scopeService.isBoss() || scopeService.isPlatformAdmin();
            leadsToday = num(leadStats.get(team ? "teamTodayDue" : "mineTodayDue"));
            leadsUrgent = num(leadStats.get(team ? "teamOverdue" : "mineOverdue"));
            leadsFirstResponse = num(leadStats.get(team ? "teamFirstResponsePending" : "mineFirstResponsePending"));
            publicCount = num(leadStats.get("publicClaimable"));
            leadsNew = leadMapper.selectCount(scopeService.isSales()
                    ? leadQuery(orgId, true, me).eq(Lead::getOwnerId, me).eq(Lead::getStage, "NEW")
                    : leadQuery(orgId, false, me).eq(Lead::getStage, "NEW"));
            // 气泡与 PC 线索页「全部」同一口径：当前角色可见、当前校区，含已报名 / 流失
            leadsTodo = leadMapper.selectCount(leadQuery(orgId, scopeService.isSales(), me));
        }
        result.put("leadsUrgent", leadsUrgent);
        result.put("leadsToday", leadsToday);
        result.put("leadsNew", leadsNew);
        result.put("leadsFirstResponse", leadsFirstResponse);
        result.put("publicCount", publicCount);
        // 角标用「逾期 + 今日 + 待首响」三项之和，公海单独用 publicCount，
        // 与线索页五个 chips、列表页头同源，不再出现角标 16、我的待跟进 4
        result.put("leadsPending", leadsUrgent + leadsToday + leadsFirstResponse);
        result.put("leadsTodo", leadsTodo);

        long wecomUnread = 0;
        if (!teacher && !parent) {
            // 与企微会话列表同一可见口径：招生顾问只看自己负责 / 未分配的客户，校长与平台管理员看全部
            Set<String> visible = scopeService.visibleWecomExternalUserIds();
            List<WecomConversation> conversations = conversationMapper.selectList(
                    new LambdaQueryWrapper<WecomConversation>()
                            .eq(WecomConversation::getOrgId, orgId)
                            .isNotNull(WecomConversation::getExternalUserId)
                            .ne(WecomConversation::getExternalUserId, ""));
            wecomUnread = conversations.stream()
                    .filter(c -> visible == null || visible.contains(c.getExternalUserId()))
                    .mapToLong(c -> c.getUnread() == null ? 0 : c.getUnread()).sum();
        }
        result.put("wecomUnread", wecomUnread);

        long trialsTodo = 0;
        long trialsToday = 0;
        if (!parent) {
            trialsTodo = trialMapper.selectCount(new LambdaQueryWrapper<Trial>()
                    .eq(Trial::getOrgId, orgId)
                    .eq(Trial::getStatus, "BOOKED")
                    .le(Trial::getTrialDate, today));
            trialsToday = trialMapper.selectCount(new LambdaQueryWrapper<Trial>()
                    .eq(Trial::getOrgId, orgId)
                    .eq(Trial::getStatus, "BOOKED")
                    .eq(Trial::getTrialDate, today));
        }
        result.put("trialsTodo", trialsTodo);
        result.put("trialsToday", trialsToday);

        long homeworkTodo = 0;
        long leavesTodo = 0;
        if (!sales && !parent) {
            homeworkTodo = homeworkMapper.selectCount(new LambdaQueryWrapper<Homework>()
                    .eq(Homework::getOrgId, orgId)
                    .eq(Homework::getStatus, "AI_DONE"));
            leavesTodo = leaveRequestMapper.selectCount(new LambdaQueryWrapper<LeaveRequest>()
                    .eq(LeaveRequest::getOrgId, orgId)
                    .eq(LeaveRequest::getStatus, "PENDING"));
        }
        result.put("homeworkTodo", homeworkTodo);
        result.put("leavesTodo", leavesTodo);

        long noticesToday = 0;
        if (parent) {
            // 家长红点改为消息中心未读数，已读后立即清零
            noticesToday = notificationService.unreadCount();
        }
        result.put("noticesToday", noticesToday);
        result.put("messagesUnread", noticesToday);

        // 待点评：与 /api/checkins?pendingOnly=true 完全同口径（全企业待确认点评，老师按自己学员收窄），
        // 底部「点评」气泡与「我的」页打卡点评数字都取这个值，不再用「当天」口径导致两边对不上
        long checkinPending = 0;
        if (!sales && !parent) {
            LambdaQueryWrapper<Checkin> checkinQuery = new LambdaQueryWrapper<Checkin>()
                    .eq(Checkin::getOrgId, orgId)
                    .eq(Checkin::getCommentStatus, "PENDING");
            List<Long> visibleStudentIds = scopeService.visibleStudentIds();
            if (visibleStudentIds != null) {
                if (!visibleStudentIds.isEmpty()) {
                    checkinQuery.in(Checkin::getStudentId, visibleStudentIds);
                    checkinPending = checkinMapper.selectCount(checkinQuery);
                }
            } else {
                checkinPending = checkinMapper.selectCount(checkinQuery);
            }
        }
        result.put("checkinPending", checkinPending);

        // 待办按类型分组（只统计 PENDING，筛选口径与下面的 todos 总数一致），
        // 「我的」页据此说明待办数字由哪些事构成，不再只给一个不透明的总数
        LambdaQueryWrapper<SysTodo> pendingQuery = new LambdaQueryWrapper<SysTodo>()
                .eq(SysTodo::getOrgId, orgId)
                .eq(SysTodo::getStatus, "PENDING")
                // 通知 / 审计类事件与待办中心列表、总数保持同一过滤口径
                .notIn(SysTodo::getType, List.of("PLATFORM_ACCESS", "COURSEWARE_REVIEW_RESULT"));
        if (!scopeService.isBoss() && !scopeService.isPlatformAdmin()) {
            pendingQuery.eq(SysTodo::getAssigneeId, me);
        }
        Map<String, Long> todosByType = new LinkedHashMap<>();
        todoMapper.selectList(pendingQuery).forEach(todo -> {
            if (todo.getType() != null) {
                todosByType.merge(todo.getType(), 1L, Long::sum);
            }
        });
        result.put("todosByType", todosByType);

        result.put("todos", todoService.pendingCount());
        // 待办总数（待处理 + 已完成）：移动端标注「待处理 10 / 共 11」，
        // 与 PC 待办中心「待处理 10 + 已完成 1」同口径
        result.put("todosTotal", todoService.totalCount());

        // 待办 badge 与消息未读统一取 /api/workbench/summary 的同一份数据：
        // 同一事件在移动底栏、PC 侧栏、工作台卡、待办 Tab 数量一致
        Map<String, Object> summary = summaryService.summary();
        @SuppressWarnings("unchecked")
        Map<String, Object> todoSummary = (Map<String, Object>) summary.get("todo");
        @SuppressWarnings("unchecked")
        Map<String, Object> messageSummary = (Map<String, Object>) summary.get("message");
        result.put("todos", todoSummary.get("total"));
        result.put("todosByCategory", todoSummary.get("byCategory"));
        result.put("messagesUnread", messageSummary.get("unread"));
        return Result.ok(result);
    }

    /** 统计字段统一按 long 输出，避免前端拿到 Object 后字符串拼接 */
    private long num(Object value) {
        return value instanceof Number number ? number.longValue() : 0L;
    }

    private LambdaQueryWrapper<Lead> leadQuery(Long orgId, boolean sales, Long me) {
        LambdaQueryWrapper<Lead> query = new LambdaQueryWrapper<Lead>()
                .eq(Lead::getOrgId, orgId)
                .eq(Lead::getDeleted, 0);
        // 与 PC 线索页同一校区口径：移动端气泡、线索页 chips 与 PC 列表不再一个 16 一个 7
        Long campus = scopeService.campusFilter();
        if (campus != null) {
            query.eq(Lead::getCampusId, campus);
        }
        if (sales) {
            query.and(w -> w.isNull(Lead::getOwnerId).or().eq(Lead::getOwnerId, me));
        }
        return query;
    }
}
