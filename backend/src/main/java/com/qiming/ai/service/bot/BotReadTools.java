package com.qiming.ai.service.bot;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.ai.AiService;
import com.qiming.ai.ai.KnowledgeService;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.RenewalRisk;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.controller.ReportController;
import com.qiming.ai.entity.Attendance;
import com.qiming.ai.entity.CallLog;
import com.qiming.ai.entity.Campus;
import com.qiming.ai.entity.Checkin;
import com.qiming.ai.entity.Classroom;
import com.qiming.ai.entity.EduClass;
import com.qiming.ai.entity.Feedback;
import com.qiming.ai.entity.KnowledgeItem;
import com.qiming.ai.entity.Lead;
import com.qiming.ai.entity.Lesson;
import com.qiming.ai.entity.MktOutreachContact;
import com.qiming.ai.entity.Renewal;
import com.qiming.ai.entity.Student;
import com.qiming.ai.entity.SysScript;
import com.qiming.ai.entity.SysTodo;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.entity.Trial;
import com.qiming.ai.entity.WecomConversation;
import com.qiming.ai.entity.WecomMessage;
import com.qiming.ai.mapper.AttendanceMapper;
import com.qiming.ai.mapper.CallLogMapper;
import com.qiming.ai.mapper.CampusMapper;
import com.qiming.ai.mapper.CheckinMapper;
import com.qiming.ai.mapper.ClassroomMapper;
import com.qiming.ai.mapper.EduClassMapper;
import com.qiming.ai.mapper.FeedbackMapper;
import com.qiming.ai.mapper.KnowledgeItemMapper;
import com.qiming.ai.mapper.LeadMapper;
import com.qiming.ai.mapper.LessonMapper;
import com.qiming.ai.mapper.MktOutreachContactMapper;
import com.qiming.ai.mapper.RenewalMapper;
import com.qiming.ai.mapper.StudentMapper;
import com.qiming.ai.mapper.SysScriptMapper;
import com.qiming.ai.mapper.SysTodoMapper;
import com.qiming.ai.mapper.SysUserMapper;
import com.qiming.ai.mapper.TrialMapper;
import com.qiming.ai.mapper.WecomConversationMapper;
import com.qiming.ai.mapper.WecomMessageMapper;
import com.qiming.ai.service.LeadTestDataFilter;
import com.qiming.ai.service.OutreachService;
import com.qiming.ai.service.PermissionService;
import com.qiming.ai.service.QualityService;
import com.qiming.ai.service.ScriptService;
import com.qiming.ai.service.WorkbenchSummaryService;
import com.qiming.ai.wecom.WecomReadService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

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
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 只读工具 T01-T18：全部复用现有 Service / ScopeService 口径，返回结构化 JSON，由工具层做截断与脱敏
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class BotReadTools {

    private static final DateTimeFormatter DT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final List<String> TERMINAL_STAGES = List.of("SIGNED", "LOST");

    private final LeadMapper leadMapper;
    private final StudentMapper studentMapper;
    private final EduClassMapper classMapper;
    private final LessonMapper lessonMapper;
    private final AttendanceMapper attendanceMapper;
    private final FeedbackMapper feedbackMapper;
    private final RenewalMapper renewalMapper;
    private final SysTodoMapper todoMapper;
    private final SysUserMapper userMapper;
    private final CampusMapper campusMapper;
    private final ClassroomMapper classroomMapper;
    private final CallLogMapper callLogMapper;
    private final TrialMapper trialMapper;
    private final CheckinMapper checkinMapper;
    private final WecomConversationMapper conversationMapper;
    private final WecomMessageMapper wecomMessageMapper;
    private final MktOutreachContactMapper outreachContactMapper;
    private final KnowledgeItemMapper knowledgeItemMapper;
    private final SysScriptMapper scriptMapper;

    private final ScopeService scopeService;
    private final PermissionService permissionService;
    private final WorkbenchSummaryService workbenchSummaryService;
    private final KnowledgeService knowledgeService;
    private final OutreachService outreachService;
    private final QualityService qualityService;
    private final ScriptService scriptService;
    private final WecomReadService wecomReadService;
    private final AiService aiService;
    private final ReportController reportController;
    private final LeadTestDataFilter leadTestDataFilter;

    public List<BotTool> tools() {
        return List.of(
                getMyWorkbench(), queryLeads(), getLeadDetail(),
                queryStudents(), getStudentDetail(), getSchedule(),
                getDashboardOverview(), getReport(), getWecomInbox(),
                getConversationSummary(), getQualitySummary(), getOutreachSummary(),
                searchKnowledge(), getStaffDirectory(), getRenewalRisks(),
                getDormantLeads(), draftFeedback(), officeAssist()
        );
    }

    // ==================== T01 我的工作台 ====================

    private BotTool getMyWorkbench() {
        return new ToolDef("get_my_workbench", "我的工作台", "查询当前员工今天要处理的事项：待办数/逾期/今日到期/待首响/企微未读/待确认点评。",
                "{\"type\":\"object\",\"properties\":{}}", true, "WORKBENCH", List.of("BOSS", "SALES", "TEACHER", "FINANCE"),
                (ctx, args) -> {
                    Map<String, Object> result = new LinkedHashMap<>();
                    result.put("time", DT.format(LocalDateTime.now()));
                    Map<String, Object> summary = workbenchSummaryService.summary();
                    result.put("todo", summary.get("todo"));
                    result.put("message", summary.get("message"));
                    result.put("leadStats", leadStats(ctx));
                    result.put("wecomPending", wecomPendingCount(ctx));
                    result.put("pendingComments", pendingComments(ctx));
                    return result;
                });
    }

    private Map<String, Object> leadStats(BotContext ctx) {
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("dueToday", countLeads(leadBase(ctx), "dueToday"));
        stats.put("overdue", countLeads(leadBase(ctx), "overdue"));
        stats.put("firstResponse", countLeads(leadBase(ctx), "firstResponse"));
        stats.put("pendingFollow", countLeads(leadBase(ctx), "pendingFollow"));
        return stats;
    }

    private long countLeads(LambdaQueryWrapper<Lead> query, String kind) {
        LocalDate today = LocalDate.now();
        if ("dueToday".equals(kind)) {
            query.eq(Lead::getNextFollowDate, today).notIn(Lead::getStage, TERMINAL_STAGES)
                    .and(w -> w.ne(Lead::getStage, "NEW").or().isNotNull(Lead::getLastFollowAt));
        } else if ("overdue".equals(kind)) {
            query.lt(Lead::getNextFollowDate, today).notIn(Lead::getStage, TERMINAL_STAGES)
                    .and(w -> w.ne(Lead::getStage, "NEW").or().isNotNull(Lead::getLastFollowAt));
        } else if ("firstResponse".equals(kind)) {
            query.eq(Lead::getStage, "NEW").isNull(Lead::getLastFollowAt);
        } else if ("pendingFollow".equals(kind)) {
            query.notIn(Lead::getStage, TERMINAL_STAGES).and(w -> w
                    .nested(n -> n.le(Lead::getNextFollowDate, today))
                    .or().nested(n -> n.eq(Lead::getStage, "NEW").isNull(Lead::getLastFollowAt)));
        }
        return nvl(leadMapper.selectCount(query));
    }

    private LambdaQueryWrapper<Lead> leadBase(BotContext ctx) {
        LambdaQueryWrapper<Lead> query = new LambdaQueryWrapper<Lead>()
                .eq(Lead::getOrgId, ctx.orgId())
                .eq(Lead::getDeleted, 0);
        Long campus = scopeService.campusFilter();
        if (campus != null) {
            query.eq(Lead::getCampusId, campus);
        }
        leadTestDataFilter.exclude(query);
        if (!ctx.boss()) {
            query.eq(Lead::getOwnerId, ctx.userId());
        }
        return query;
    }

    private long wecomPendingCount(BotContext ctx) {
        if (!scopeService.canSeeWecom()) {
            return 0;
        }
        Set<String> visible = scopeService.visibleWecomExternalUserIds();
        List<WecomConversation> list = conversationMapper.selectList(new LambdaQueryWrapper<WecomConversation>()
                .eq(WecomConversation::getOrgId, ctx.orgId())
                .and(w -> w.eq(WecomConversation::getReplyStatus, "PENDING")
                        .or().eq(WecomConversation::getHandoffStatus, "QUEUED")));
        return list.stream().filter(c -> visible == null || visible.contains(c.getExternalUserId())).count();
    }

    private long pendingComments(BotContext ctx) {
        Long orgId = ctx.orgId();
        if (ctx.boss()) {
            return nvl(checkinMapper.selectCount(new LambdaQueryWrapper<Checkin>()
                    .eq(Checkin::getOrgId, orgId).eq(Checkin::getCommentStatus, "PENDING")));
        }
        if (scopeService.isTeacher()) {
            List<Long> visible = scopeService.visibleStudentIds();
            if (visible == null || visible.isEmpty()) {
                return 0;
            }
            return nvl(checkinMapper.selectCount(new LambdaQueryWrapper<Checkin>()
                    .eq(Checkin::getOrgId, orgId).eq(Checkin::getCommentStatus, "PENDING")
                    .in(Checkin::getStudentId, visible)));
        }
        return 0;
    }

    // ==================== T02 线索查询 ====================

    private BotTool queryLeads() {
        String schema = "{\"type\":\"object\",\"properties\":{"
                + "\"keyword\":{\"type\":\"string\",\"description\":\"孩子姓名/家长姓名/手机号关键词\"},"
                + "\"stage\":{\"type\":\"string\",\"enum\":[\"NEW\",\"CONTACTED\",\"BOOKED\",\"ARRIVED\",\"TRIAL\",\"SIGNED\",\"LOST\"]},"
                + "\"ownerScope\":{\"type\":\"string\",\"enum\":[\"ME\",\"ALL\"],\"description\":\"默认 ME；校长可选 ALL\"},"
                + "\"campusId\":{\"type\":\"integer\",\"description\":\"仅校长/平台管理员可用\"},"
                + "\"onlyPendingFollow\":{\"type\":\"boolean\"},"
                + "\"days\":{\"type\":\"integer\",\"description\":\"统计最近 N 天新增，默认 0 不限\"},"
                + "\"limit\":{\"type\":\"integer\",\"default\":10,\"maximum\":20}}}";
        return new ToolDef("query_leads", "线索查询", "按条件查询当前用户有权限查看的线索列表与汇总。适合回答「我有哪些待跟进线索」「本周新增多少线索」。",
                schema, true, "LEAD", List.of("BOSS", "SALES"), (ctx, args) -> {
            if (!ctx.boss() && !scopeService.isSales()) {
                throw new BizException(403, "当前角色无权查看线索数据，请到 PC 端工作台查看有权限的页面");
            }
            LocalDate today = LocalDate.now();
            String keyword = str(args, "keyword");
            String stage = str(args, "stage");
            boolean onlyPending = bool(args, "onlyPendingFollow");
            int days = intVal(args, "days", 0);
            int limit = Math.min(20, Math.max(1, intVal(args, "limit", 10)));
            Long campusId = longVal(args, "campusId");

            String ownerScope = str(args, "ownerScope");
            // 汇总统计（不受 limit 影响）
            long total = nvl(leadMapper.selectCount(leadQuery(ctx, keyword, stage, onlyPending, days, campusId, ownerScope, null)));
            long overdue = nvl(leadMapper.selectCount(leadQuery(ctx, keyword, stage, onlyPending, days, campusId, ownerScope, "overdue")));
            long dueToday = nvl(leadMapper.selectCount(leadQuery(ctx, keyword, stage, onlyPending, days, campusId, ownerScope, "dueToday")));
            long firstResponse = nvl(leadMapper.selectCount(leadQuery(ctx, keyword, stage, onlyPending, days, campusId, ownerScope, "firstResponse")));

            Map<String, Object> result = new LinkedHashMap<>();
            result.put("timeRange", days > 0 ? "近 " + days + " 天" : "不限");
            result.put("total", total);
            result.put("overdue", overdue);
            result.put("dueToday", dueToday);
            result.put("firstResponse", firstResponse);
            if (ctx.groupSummaryOnly()) {
                result.put("items", List.of());
                result.put("note", "群聊仅返回汇总数据，具体名单请私聊我查询");
                return result;
            }
            List<Lead> leads = leadMapper.selectList(leadQuery(ctx, keyword, stage, onlyPending, days, campusId, ownerScope, null)
                    .orderByDesc(Lead::getUpdatedAt).orderByDesc(Lead::getId).last("limit " + limit));
            Map<Long, SysUser> users = userMap(ctx.orgId());
            List<Map<String, Object>> items = new ArrayList<>();
            for (Lead lead : leads) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", lead.getId());
                item.put("childName", lead.getChildName());
                item.put("parentName", lead.getParentName());
                item.put("phone", PermissionService.maskPhone(lead.getPhone()));
                item.put("stage", lead.getStage());
                item.put("intentLevel", lead.getIntentLevel());
                SysUser owner = users.get(lead.getOwnerId());
                item.put("ownerName", owner == null ? "公海" : owner.getName());
                item.put("nextFollowDate", lead.getNextFollowDate());
                item.put("lastFollowAt", lead.getLastFollowAt() == null ? null : DT.format(lead.getLastFollowAt()));
                boolean isOverdue = lead.getNextFollowDate() != null && lead.getNextFollowDate().isBefore(today)
                        && !TERMINAL_STAGES.contains(lead.getStage());
                item.put("overdue", isOverdue);
                item.put("dueToday", today.equals(lead.getNextFollowDate()));
                item.put("firstResponse", "NEW".equals(lead.getStage()) && lead.getLastFollowAt() == null);
                items.add(item);
            }
            result.put("items", items);
            result.put("truncated", total > items.size());
            return result;
        });
    }

    private LambdaQueryWrapper<Lead> leadQuery(BotContext ctx, String keyword, String stage, boolean onlyPending,
                                               int days, Long campusId, String ownerScope, String extra) {
        LambdaQueryWrapper<Lead> query = new LambdaQueryWrapper<Lead>()
                .eq(Lead::getOrgId, ctx.orgId())
                .eq(Lead::getDeleted, 0);
        Long campus = scopeService.campusFilter();
        if (campusId != null && ctx.boss()) {
            Long resolved = scopeService.reportCampusFilter(campusId);
            if (resolved != null) {
                query.eq(Lead::getCampusId, resolved);
            }
        } else if (campus != null) {
            query.eq(Lead::getCampusId, campus);
        }
        leadTestDataFilter.exclude(query);
        if (ctx.boss()) {
            // BOSS 默认全机构；显式 ME 时只看自己
            if ("ME".equalsIgnoreCase(ownerScope)) {
                query.eq(Lead::getOwnerId, ctx.userId());
            }
        } else {
            query.eq(Lead::getOwnerId, ctx.userId());
        }
        if (stage != null && !stage.isBlank() && !"ALL".equalsIgnoreCase(stage)) {
            query.eq(Lead::getStage, stage.toUpperCase());
        }
        if (days > 0) {
            query.ge(Lead::getCreatedAt, LocalDate.now().minusDays(days - 1L).atStartOfDay());
        }
        LocalDate today = LocalDate.now();
        if (onlyPending) {
            query.notIn(Lead::getStage, TERMINAL_STAGES).and(w -> w
                    .nested(n -> n.le(Lead::getNextFollowDate, today))
                    .or().nested(n -> n.eq(Lead::getStage, "NEW").isNull(Lead::getLastFollowAt)));
        }
        if (keyword != null && !keyword.isBlank()) {
            query.and(w -> w.like(Lead::getChildName, keyword).or().like(Lead::getParentName, keyword)
                    .or().like(Lead::getPhone, keyword));
        }
        if ("overdue".equals(extra)) {
            query.lt(Lead::getNextFollowDate, today).notIn(Lead::getStage, TERMINAL_STAGES)
                    .and(w -> w.ne(Lead::getStage, "NEW").or().isNotNull(Lead::getLastFollowAt));
        } else if ("dueToday".equals(extra)) {
            query.eq(Lead::getNextFollowDate, today).notIn(Lead::getStage, TERMINAL_STAGES)
                    .and(w -> w.ne(Lead::getStage, "NEW").or().isNotNull(Lead::getLastFollowAt));
        } else if ("firstResponse".equals(extra)) {
            query.eq(Lead::getStage, "NEW").isNull(Lead::getLastFollowAt);
        }
        return query;
    }

    // ==================== T03 线索详情 ====================

    private BotTool getLeadDetail() {
        String schema = "{\"type\":\"object\",\"properties\":{"
                + "\"leadId\":{\"type\":\"integer\"},\"keyword\":{\"type\":\"string\",\"description\":\"孩子/家长姓名\"}}}";
        return new ToolDef("get_lead_detail", "线索详情", "查看某条线索的基础信息、阶段、负责人、最近跟进与通话记录。非本人负责线索（顾问）会被拒绝。",
                schema, true, "LEAD", List.of("BOSS", "SALES"), (ctx, args) -> {
            if (!ctx.boss() && !scopeService.isSales()) {
                throw new BizException(403, "当前角色无权查看线索详情");
            }
            Long leadId = longVal(args, "leadId");
            String keyword = str(args, "keyword");
            Lead lead;
            if (leadId != null) {
                lead = leadMapper.selectById(leadId);
                if (lead == null || !Objects.equals(lead.getOrgId(), ctx.orgId()) || Integer.valueOf(1).equals(lead.getDeleted())) {
                    throw new BizException(404, "未找到该线索");
                }
            } else {
                if (keyword == null || keyword.isBlank()) {
                    throw new BizException(400, "请提供线索 id 或孩子/家长姓名");
                }
                LambdaQueryWrapper<Lead> query = new LambdaQueryWrapper<Lead>()
                        .eq(Lead::getOrgId, ctx.orgId()).eq(Lead::getDeleted, 0)
                        .and(w -> w.like(Lead::getChildName, keyword).or().like(Lead::getParentName, keyword));
                if (!ctx.boss()) {
                    query.eq(Lead::getOwnerId, ctx.userId());
                }
                List<Lead> matches = leadMapper.selectList(query.last("limit 5"));
                if (matches.isEmpty()) {
                    throw new BizException(404, "没有找到符合条件的线索（仅能查询本人负责的线索）");
                }
                if (matches.size() > 1) {
                    Map<String, Object> multi = new LinkedHashMap<>();
                    multi.put("multiple", true);
                    multi.put("hint", "找到多条线索，请用 leadId 指定");
                    multi.put("candidates", matches.stream().map(l -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("id", l.getId());
                        m.put("childName", l.getChildName());
                        m.put("parentName", l.getParentName());
                        m.put("stage", l.getStage());
                        return m;
                    }).toList());
                    return multi;
                }
                lead = matches.get(0);
            }
            if (!ctx.boss() && !Objects.equals(lead.getOwnerId(), ctx.userId())) {
                throw new BizException(403, "该客户由其他顾问负责，当前账号无权查看；如需协助请联系校长");
            }
            Long campus = scopeService.campusFilter();
            if (ctx.boss() && campus != null && lead.getCampusId() != null && !Objects.equals(campus, lead.getCampusId())) {
                throw new BizException(403, "该线索不在当前校区范围内");
            }
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("id", lead.getId());
            result.put("childName", lead.getChildName());
            result.put("parentName", lead.getParentName());
            result.put("phone", PermissionService.maskPhone(lead.getPhone()));
            result.put("source", lead.getSource());
            result.put("stage", lead.getStage());
            result.put("intentLevel", lead.getIntentLevel());
            result.put("intentScore", lead.getIntentScore());
            SysUser owner = lead.getOwnerId() == null ? null : userMapper.selectById(lead.getOwnerId());
            result.put("ownerName", owner == null ? "公海" : owner.getName());
            result.put("nextFollowDate", lead.getNextFollowDate());
            result.put("lastFollowAt", lead.getLastFollowAt() == null ? null : DT.format(lead.getLastFollowAt()));
            result.put("remark", lead.getRemark());
            result.put("createdAt", lead.getCreatedAt() == null ? null : DT.format(lead.getCreatedAt()));
            result.put("dormant", Integer.valueOf(1).equals(lead.getDormantFlag()));
            List<CallLog> calls = callLogMapper.selectList(new LambdaQueryWrapper<CallLog>()
                    .eq(CallLog::getLeadId, lead.getId()).orderByDesc(CallLog::getCallAt).last("limit 5"));
            result.put("recentCalls", calls.stream().map(c -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("callAt", c.getCallAt() == null ? null : DT.format(c.getCallAt()));
                m.put("result", c.getResult());
                m.put("nextFollow", c.getNextFollow());
                m.put("remark", truncate(c.getRemarkRaw(), 200));
                return m;
            }).toList());
            return result;
        });
    }

    // ==================== T04 学员查询 ====================

    private BotTool queryStudents() {
        String schema = "{\"type\":\"object\",\"properties\":{"
                + "\"keyword\":{\"type\":\"string\",\"description\":\"学员姓名/家长姓名\"},"
                + "\"classId\":{\"type\":\"integer\"},\"className\":{\"type\":\"string\"},"
                + "\"status\":{\"type\":\"string\"},\"limit\":{\"type\":\"integer\",\"default\":10,\"maximum\":20}}}";
        return new ToolDef("query_students", "学员查询", "按条件查询当前用户有权限查看的学员名单（姓名/班级/状态/剩余课时/到期日/风险）。",
                schema, true, "STUDENT", List.of("BOSS", "SALES", "TEACHER"), (ctx, args) -> {
            if (scopeService.isFinance() || scopeService.isParent()) {
                throw new BizException(403, "当前角色无权查看学员名单");
            }
            String keyword = str(args, "keyword");
            String status = str(args, "status");
            Long classId = longVal(args, "classId");
            String className = str(args, "className");
            int limit = Math.min(20, Math.max(1, intVal(args, "limit", 10)));
            if (classId == null && className != null && !className.isBlank()) {
                EduClass clazz = classMapper.selectOne(new LambdaQueryWrapper<EduClass>()
                        .eq(EduClass::getOrgId, ctx.orgId()).like(EduClass::getName, className).last("limit 1"));
                if (clazz != null) {
                    classId = clazz.getId();
                }
            }
            List<Long> visible = scopeService.businessVisibleStudentIds();
            LambdaQueryWrapper<Student> query = new LambdaQueryWrapper<Student>()
                    .eq(Student::getOrgId, ctx.orgId());
            Long campus = scopeService.campusFilter();
            if (campus != null) {
                query.eq(Student::getCampusId, campus);
            }
            if (visible != null) {
                if (visible.isEmpty()) {
                    Map<String, Object> empty = new LinkedHashMap<>();
                    empty.put("total", 0);
                    empty.put("items", List.of());
                    return empty;
                }
                query.in(Student::getId, visible);
            }
            if (keyword != null && !keyword.isBlank()) {
                query.and(w -> w.like(Student::getName, keyword).or().like(Student::getParentName, keyword));
            }
            if (status != null && !status.isBlank() && !"ALL".equalsIgnoreCase(status)) {
                query.eq(Student::getStatus, status);
            }
            if (classId != null) {
                query.eq(Student::getClassId, classId);
            }
            long total = nvl(studentMapper.selectCount(query));
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("total", total);
            if (ctx.groupSummaryOnly()) {
                result.put("items", List.of());
                result.put("note", "群聊仅返回汇总数据，学员名单请私聊我查询");
                return result;
            }
            List<Student> students = studentMapper.selectList(query.orderByAsc(Student::getId).last("limit " + limit));
            Map<Long, EduClass> classes = classMap(ctx.orgId());
            List<Map<String, Object>> items = new ArrayList<>();
            for (Student s : students) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("id", s.getId());
                item.put("name", s.getName());
                EduClass clazz = classes.get(s.getClassId());
                item.put("className", clazz == null ? "" : clazz.getName());
                item.put("status", s.getStatus());
                item.put("remainingLessons", remaining(s));
                item.put("enrollEndDate", s.getEnrollEndDate());
                item.put("risk", RenewalRisk.level(remaining(s), daysLeft(s.getEnrollEndDate())));
                items.add(item);
            }
            result.put("items", items);
            result.put("truncated", total > items.size());
            return result;
        });
    }

    // ==================== T05 学员详情 ====================

    private BotTool getStudentDetail() {
        String schema = "{\"type\":\"object\",\"properties\":{"
                + "\"studentId\":{\"type\":\"integer\"},\"keyword\":{\"type\":\"string\",\"description\":\"学员姓名\"}}}";
        return new ToolDef("get_student_detail", "学员详情", "查看学员课时、有效期、班级、最近出勤、最近反馈、续费风险与家长绑定状态。",
                schema, true, "STUDENT", List.of("BOSS", "SALES", "TEACHER"), (ctx, args) -> {
            if (scopeService.isFinance() || scopeService.isParent()) {
                throw new BizException(403, "当前角色无权查看学员详情");
            }
            if (ctx.groupSummaryOnly()) {
                throw new BizException(403, "涉及学员隐私，请私聊我查询");
            }
            Long studentId = longVal(args, "studentId");
            String keyword = str(args, "keyword");
            Student student;
            if (studentId != null) {
                student = studentMapper.selectById(studentId);
                if (student == null || !Objects.equals(student.getOrgId(), ctx.orgId())) {
                    throw new BizException(404, "未找到该学员");
                }
            } else {
                if (keyword == null || keyword.isBlank()) {
                    throw new BizException(400, "请提供学员 id 或姓名");
                }
                LambdaQueryWrapper<Student> query = new LambdaQueryWrapper<Student>()
                        .eq(Student::getOrgId, ctx.orgId())
                        .like(Student::getName, keyword);
                List<Long> visible = scopeService.businessVisibleStudentIds();
                if (visible != null) {
                    if (visible.isEmpty()) {
                        throw new BizException(404, "没有找到符合条件的学员");
                    }
                    query.in(Student::getId, visible);
                }
                List<Student> matches = studentMapper.selectList(query.last("limit 5"));
                if (matches.isEmpty()) {
                    throw new BizException(404, "没有找到符合条件的学员，或当前账号无权查看");
                }
                if (matches.size() > 1) {
                    Map<String, Object> multi = new LinkedHashMap<>();
                    multi.put("multiple", true);
                    multi.put("hint", "找到多名学员，请用 studentId 指定");
                    multi.put("candidates", matches.stream().map(s -> {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("id", s.getId());
                        m.put("name", s.getName());
                        m.put("status", s.getStatus());
                        return m;
                    }).toList());
                    return multi;
                }
                student = matches.get(0);
            }
            if (!scopeService.canAccessBusinessStudent(student)) {
                throw new BizException(403, "当前账号无权查看该学员，请到 PC 端查看有权限的学员");
            }
            EduClass clazz = student.getClassId() == null ? null : classMapper.selectById(student.getClassId());
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("id", student.getId());
            result.put("name", student.getName());
            result.put("className", clazz == null ? "" : clazz.getName());
            result.put("status", student.getStatus());
            result.put("remainingLessons", remaining(student));
            result.put("totalLessons", student.getTotalLessons());
            result.put("usedLessons", student.getUsedLessons());
            result.put("owedLessons", student.getOwedLessons() == null ? 0 : student.getOwedLessons());
            result.put("enrollEndDate", student.getEnrollEndDate());
            result.put("daysLeft", daysLeft(student.getEnrollEndDate()));
            result.put("risk", RenewalRisk.level(remaining(student), daysLeft(student.getEnrollEndDate())));
            result.put("parentName", student.getParentName());
            result.put("parentPhone", permissionService.studentPhone(ctx.orgId(), ctx.role(), student.getParentPhone()));
            result.put("parentWecomBound", student.getWecomExternalUserId() != null && !student.getWecomExternalUserId().isBlank());
            result.put("lastStudyDate", student.getLastStudyDate());

            List<Feedback> feedbacks = feedbackMapper.selectList(new LambdaQueryWrapper<Feedback>()
                    .eq(Feedback::getStudentId, student.getId()).orderByDesc(Feedback::getFeedbackDate).last("limit 3"));
            result.put("recentFeedbacks", feedbacks.stream().map(f -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("date", f.getFeedbackDate());
                String text = f.getDraftShort() != null && !f.getDraftShort().isBlank() ? f.getDraftShort() : f.getRawNote();
                m.put("summary", truncate(text, 200));
                m.put("status", f.getStatus());
                return m;
            }).toList());

            List<Attendance> attendances = attendanceMapper.selectList(new LambdaQueryWrapper<Attendance>()
                    .eq(Attendance::getStudentId, student.getId()).orderByDesc(Attendance::getId).last("limit 5"));
            List<Long> lessonIds = attendances.stream().map(Attendance::getLessonId).filter(Objects::nonNull).distinct().toList();
            Map<Long, Lesson> lessons = lessonIds.isEmpty() ? Map.of()
                    : lessonMapper.selectBatchIds(lessonIds).stream().collect(Collectors.toMap(Lesson::getId, Function.identity(), (a, b) -> a));
            result.put("recentAttendance", attendances.stream().map(a -> {
                Map<String, Object> m = new LinkedHashMap<>();
                Lesson lesson = lessons.get(a.getLessonId());
                m.put("date", lesson == null ? null : lesson.getLessonDate());
                m.put("status", a.getStatus());
                m.put("lateMinutes", a.getLateMinutes());
                return m;
            }).toList());

            Renewal renewal = renewalMapper.selectOne(new LambdaQueryWrapper<Renewal>()
                    .eq(Renewal::getStudentId, student.getId())
                    .notIn(Renewal::getStatus, List.of("DONE", "IGNORED")).last("limit 1"));
            if (renewal != null) {
                Map<String, Object> r = new LinkedHashMap<>();
                r.put("status", renewal.getStatus());
                r.put("riskLevel", RenewalRisk.level(renewal, student));
                r.put("dueDate", renewal.getDueDate());
                r.put("suggestion", truncate(renewal.getSuggestion(), 200));
                result.put("renewal", r);
            }
            return result;
        });
    }

    // ==================== T06 课表 ====================

    private BotTool getSchedule() {
        String schema = "{\"type\":\"object\",\"properties\":{"
                + "\"date\":{\"type\":\"string\",\"description\":\"yyyy-MM-dd，默认今天\"},"
                + "\"days\":{\"type\":\"integer\",\"description\":\"从 date 起共几天，默认 1\"},"
                + "\"teacherId\":{\"type\":\"integer\",\"description\":\"仅校长可用\"}}}";
        return new ToolDef("get_schedule", "课表", "查询今日/本周课表（时间/班级/教室/学员数），老师看本人课表，校长按校区/老师看。",
                schema, true, "SCHEDULE", List.of("BOSS", "SALES", "TEACHER"), (ctx, args) -> {
                    if (scopeService.isFinance() || scopeService.isParent()) {
                        throw new BizException(403, "当前角色无权查看课表");
                    }
                    LocalDate start = parseDate(str(args, "date"));
                    if (start == null) {
                        start = LocalDate.now();
                    }
                    int days = Math.min(14, Math.max(1, intVal(args, "days", 1)));
                    LocalDate end = start.plusDays(days - 1L);
                    Long me = ctx.userId();
                    List<Map<String, Object>> items = new ArrayList<>();
                    Map<Long, EduClass> classes = classMap(ctx.orgId());
                    Map<Long, Classroom> rooms = classroomMapper.selectList(new LambdaQueryWrapper<Classroom>()
                                    .eq(Classroom::getOrgId, ctx.orgId())).stream()
                            .collect(Collectors.toMap(Classroom::getId, Function.identity(), (a, b) -> a));
                    Map<Long, SysUser> users = userMap(ctx.orgId());

                    LambdaQueryWrapper<Lesson> query = new LambdaQueryWrapper<Lesson>()
                            .eq(Lesson::getOrgId, ctx.orgId())
                            .between(Lesson::getLessonDate, start, end);
                    Long campus = scopeService.campusFilter();
                    if (campus != null) {
                        query.eq(Lesson::getCampusId, campus);
                    }
                    if (scopeService.isTeacher()) {
                        List<Long> myClasses = classes.values().stream()
                                .filter(c -> Objects.equals(c.getTeacherId(), me)).map(EduClass::getId).toList();
                        query.and(w -> {
                            w.eq(Lesson::getTeacherId, me);
                            if (!myClasses.isEmpty()) {
                                w.or().in(Lesson::getClassId, myClasses);
                            }
                        });
                    } else if (scopeService.isSales()) {
                        List<Long> visible = scopeService.businessVisibleStudentIds();
                        List<Long> classIds = visible == null || visible.isEmpty() ? List.of()
                                : studentMapper.selectBatchIds(visible).stream().map(Student::getClassId)
                                .filter(Objects::nonNull).distinct().toList();
                        if (classIds.isEmpty()) {
                            query.eq(Lesson::getTeacherId, me);
                        } else {
                            query.in(Lesson::getClassId, classIds);
                        }
                    } else if (longVal(args, "teacherId") != null) {
                        query.eq(Lesson::getTeacherId, longVal(args, "teacherId"));
                    }
                    List<Lesson> lessons = lessonMapper.selectList(query
                            .orderByAsc(Lesson::getLessonDate).orderByAsc(Lesson::getStartTime).last("limit 100"));
                    for (Lesson lesson : lessons) {
                        Map<String, Object> item = new LinkedHashMap<>();
                        item.put("type", "课次");
                        item.put("date", lesson.getLessonDate());
                        item.put("startTime", lesson.getStartTime());
                        item.put("endTime", lesson.getEndTime());
                        EduClass clazz = classes.get(lesson.getClassId());
                        item.put("className", clazz == null ? (lesson.getStudentId() == null ? "" : "1对1") : clazz.getName());
                        Classroom room = rooms.get(lesson.getRoomId());
                        item.put("room", room == null ? "" : room.getName());
                        SysUser teacher = users.get(lesson.getTeacherId());
                        item.put("teacherName", teacher == null ? "" : teacher.getName());
                        item.put("studentCount", clazz == null ? (lesson.getStudentId() == null ? 0 : 1)
                                : (clazz.getStudentCount() == null ? 0 : clazz.getStudentCount()));
                        item.put("status", lesson.getStatus());
                        items.add(item);
                    }
                    // 试听：老师看自己带的试听，顾问看自己创建/负责线索的试听
                    LambdaQueryWrapper<Trial> trialQuery = new LambdaQueryWrapper<Trial>()
                            .eq(Trial::getOrgId, ctx.orgId())
                            .between(Trial::getTrialDate, start, end);
                    if (scopeService.isTeacher()) {
                        trialQuery.eq(Trial::getTeacherId, me);
                    } else if (scopeService.isSales()) {
                        List<Long> myLeadIds = leadMapper.selectList(new LambdaQueryWrapper<Lead>()
                                        .eq(Lead::getOrgId, ctx.orgId()).eq(Lead::getOwnerId, me))
                                .stream().map(Lead::getId).toList();
                        trialQuery.and(w -> {
                            w.eq(Trial::getCreatedBy, me);
                            if (!myLeadIds.isEmpty()) {
                                w.or().in(Trial::getLeadId, myLeadIds);
                            }
                        });
                    }
                    List<Trial> trials = trialMapper.selectList(trialQuery
                            .orderByAsc(Trial::getTrialDate).orderByAsc(Trial::getStartTime).last("limit 50"));
                    for (Trial trial : trials) {
                        Map<String, Object> item = new LinkedHashMap<>();
                        item.put("type", "试听");
                        item.put("date", trial.getTrialDate());
                        item.put("startTime", trial.getStartTime());
                        item.put("endTime", trial.getEndTime());
                        item.put("childName", trial.getChildName());
                        item.put("courseName", trial.getCourseName());
                        item.put("status", trial.getStatus());
                        items.add(item);
                    }
                    items.sort(Comparator.comparing(m -> String.valueOf(m.get("date")) + " " + String.valueOf(m.get("startTime"))));
                    Map<String, Object> result = new LinkedHashMap<>();
                    result.put("from", start.toString());
                    result.put("to", end.toString());
                    result.put("total", items.size());
                    result.put("items", items.size() > 30 ? items.subList(0, 30) : items);
                    result.put("truncated", items.size() > 30);
                    return result;
                });
    }

    // ==================== T07 经营概览 ====================

    private BotTool getDashboardOverview() {
        return new ToolDef("get_dashboard_overview", "经营概览", "查询今日经营概况：新增线索、待跟进/逾期/待首响、续费高风险、今日课次/出勤、待办与待确认点评（仅聚合数据）。",
                "{\"type\":\"object\",\"properties\":{}}", true, "DASHBOARD", List.of("BOSS", "FINANCE"), (ctx, args) -> {
                    if (!scopeService.canViewReport()) {
                        throw new BizException(403, "当前账号无权查看经营数据，请到 PC 端查看有权限的页面");
                    }
                    Long orgId = ctx.orgId();
                    Long campus = scopeService.campusFilter();
                    LocalDate today = LocalDate.now();
                    LambdaQueryWrapper<Lead> todayLeadQuery = new LambdaQueryWrapper<Lead>()
                            .eq(Lead::getOrgId, orgId).eq(Lead::getDeleted, 0)
                            .ge(Lead::getCreatedAt, today.atStartOfDay());
                    if (campus != null) {
                        todayLeadQuery.eq(Lead::getCampusId, campus);
                    }
                    leadTestDataFilter.exclude(todayLeadQuery);
                    long newLeads = nvl(leadMapper.selectCount(todayLeadQuery));

                    BotContext orgCtx = new BotContext(ctx.orgId(), ctx.user(), "BOSS", ctx.roleLabel(), ctx.campusName(),
                            ctx.campusId(), ctx.wecomUserId(), ctx.chatId(), ctx.chatType(), false, false, false, false, ctx.config());
                    Map<String, Object> leadStats = leadStats(orgCtx);

                    List<Student> students = studentMapper.selectList(new LambdaQueryWrapper<Student>()
                            .eq(Student::getOrgId, orgId)
                            .eq(campus != null, Student::getCampusId, campus));
                    Map<Long, Student> studentMap = students.stream()
                            .collect(Collectors.toMap(Student::getId, Function.identity(), (a, b) -> a));
                    List<Renewal> renewals = renewalMapper.selectList(new LambdaQueryWrapper<Renewal>()
                            .eq(Renewal::getOrgId, orgId).notIn(Renewal::getStatus, List.of("DONE", "IGNORED")));
                    long highRisk = renewals.stream()
                            .filter(r -> studentMap.containsKey(r.getStudentId())
                                    && RenewalRisk.isHigh(r, studentMap.get(r.getStudentId()))).count();

                    List<Lesson> lessons = lessonMapper.selectList(new LambdaQueryWrapper<Lesson>()
                            .eq(Lesson::getOrgId, orgId).eq(Lesson::getLessonDate, today)
                            .eq(campus != null, Lesson::getCampusId, campus));
                    long attendanceCount = 0;
                    if (!lessons.isEmpty()) {
                        attendanceCount = nvl(attendanceMapper.selectCount(new LambdaQueryWrapper<Attendance>()
                                .in(Attendance::getLessonId, lessons.stream().map(Lesson::getId).toList())
                                .in(Attendance::getStatus, List.of("PRESENT", "LATE"))));
                    }
                    long pendingTodos = nvl(todoMapper.selectCount(new LambdaQueryWrapper<SysTodo>()
                            .eq(SysTodo::getOrgId, orgId).eq(SysTodo::getStatus, "PENDING")
                            .eq(campus != null, SysTodo::getCampusId, campus)));
                    long pendingComments = nvl(checkinMapper.selectCount(new LambdaQueryWrapper<Checkin>()
                            .eq(Checkin::getOrgId, orgId).eq(Checkin::getCommentStatus, "PENDING")));

                    Map<String, Object> result = new LinkedHashMap<>();
                    result.put("timeRange", "今日 " + today);
                    result.put("campusScope", campus == null ? "全机构" : "当前校区");
                    result.put("newLeads", newLeads);
                    result.put("leadFollow", leadStats);
                    result.put("renewalHighRisk", highRisk);
                    result.put("todayLessons", lessons.size());
                    result.put("todayAttendance", attendanceCount);
                    result.put("pendingTodos", pendingTodos);
                    result.put("pendingComments", pendingComments);
                    return result;
                });
    }

    // ==================== T08 报表 ====================

    private BotTool getReport() {
        String schema = "{\"type\":\"object\",\"properties\":{"
                + "\"type\":{\"type\":\"string\",\"enum\":[\"campus_compare\",\"fill_rate\",\"teacher_performance\",\"channel_roi\",\"gift_cost\"],\"description\":\"报表类型，默认 campus_compare\"},"
                + "\"from\":{\"type\":\"string\",\"description\":\"开始日期 yyyy-MM-dd\"},"
                + "\"to\":{\"type\":\"string\",\"description\":\"结束日期 yyyy-MM-dd\"}}}";
        return new ToolDef("get_report", "经营报表", "查询指定报表的聚合结果：多校区对比 / 满班率 / 教师绩效 / 渠道 ROI / 礼品成本。仅返回聚合指标。",
                schema, true, "REPORT", List.of("BOSS", "FINANCE"), (ctx, args) -> {
                    if (!scopeService.canViewReport()) {
                        throw new BizException(403, "当前账号无权查看报表，请到 PC 端查看有权限的页面");
                    }
                    String type = str(args, "type");
                    String from = str(args, "from");
                    String to = str(args, "to");
                    Result<Map<String, Object>> res = switch (type == null ? "" : type) {
                        case "fill_rate" -> reportController.fillRate();
                        case "teacher_performance" -> reportController.teacherPerformance(from, to);
                        case "channel_roi" -> reportController.channelRoi(from, to);
                        case "gift_cost" -> reportController.giftCost(from, to, null);
                        default -> reportController.campusCompare(from, to);
                    };
                    Map<String, Object> data = res.getData() == null ? new LinkedHashMap<>() : res.getData();
                    Map<String, Object> result = new LinkedHashMap<>();
                    result.put("type", type == null ? "campus_compare" : type);
                    result.put("from", from);
                    result.put("to", to);
                    result.put("data", data);
                    return result;
                });
    }

    // ==================== T09 客服未读/待认领 ====================

    private BotTool getWecomInbox() {
        return new ToolDef("get_wecom_inbox", "客服未读/待认领", "查询企微客服未读总数、待认领/人工接待/待回复会话列表（昵称/最近消息/时间）。",
                "{\"type\":\"object\",\"properties\":{\"limit\":{\"type\":\"integer\",\"default\":10}}}", true, "WECOM", List.of("BOSS", "SALES", "TEACHER"),
                (ctx, args) -> {
                    if (!scopeService.canSeeWecom()) {
                        throw new BizException(403, "当前角色未开通微信客服会话权限，请到 PC 端查看有权限的页面");
                    }
                    int limit = Math.min(20, Math.max(1, intVal(args, "limit", 10)));
                    Set<String> visible = scopeService.visibleWecomExternalUserIds();
                    List<WecomConversation> conversations = conversationMapper.selectList(new LambdaQueryWrapper<WecomConversation>()
                            .eq(WecomConversation::getOrgId, ctx.orgId())
                            .isNotNull(WecomConversation::getExternalUserId)
                            .ne(WecomConversation::getExternalUserId, "")
                            .orderByDesc(WecomConversation::getLastMessageTime)
                            .orderByDesc(WecomConversation::getId)
                            .last("limit 100")).stream()
                            .filter(c -> visible == null || visible.contains(c.getExternalUserId()))
                            .toList();
                    List<String> externalIds = conversations.stream().map(WecomConversation::getExternalUserId).distinct().toList();
                    Map<String, Integer> unread = wecomReadService.unreadByCustomer(ctx.orgId(), ctx.userId(), externalIds);
                    long unreadTotal = unread.values().stream().mapToInt(Integer::intValue).sum();
                    long pendingReply = conversations.stream().filter(c -> "PENDING".equals(c.getReplyStatus())).count();
                    long queued = conversations.stream().filter(c -> "QUEUED".equals(c.getHandoffStatus())).count();
                    long human = conversations.stream().filter(c -> "HUMAN".equals(c.getHandoffStatus())).count();

                    Map<String, Object> result = new LinkedHashMap<>();
                    result.put("totalConversations", conversations.size());
                    result.put("unreadTotal", unreadTotal);
                    result.put("pendingReply", pendingReply);
                    result.put("queuedHandoff", queued);
                    result.put("humanHandoff", human);
                    if (ctx.groupSummaryOnly()) {
                        result.put("items", List.of());
                        result.put("note", "群聊仅返回汇总数据，会话明细请私聊我查询");
                        return result;
                    }
                    List<Map<String, Object>> items = new ArrayList<>();
                    for (WecomConversation c : conversations) {
                        boolean need = "PENDING".equals(c.getReplyStatus()) || "QUEUED".equals(c.getHandoffStatus())
                                || unread.getOrDefault(c.getExternalUserId(), 0) > 0;
                        if (!need) {
                            continue;
                        }
                        Map<String, Object> item = new LinkedHashMap<>();
                        item.put("nickname", c.getNickname());
                        item.put("lastMessage", truncate(c.getLastMessage(), 80));
                        item.put("lastMessageTime", c.getLastMessageTime() == null ? null : DT.format(c.getLastMessageTime()));
                        item.put("replyStatus", c.getReplyStatus());
                        item.put("handoffStatus", c.getHandoffStatus());
                        item.put("unread", unread.getOrDefault(c.getExternalUserId(), 0));
                        items.add(item);
                        if (items.size() >= limit) {
                            break;
                        }
                    }
                    result.put("items", items);
                    return result;
                });
    }

    // ==================== T10 会话摘要 ====================

    private BotTool getConversationSummary() {
        String schema = "{\"type\":\"object\",\"properties\":{"
                + "\"keyword\":{\"type\":\"string\",\"description\":\"客户昵称关键词\"},"
                + "\"externalUserId\":{\"type\":\"string\"},\"limit\":{\"type\":\"integer\",\"default\":8}}}";
        return new ToolDef("get_conversation_summary", "会话摘要", "查询某位企微客户的会话摘要：客户阶段/标签/摘要/下一步与最近消息摘要。",
                schema, true, "WECOM", List.of("BOSS", "SALES", "TEACHER"), (ctx, args) -> {
                    if (!scopeService.canSeeWecom()) {
                        throw new BizException(403, "当前角色未开通微信客服会话权限");
                    }
                    String keyword = str(args, "keyword");
                    String externalUserId = str(args, "externalUserId");
                    int limit = Math.min(15, Math.max(1, intVal(args, "limit", 8)));
                    Set<String> visible = scopeService.visibleWecomExternalUserIds();
                    LambdaQueryWrapper<WecomConversation> query = new LambdaQueryWrapper<WecomConversation>()
                            .eq(WecomConversation::getOrgId, ctx.orgId())
                            .orderByDesc(WecomConversation::getLastMessageTime).orderByDesc(WecomConversation::getId);
                    if (externalUserId != null && !externalUserId.isBlank()) {
                        query.eq(WecomConversation::getExternalUserId, externalUserId);
                    } else if (keyword != null && !keyword.isBlank()) {
                        query.like(WecomConversation::getNickname, keyword);
                    }
                    List<WecomConversation> list = conversationMapper.selectList(query.last("limit 10")).stream()
                            .filter(c -> visible == null || visible.contains(c.getExternalUserId()))
                            .toList();
                    if (list.isEmpty()) {
                        throw new BizException(404, "没有找到符合条件的会话，或当前账号无权查看");
                    }
                    WecomConversation conversation = list.get(0);
                    Map<String, Object> result = new LinkedHashMap<>();
                    result.put("nickname", conversation.getNickname());
                    result.put("externalUserId", conversation.getExternalUserId());
                    result.put("replyStatus", conversation.getReplyStatus());
                    result.put("handoffStatus", conversation.getHandoffStatus());
                    result.put("aiStage", conversation.getAiStage());
                    result.put("aiTags", conversation.getAiTags());
                    result.put("aiSummary", conversation.getAiSummary());
                    result.put("aiNextAction", conversation.getAiNextAction());
                    result.put("aiMemoryAt", conversation.getAiMemoryAt() == null ? null : DT.format(conversation.getAiMemoryAt()));
                    result.put("lastMessageTime", conversation.getLastMessageTime() == null ? null : DT.format(conversation.getLastMessageTime()));
                    if (list.size() > 1) {
                        result.put("otherMatches", list.stream().skip(1).map(c -> c.getNickname() == null ? c.getExternalUserId() : c.getNickname()).toList());
                    }
                    if (!ctx.groupSummaryOnly()) {
                        List<WecomMessage> messages = wecomMessageMapper.selectList(new LambdaQueryWrapper<WecomMessage>()
                                .eq(WecomMessage::getOrgId, ctx.orgId())
                                .eq(WecomMessage::getExternalUserId, conversation.getExternalUserId())
                                .orderByDesc(WecomMessage::getId).last("limit " + limit));
                        result.put("recentMessages", messages.stream().map(m -> {
                            Map<String, Object> item = new LinkedHashMap<>();
                            item.put("direction", m.getDirection());
                            item.put("msgType", m.getMsgType());
                            item.put("content", truncate(m.getContent(), 200));
                            item.put("time", m.getSendTime() == null ? null : DT.format(m.getSendTime()));
                            return item;
                        }).toList());
                    }
                    return result;
                });
    }

    // ==================== T11 质检摘要 ====================

    private BotTool getQualitySummary() {
        return new ToolDef("get_quality_summary", "质检摘要", "查询近 7 天企微会话质检均分、等级分布、风险词与风险会话数。",
                "{\"type\":\"object\",\"properties\":{}}", true, "QUALITY", List.of("BOSS", "SALES"), (ctx, args) -> {
                    boolean allowed = ctx.boss() || permissionService.hasMenu(ctx.orgId(), ctx.role(), "/pc/quality");
                    if (!allowed) {
                        throw new BizException(403, "当前账号无权查看质检数据");
                    }
                    return qualityService.stats();
                });
    }

    // ==================== T12 触达摘要 ====================

    private BotTool getOutreachSummary() {
        return new ToolDef("get_outreach_summary", "触达摘要", "查询主动触达活动数、发送/回复/邀约/成交、成本、退订与黑名单数。",
                "{\"type\":\"object\",\"properties\":{}}", true, "OUTREACH", List.of("BOSS", "SALES"), (ctx, args) -> {
                    boolean allowed = ctx.boss() || permissionService.hasMenu(ctx.orgId(), ctx.role(), "/pc/outreach");
                    if (!allowed) {
                        throw new BizException(403, "当前账号无权查看主动触达数据");
                    }
                    Map<String, Object> stats = outreachService.stats(ctx.orgId());
                    Map<String, Object> result = new LinkedHashMap<>();
                    result.put("stats", stats);
                    List<Map<String, Object>> campaigns = outreachService.listCampaigns(ctx.orgId());
                    result.put("recentCampaigns", campaigns.stream().limit(5).toList());
                    long blacklist = nvl(outreachContactMapper.selectCount(new LambdaQueryWrapper<MktOutreachContact>()
                            .eq(MktOutreachContact::getOrgId, ctx.orgId()).eq(MktOutreachContact::getBlacklist, 1)));
                    long optOut = nvl(outreachContactMapper.selectCount(new LambdaQueryWrapper<MktOutreachContact>()
                            .eq(MktOutreachContact::getOrgId, ctx.orgId()).eq(MktOutreachContact::getOptOut, 1)));
                    result.put("blacklistCount", blacklist);
                    result.put("optOutCount", optOut);
                    return result;
                });
    }

    // ==================== T13 知识库/话术 ====================

    private BotTool searchKnowledge() {
        String schema = "{\"type\":\"object\",\"properties\":{\"query\":{\"type\":\"string\",\"description\":\"问题或关键词\"}},\"required\":[\"query\"]}";
        return new ToolDef("search_knowledge", "知识库/话术问答", "从机构知识库与销售话术库检索标准答复，适合回答退费政策、课程介绍、价格口径等问题。",
                schema, true, "KNOWLEDGE", List.of(), (ctx, args) -> {
                    String query = str(args, "query");
                    if (query == null || query.isBlank()) {
                        throw new BizException(400, "请提供要查询的问题");
                    }
                    String kw = query.trim();
                    List<KnowledgeItem> items = knowledgeItemMapper.selectList(new LambdaQueryWrapper<KnowledgeItem>()
                            .eq(KnowledgeItem::getOrgId, ctx.orgId()).eq(KnowledgeItem::getEnabled, 1)
                            .orderByAsc(KnowledgeItem::getSortNo).orderByDesc(KnowledgeItem::getHitCount).last("limit 200"));
                    List<KnowledgeItem> matched = items.stream()
                            .filter(item -> overlap(item.getQuestion(), kw) > 0 || overlap(item.getAnswer(), kw) > 0
                                    || kw.contains(item.getQuestion()) || item.getQuestion().contains(kw))
                            .sorted((a, b) -> Integer.compare(overlap(b.getQuestion(), kw) + overlap(b.getAnswer(), kw),
                                    overlap(a.getQuestion(), kw) + overlap(a.getAnswer(), kw)))
                            .limit(5).toList();
                    if (matched.isEmpty() && !items.isEmpty()) {
                        matched = items.stream().limit(3).toList();
                    }
                    List<Map<String, Object>> results = new ArrayList<>();
                    for (KnowledgeItem item : matched) {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("source", "知识库");
                        m.put("category", item.getCategory());
                        m.put("question", item.getQuestion());
                        m.put("answer", truncate(item.getAnswer(), 500));
                        results.add(m);
                    }
                    List<Map<String, Object>> scripts = scriptService.list(null, kw);
                    for (Map<String, Object> script : scripts.stream().limit(3).toList()) {
                        Map<String, Object> m = new LinkedHashMap<>();
                        m.put("source", "话术库");
                        m.put("category", script.get("category"));
                        m.put("title", script.get("title"));
                        m.put("content", truncate(String.valueOf(script.getOrDefault("content", "")), 400));
                        results.add(m);
                    }
                    Map<String, Object> result = new LinkedHashMap<>();
                    result.put("query", query);
                    result.put("total", results.size());
                    result.put("items", results);
                    if (results.isEmpty()) {
                        result.put("hint", "机构知识库暂未配置相关内容，可在 PC 端「机构知识库」补充标准答复");
                    }
                    return result;
                });
    }

    // ==================== T14 通讯录 ====================

    private BotTool getStaffDirectory() {
        String schema = "{\"type\":\"object\",\"properties\":{\"keyword\":{\"type\":\"string\"},\"role\":{\"type\":\"string\"}}}";
        return new ToolDef("get_staff_directory", "通讯录", "查询员工姓名、角色、校区、班级负责关系；手机号仅校长可见。",
                schema, true, "STAFF", List.of("BOSS"), (ctx, args) -> {
                    String keyword = str(args, "keyword");
                    String role = str(args, "role");
                    LambdaQueryWrapper<SysUser> query = new LambdaQueryWrapper<SysUser>()
                            .eq(SysUser::getOrgId, ctx.orgId())
                            .ne(SysUser::getRole, "PARENT")
                            .eq(SysUser::getStatus, "ACTIVE");
                    if (role != null && !role.isBlank()) {
                        query.eq(SysUser::getRole, role.toUpperCase());
                    }
                    if (keyword != null && !keyword.isBlank()) {
                        query.and(w -> w.like(SysUser::getName, keyword).or().like(SysUser::getTitle, keyword));
                    }
                    List<SysUser> users = userMapper.selectList(query.orderByAsc(SysUser::getId).last("limit 50"));
                    Map<Long, String> campusNames = campusNames(ctx.orgId());
                    Map<Long, List<String>> teacherClasses = new LinkedHashMap<>();
                    if (ctx.boss()) {
                        for (EduClass clazz : classMapper.selectList(new LambdaQueryWrapper<EduClass>()
                                .eq(EduClass::getOrgId, ctx.orgId()))) {
                            if (clazz.getTeacherId() != null) {
                                teacherClasses.computeIfAbsent(clazz.getTeacherId(), k -> new ArrayList<>()).add(clazz.getName());
                            }
                        }
                    }
                    List<Map<String, Object>> items = new ArrayList<>();
                    for (SysUser user : users) {
                        Map<String, Object> item = new LinkedHashMap<>();
                        item.put("name", user.getName());
                        item.put("role", user.getRole());
                        item.put("roleLabel", permissionService.labelFor(ctx.orgId(), user.getRole()));
                        item.put("campusName", campusNames.getOrDefault(user.getCampusId(), ""));
                        if (ctx.boss()) {
                            item.put("title", user.getTitle());
                            item.put("phone", user.getPhone());
                            item.put("classes", teacherClasses.getOrDefault(user.getId(), List.of()));
                        }
                        items.add(item);
                    }
                    Map<String, Object> result = new LinkedHashMap<>();
                    result.put("total", items.size());
                    result.put("items", items);
                    return result;
                });
    }

    // ==================== T15 续费风险 ====================

    private BotTool getRenewalRisks() {
        return new ToolDef("get_renewal_risks", "续费风险", "查询高续费风险学员名单（姓名/班级/剩余课时/到期日/风险），校长看全机构，顾问/老师看本人范围。",
                "{\"type\":\"object\",\"properties\":{\"limit\":{\"type\":\"integer\",\"default\":10,\"maximum\":20}}}",
                true, "RENEWAL", List.of("BOSS", "SALES", "TEACHER"), (ctx, args) -> {
                    if (scopeService.isFinance() || scopeService.isParent()) {
                        throw new BizException(403, "当前账号无权查看续费风险名单");
                    }
                    Long orgId = ctx.orgId();
                    Long campus = scopeService.campusFilter();
                    List<Student> students = studentMapper.selectList(new LambdaQueryWrapper<Student>()
                            .eq(Student::getOrgId, orgId)
                            .eq(campus != null, Student::getCampusId, campus));
                    List<Long> visible = scopeService.businessVisibleStudentIds();
                    Map<Long, Student> studentMap = students.stream()
                            .filter(s -> visible == null || visible.contains(s.getId()))
                            .collect(Collectors.toMap(Student::getId, Function.identity(), (a, b) -> a));
                    List<Renewal> renewals = renewalMapper.selectList(new LambdaQueryWrapper<Renewal>()
                            .eq(Renewal::getOrgId, orgId).notIn(Renewal::getStatus, List.of("DONE", "IGNORED"))
                            .orderByAsc(Renewal::getDueDate));
                    List<Renewal> scoped = renewals.stream().filter(r -> studentMap.containsKey(r.getStudentId())).toList();
                    long high = scoped.stream().filter(r -> RenewalRisk.HIGH.equals(RenewalRisk.level(r, studentMap.get(r.getStudentId())))).count();
                    long focus = scoped.stream().filter(r -> RenewalRisk.FOCUS.equals(RenewalRisk.level(r, studentMap.get(r.getStudentId())))).count();
                    Map<String, Object> result = new LinkedHashMap<>();
                    result.put("highRiskCount", high);
                    result.put("focusCount", focus);
                    if (ctx.groupSummaryOnly()) {
                        result.put("items", List.of());
                        result.put("note", "群聊仅返回汇总数据，学员名单请私聊我查询");
                        return result;
                    }
                    int limit = Math.min(20, Math.max(1, intVal(args, "limit", 10)));
                    Map<Long, EduClass> classes = classMap(orgId);
                    Map<Long, SysUser> users = userMap(orgId);
                    List<Map<String, Object>> items = new ArrayList<>();
                    for (Renewal r : scoped) {
                        Student s = studentMap.get(r.getStudentId());
                        if (!RenewalRisk.HIGH.equals(RenewalRisk.level(r, s))) {
                            continue;
                        }
                        Map<String, Object> item = new LinkedHashMap<>();
                        item.put("studentId", s.getId());
                        item.put("studentName", s.getName());
                        EduClass clazz = classes.get(s.getClassId());
                        item.put("className", clazz == null ? "" : clazz.getName());
                        item.put("remainingLessons", RenewalRisk.remaining(r, s));
                        item.put("daysLeft", RenewalRisk.daysLeft(r, s));
                        item.put("enrollEndDate", s.getEnrollEndDate());
                        SysUser owner = users.get(s.getOwnerId());
                        item.put("ownerName", owner == null ? "" : owner.getName());
                        items.add(item);
                        if (items.size() >= limit) {
                            break;
                        }
                    }
                    result.put("items", items);
                    result.put("truncated", high > items.size());
                    return result;
                });
    }

    // ==================== T16 沉睡客户 ====================

    private BotTool getDormantLeads() {
        return new ToolDef("get_dormant_leads", "沉睡客户", "查询沉睡客户数量、分层（长期未跟进/试听未转化）与可唤醒建议；不返回完整手机号。",
                "{\"type\":\"object\",\"properties\":{\"limit\":{\"type\":\"integer\",\"default\":10,\"maximum\":20}}}",
                true, "DORMANT", List.of("BOSS", "SALES"), (ctx, args) -> {
                    if (!ctx.boss() && !scopeService.isSales()) {
                        throw new BizException(403, "当前角色无权查看沉睡客户");
                    }
                    LambdaQueryWrapper<Lead> base = new LambdaQueryWrapper<Lead>()
                            .eq(Lead::getOrgId, ctx.orgId()).eq(Lead::getDeleted, 0)
                            .eq(Lead::getDormantFlag, 1);
                    Long campus = scopeService.campusFilter();
                    if (campus != null) {
                        base.eq(Lead::getCampusId, campus);
                    }
                    leadTestDataFilter.exclude(base);
                    if (!ctx.boss()) {
                        base.eq(Lead::getOwnerId, ctx.userId());
                    }
                    long total = nvl(leadMapper.selectCount(base));
                    LambdaQueryWrapper<Lead> inactiveQ = new LambdaQueryWrapper<Lead>()
                            .eq(Lead::getOrgId, ctx.orgId()).eq(Lead::getDeleted, 0)
                            .eq(Lead::getDormantFlag, 1).eq(Lead::getDormantType, "INACTIVE")
                            .eq(campus != null, Lead::getCampusId, campus)
                            .eq(!ctx.boss(), Lead::getOwnerId, ctx.userId());
                    leadTestDataFilter.exclude(inactiveQ);
                    long inactive = nvl(leadMapper.selectCount(inactiveQ));
                    long trial = total - inactive;
                    long blacklist = nvl(outreachContactMapper.selectCount(new LambdaQueryWrapper<MktOutreachContact>()
                            .eq(MktOutreachContact::getOrgId, ctx.orgId()).eq(MktOutreachContact::getBlacklist, 1)));
                    long optOut = nvl(outreachContactMapper.selectCount(new LambdaQueryWrapper<MktOutreachContact>()
                            .eq(MktOutreachContact::getOrgId, ctx.orgId()).eq(MktOutreachContact::getOptOut, 1)));

                    Map<String, Object> result = new LinkedHashMap<>();
                    result.put("total", total);
                    result.put("inactiveCount", inactive);
                    result.put("trialNotConvertedCount", trial);
                    result.put("blacklistCount", blacklist);
                    result.put("optOutCount", optOut);
                    result.put("reachableCount", Math.max(0, total - blacklist - optOut));
                    if (ctx.groupSummaryOnly()) {
                        result.put("items", List.of());
                        result.put("note", "群聊仅返回汇总数据，名单请私聊我查询");
                        return result;
                    }
                    int limit = Math.min(20, Math.max(1, intVal(args, "limit", 10)));
                    List<Lead> leads = leadMapper.selectList(base.orderByDesc(Lead::getDormantAt).last("limit " + limit));
                    Map<Long, SysUser> users = userMap(ctx.orgId());
                    result.put("items", leads.stream().map(l -> {
                        Map<String, Object> item = new LinkedHashMap<>();
                        item.put("id", l.getId());
                        item.put("childName", l.getChildName());
                        item.put("parentName", l.getParentName());
                        item.put("phone", PermissionService.maskPhone(l.getPhone()));
                        item.put("dormantType", l.getDormantType());
                        item.put("dormantAt", l.getDormantAt() == null ? null : DT.format(l.getDormantAt()));
                        item.put("stage", l.getStage());
                        SysUser owner = users.get(l.getOwnerId());
                        item.put("ownerName", owner == null ? "公海" : owner.getName());
                        return item;
                    }).toList());
                    return result;
                });
    }

    // ==================== T17 课后反馈草稿 ====================

    private BotTool draftFeedback() {
        String schema = "{\"type\":\"object\",\"properties\":{"
                + "\"studentId\":{\"type\":\"integer\"},\"keyword\":{\"type\":\"string\"},"
                + "\"lessonId\":{\"type\":\"integer\"},\"rawNote\":{\"type\":\"string\"},"
                + "\"length\":{\"type\":\"string\",\"enum\":[\"short\",\"long\"]}}}";
        return new ToolDef("draft_feedback", "生成课后反馈草稿", "根据学员近期打卡与课堂备注生成家长可读的课后反馈草稿（只生成草稿，不自动发给家长）。",
                schema, true, "TEACHING", List.of("BOSS", "TEACHER"), (ctx, args) -> {
                    if (!ctx.boss() && !scopeService.isTeacher()) {
                        throw new BizException(403, "当前角色无权生成课后反馈草稿");
                    }
                    Long studentId = longVal(args, "studentId");
                    String keyword = str(args, "keyword");
                    Student student;
                    if (studentId != null) {
                        student = studentMapper.selectById(studentId);
                        if (student == null || !Objects.equals(student.getOrgId(), ctx.orgId())) {
                            throw new BizException(404, "未找到该学员");
                        }
                    } else {
                        if (keyword == null || keyword.isBlank()) {
                            throw new BizException(400, "请提供学员 id 或姓名");
                        }
                        List<Student> matches = studentMapper.selectList(new LambdaQueryWrapper<Student>()
                                .eq(Student::getOrgId, ctx.orgId()).like(Student::getName, keyword).last("limit 5"));
                        if (matches.isEmpty()) {
                            throw new BizException(404, "没有找到符合条件的学员");
                        }
                        if (matches.size() > 1) {
                            throw new BizException(400, "找到多名学员，请用 studentId 指定");
                        }
                        student = matches.get(0);
                    }
                    if (!scopeService.canAccessBusinessStudent(student)) {
                        throw new BizException(403, "当前账号无权查看该学员");
                    }
                    Map<String, Object> draft = aiService.feedbackDraft(student.getId(), longVal(args, "lessonId"),
                            str(args, "rawNote"), str(args, "length"));
                    Map<String, Object> result = new LinkedHashMap<>();
                    result.put("studentId", student.getId());
                    result.put("studentName", student.getName());
                    result.put("draft", draft);
                    result.put("note", "已生成草稿，未发送给家长；请到 PC 端「课后反馈」确认后发送");
                    return result;
                });
    }

    // ==================== T18 企微办公助手 ====================

    private BotTool officeAssist() {
        String schema = "{\"type\":\"object\",\"properties\":{"
                + "\"topic\":{\"type\":\"string\",\"enum\":[\"doc\",\"calendar\",\"meeting\",\"drive\",\"todo\",\"approval\"]},"
                + "\"content\":{\"type\":\"string\",\"description\":\"需要整理的正文或安排\"}}}";
        return new ToolDef("office_assist", "企微办公助手", "整理周报/会议纪要/日程安排等内容，并说明如何在企业微信文档、日程、会议、待办中使用。",
                schema, true, "OFFICE", List.of(), (ctx, args) -> {
                    String topic = str(args, "topic");
                    String content = str(args, "content");
                    Map<String, Object> result = new LinkedHashMap<>();
                    result.put("topic", topic == null ? "doc" : topic);
                    result.put("content", truncate(content, 2000));
                    result.put("guidance", List.of(
                            "企微文档：复制上方内容，在企业微信「文档」中新建文档粘贴即可；如需机器人自动写入，需管理员在企微后台为机器人开通文档权限后升级网关。",
                            "日程/会议：在企业微信「日程」中新建，粘贴时间与参与人；当前版本不自动创建企微会议。",
                            "企微待办：可直接对我说「建个待办：明天 10 点 回访乐乐妈妈」，我会先出确认卡片。",
                            "审批：请在企微「工作台 → 审批」提交，或到启明AI PC 端对应审批页发起。"));
                    return result;
                });
    }

    // ==================== 通用辅助 ====================

    private Map<Long, SysUser> userMap(Long orgId) {
        return userMapper.selectList(new LambdaQueryWrapper<SysUser>().eq(SysUser::getOrgId, orgId)).stream()
                .collect(Collectors.toMap(SysUser::getId, Function.identity(), (a, b) -> a));
    }

    private Map<Long, EduClass> classMap(Long orgId) {
        return classMapper.selectList(new LambdaQueryWrapper<EduClass>().eq(EduClass::getOrgId, orgId)).stream()
                .collect(Collectors.toMap(EduClass::getId, Function.identity(), (a, b) -> a));
    }

    private Map<Long, String> campusNames(Long orgId) {
        Map<Long, String> map = new LinkedHashMap<>();
        for (Campus campus : campusMapper.selectList(new LambdaQueryWrapper<Campus>().eq(Campus::getOrgId, orgId))) {
            map.put(campus.getId(), campus.getName());
        }
        return map;
    }

    private int remaining(Student student) {
        int total = student.getTotalLessons() == null ? 0 : student.getTotalLessons();
        int used = student.getUsedLessons() == null ? 0 : student.getUsedLessons();
        return Math.max(0, total - used);
    }

    private long daysLeft(LocalDate enrollEndDate) {
        return enrollEndDate == null ? 0 : java.time.temporal.ChronoUnit.DAYS.between(LocalDate.now(), enrollEndDate);
    }

    private int overlap(String text, String query) {
        if (text == null || query == null || text.isBlank() || query.isBlank()) {
            return 0;
        }
        String cleanText = text.replaceAll("[\\s，。？！、,.?!:：;；]", "");
        String cleanQuery = query.replaceAll("[\\s，。？！、,.?!:：;；]", "");
        int hit = 0;
        for (int i = 0; i + 2 <= cleanQuery.length(); i++) {
            String gram = cleanQuery.substring(i, i + 2);
            if (cleanText.contains(gram)) {
                hit++;
            }
        }
        return hit;
    }

    static String str(Map<String, Object> args, String key) {
        if (args == null) {
            return null;
        }
        Object value = args.get(key);
        if (value == null) {
            return null;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() || "null".equalsIgnoreCase(text) ? null : text;
    }

    static Long longVal(Map<String, Object> args, String key) {
        if (args == null) {
            return null;
        }
        Object value = args.get(key);
        if (value == null) {
            return null;
        }
        if (value instanceof Number n) {
            return n.longValue();
        }
        try {
            String text = String.valueOf(value).trim();
            return text.isEmpty() ? null : Long.parseLong(text);
        } catch (Exception e) {
            return null;
        }
    }

    static int intVal(Map<String, Object> args, String key, int def) {
        Long value = longVal(args, key);
        return value == null ? def : value.intValue();
    }

    static boolean bool(Map<String, Object> args, String key) {
        if (args == null) {
            return false;
        }
        Object value = args.get(key);
        if (value instanceof Boolean b) {
            return b;
        }
        return value != null && ("true".equalsIgnoreCase(String.valueOf(value)) || "1".equals(String.valueOf(value)));
    }

    static LocalDate parseDate(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(value.trim().substring(0, Math.min(10, value.trim().length())));
        } catch (Exception e) {
            return null;
        }
    }

    static String truncate(String text, int max) {
        if (text == null) {
            return null;
        }
        return text.length() <= max ? text : text.substring(0, max) + "…";
    }

    static long nvl(Long value) {
        return value == null ? 0L : value;
    }
}
