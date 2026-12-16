package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.EduSurvey;
import com.qiming.ai.entity.Lead;
import com.qiming.ai.entity.SysTodo;
import com.qiming.ai.mapper.EduSurveyMapper;
import com.qiming.ai.mapper.LeadMapper;
import com.qiming.ai.mapper.SysTodoMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 统一待办：谁该跟进、是否已完成，都能在待办里看到
 */
@Service
@RequiredArgsConstructor
public class TodoService {

    private final SysTodoMapper todoMapper;
    private final LeadMapper leadMapper;
    private final EduSurveyMapper surveyMapper;
    private final ScopeService scopeService;

    /**
     * 通知 / 审计类事件不进入待办中心：它们不需要校长执行动作，
     * 混在待办里会把收款、续费、考勤这些真正要做的事淹没。
     */
    private static final List<String> NON_ACTIONABLE_TYPES =
            List.of("PLATFORM_ACCESS", "COURSEWARE_REVIEW_RESULT");

    /**
     * 生成待办：审核回调、定时任务、家长会/交接等都走这里，统一交给同一个判重入口
     */
    public SysTodo create(Long orgId, Long campusId, String type, String title, String content,
                          String refType, Long refId, Long assigneeId, LocalDateTime dueAt) {
        return saveOrReuse(orgId, campusId, type, title, content, refType, refId, assigneeId, dueAt, false);
    }

    /**
     * 同一来源只保留一条待办，避免家长每发一条消息就堆一条
     */
    public SysTodo createIfAbsent(Long orgId, Long campusId, String type, String title, String content,
                                  String refType, Long refId, Long assigneeId, LocalDateTime dueAt) {
        return saveOrReuse(orgId, campusId, type, title, content, refType, refId, assigneeId, dueAt, false);
    }

    /**
     * 同一来源只保留一条待办；已存在时刷新标题、内容与截止时间。
     * 沉睡唤醒需要每次都带上最新话术，不能沿用上次的旧文案。
     */
    public SysTodo upsertPending(Long orgId, Long campusId, String type, String title, String content,
                                 String refType, Long refId, Long assigneeId, LocalDateTime dueAt) {
        return saveOrReuse(orgId, campusId, type, title, content, refType, refId, assigneeId, dueAt, true);
    }

    /**
     * 统一判重入口：跨状态查找同一条待办，命中就复用（已完成的重新打开），不再插入新行。
     * 只在同一业务对象真的第一次出现时才新建，避免定时任务重复跑、页面重复提交把同名待办堆成两条，
     * 也避免已完成的历史记录被重复计入完成率。
     *
     * @param refreshPending 命中未完成待办时是否刷新内容（沉睡唤醒需要换最新话术，其余保持原样，防止截止时间被反复推迟）
     */
    private SysTodo saveOrReuse(Long orgId, Long campusId, String type, String title, String content,
                                String refType, Long refId, Long assigneeId, LocalDateTime dueAt,
                                boolean refreshPending) {
        LocalDateTime effectiveDueAt = dueAt == null ? LocalDateTime.now().plusDays(1) : dueAt;
        SysTodo exists = findExisting(orgId, type, title, refType, refId, assigneeId);
        if (exists == null) {
            SysTodo todo = new SysTodo();
            todo.setOrgId(orgId);
            todo.setCampusId(campusId);
            todo.setType(type);
            todo.setTitle(title);
            todo.setContent(content);
            todo.setRefType(refType);
            todo.setRefId(refId);
            todo.setAssigneeId(assigneeId);
            todo.setDueAt(effectiveDueAt);
            todo.setStatus("PENDING");
            todo.setOverdueNotified(0);
            todo.setCreatedAt(LocalDateTime.now());
            todoMapper.insert(todo);
            return todo;
        }
        boolean reopened = !"PENDING".equals(exists.getStatus());
        if (!reopened && !refreshPending) {
            // 已经在待办列表里的同一件事，保持原记录不动
            return exists;
        }
        LambdaUpdateWrapper<SysTodo> update = new LambdaUpdateWrapper<SysTodo>()
                .eq(SysTodo::getId, exists.getId())
                .set(SysTodo::getTitle, title == null ? exists.getTitle() : title)
                .set(SysTodo::getContent, content)
                .set(SysTodo::getAssigneeId, assigneeId)
                .set(SysTodo::getCampusId, campusId == null ? exists.getCampusId() : campusId)
                .set(SysTodo::getDueAt, effectiveDueAt)
                .set(SysTodo::getOverdueNotified, 0);
        // 同一件事换了业务主键（例如课件又提交了新版本），把记录挂到最新的业务对象上，
        // 这样审核通过时按业务键关闭的仍是同一条待办
        if (refType != null && refId != null
                && (!refType.equals(exists.getRefType()) || !refId.equals(exists.getRefId()))) {
            update.set(SysTodo::getRefType, refType).set(SysTodo::getRefId, refId);
        }
        if (reopened) {
            // 业务事件重新打开：历史记录拉回待办，清掉完成痕迹，不再插新行
            update.set(SysTodo::getStatus, "PENDING")
                    .set(SysTodo::getDoneAt, null)
                    .set(SysTodo::getDoneBy, null);
        }
        todoMapper.update(null, update);
        return todoMapper.selectById(exists.getId());
    }

    /**
     * 查找同一件事已经存在的待办（不限状态）：
     * 1）有业务主键（同一课件版本 / 同一线索 / 同一问卷）时按业务键判重；
     * 2）再按「type + 标题 + 负责人」兜底：有业务主键的记录只要已完成过，就复用（重新打开），
     *    避免同一件事换了业务主键（如课件又提交了新版本）又生成一条同名待办；
     * 3）无业务主键的通用待办（手工待办等）只按当天建的记录判重，不复活很久以前的历史记录。
     */
    private SysTodo findExisting(Long orgId, String type, String title, String refType, Long refId,
                                 Long assigneeId) {
        if (orgId == null || type == null) {
            return null;
        }
        if (refType != null && refId != null) {
            SysTodo sameRef = todoMapper.selectOne(new LambdaQueryWrapper<SysTodo>()
                    .eq(SysTodo::getOrgId, orgId)
                    .eq(SysTodo::getType, type)
                    .eq(SysTodo::getRefType, refType)
                    .eq(SysTodo::getRefId, refId)
                    .orderByDesc(SysTodo::getId)
                    .last("limit 1"));
            if (sameRef != null) {
                return sameRef;
            }
        }
        if (title == null || title.isBlank()) {
            return null;
        }
        LocalDateTime dayStart = LocalDate.now().atStartOfDay();
        LocalDateTime dayEnd = dayStart.plusDays(1);
        LambdaQueryWrapper<SysTodo> sameTitle = new LambdaQueryWrapper<SysTodo>()
                .eq(SysTodo::getOrgId, orgId)
                .eq(SysTodo::getType, type)
                .eq(SysTodo::getTitle, title)
                .and(w -> w.and(x -> x.isNull(SysTodo::getRefId)
                                .ge(SysTodo::getCreatedAt, dayStart)
                                .lt(SysTodo::getCreatedAt, dayEnd))
                        .or(x -> x.isNotNull(SysTodo::getRefId)
                                .eq(SysTodo::getStatus, "DONE")))
                .orderByAsc(SysTodo::getId)
                .last("limit 1");
        if (assigneeId == null) {
            sameTitle.isNull(SysTodo::getAssigneeId);
        } else {
            sameTitle.eq(SysTodo::getAssigneeId, assigneeId);
        }
        return todoMapper.selectOne(sameTitle);
    }

    public List<SysTodo> list(String status) {
        LambdaQueryWrapper<SysTodo> query = new LambdaQueryWrapper<SysTodo>()
                .eq(SysTodo::getOrgId, UserContext.orgId())
                .notIn(SysTodo::getType, NON_ACTIONABLE_TYPES)
                .orderByAsc(SysTodo::getDueAt)
                .orderByDesc(SysTodo::getId)
                .last("limit 200");
        if (status != null && !status.isBlank() && !"ALL".equalsIgnoreCase(status)) {
            query.eq(SysTodo::getStatus, status.toUpperCase());
        }
        if (!scopeService.isBoss() && !scopeService.isPlatformAdmin()) {
            query.eq(SysTodo::getAssigneeId, UserContext.userId());
        }
        return todoMapper.selectList(query);
    }

    public long pendingCount() {
        return countByStatus("PENDING");
    }

    /**
     * 同一过滤口径下的待办总数（待处理 + 已完成），移动端用来说明
     * 「待处理 10 / 共 11」，不再只给一个容易被误解的待处理数
     */
    public long totalCount() {
        return countByStatus(null);
    }

    private long countByStatus(String status) {
        LambdaQueryWrapper<SysTodo> query = new LambdaQueryWrapper<SysTodo>()
                .eq(SysTodo::getOrgId, UserContext.orgId())
                .notIn(SysTodo::getType, NON_ACTIONABLE_TYPES);
        if (status != null) {
            query.eq(SysTodo::getStatus, status);
        }
        if (!scopeService.isBoss() && !scopeService.isPlatformAdmin()) {
            query.eq(SysTodo::getAssigneeId, UserContext.userId());
        }
        Long count = todoMapper.selectCount(query);
        return count == null ? 0 : count;
    }

    /**
     * 同一学员是否已经有同类型、同标题的待办在处理中。
     * 定时任务按「学员 + 待办类型 + 标题 + 负责人」判重，避免同一学员多条反馈各生成一条同名提醒。
     */
    public boolean hasPendingByTitle(Long orgId, String type, String title, Long assigneeId) {
        if (orgId == null || type == null || title == null || title.isBlank()) {
            return false;
        }
        LambdaQueryWrapper<SysTodo> query = new LambdaQueryWrapper<SysTodo>()
                .eq(SysTodo::getOrgId, orgId)
                .eq(SysTodo::getType, type)
                .eq(SysTodo::getTitle, title)
                .eq(SysTodo::getStatus, "PENDING");
        if (assigneeId == null) {
            query.isNull(SysTodo::getAssigneeId);
        } else {
            query.eq(SysTodo::getAssigneeId, assigneeId);
        }
        Long count = todoMapper.selectCount(query);
        return count != null && count > 0;
    }

    /**
     * 关闭同标题、同负责人的重复待办，只保留最新一条。
     * 定时提醒类任务（课后反馈未读 / 未发送）按学员聚合，避免同一学员多条反馈堆成多条同名待办。
     */
    public int closeDuplicatePending(List<String> types) {
        if (types == null || types.isEmpty()) {
            return 0;
        }
        List<SysTodo> pending = todoMapper.selectList(new LambdaQueryWrapper<SysTodo>()
                .in(SysTodo::getType, types)
                .eq(SysTodo::getStatus, "PENDING")
                .orderByAsc(SysTodo::getId));
        java.util.Map<String, SysTodo> latest = new java.util.LinkedHashMap<>();
        int closed = 0;
        for (SysTodo todo : pending) {
            String key = todo.getOrgId() + "|" + todo.getType() + "|" + todo.getTitle() + "|"
                    + (todo.getAssigneeId() == null ? "-" : todo.getAssigneeId());
            SysTodo previous = latest.put(key, todo);
            if (previous == null) {
                continue;
            }
            todoMapper.update(null, new LambdaUpdateWrapper<SysTodo>()
                    .eq(SysTodo::getId, previous.getId())
                    .eq(SysTodo::getStatus, "PENDING")
                    .set(SysTodo::getStatus, "DONE")
                    .set(SysTodo::getDoneAt, LocalDateTime.now()));
            closed++;
        }
        return closed;
    }

    public SysTodo done(Long id) {        SysTodo todo = todoMapper.selectById(id);
        if (todo == null || !java.util.Objects.equals(todo.getOrgId(), UserContext.orgId())) {
            throw new BizException("待办不存在");
        }
        boolean manager = scopeService.isBoss() || scopeService.isPlatformAdmin();
        if (!manager && !java.util.Objects.equals(todo.getAssigneeId(), UserContext.userId())) {
            throw new BizException(403, "只能完成分配给你的待办");
        }
        todo.setStatus("DONE");
        todo.setDoneAt(LocalDateTime.now());
        todo.setDoneBy(UserContext.userId());
        todoMapper.updateById(todo);
        // 沉睡唤醒待办被处理，说明客户已经跟过，立即退出沉睡，避免第二天又弹出来
        if ("DORMANT_WAKE".equals(todo.getType()) && "LEAD".equals(todo.getRefType())
                && todo.getRefId() != null) {
            leadMapper.update(null, new LambdaUpdateWrapper<Lead>()
                    .eq(Lead::getId, todo.getRefId())
                    .eq(Lead::getOrgId, todo.getOrgId())
                    .set(Lead::getDormantFlag, 0)
                    .set(Lead::getDormantType, null)
                    .set(Lead::getDormantAt, null)
                    .set(Lead::getWakeAt, LocalDateTime.now()));
        }
        // 低分回访待办完成，把回访结果回写到问卷上，家长回访不再只停在待办状态
        if ("SURVEY_FOLLOWUP".equals(todo.getType()) && "SURVEY".equals(todo.getRefType())
                && todo.getRefId() != null) {
            surveyMapper.update(null, new LambdaUpdateWrapper<EduSurvey>()
                    .eq(EduSurvey::getId, todo.getRefId())
                    .eq(EduSurvey::getOrgId, todo.getOrgId())
                    .set(EduSurvey::getFollowUpAt, LocalDateTime.now())
                    .set(EduSurvey::getFollowUpBy, UserContext.userId())
                    .set(EduSurvey::getFollowUpResult, "已完成回访"));
        }
        return todo;
    }

    /**
     * 按业务主键关闭待办：学员分班完成后「待分班」待办自动完成，不用人工再去点一次
     */
    public int closePendingByRef(Long orgId, String type, String refType, Long refId, Long doneBy) {
        if (orgId == null || type == null || refType == null || refId == null) {
            return 0;
        }
        return todoMapper.update(null, new LambdaUpdateWrapper<SysTodo>()
                .eq(SysTodo::getOrgId, orgId)
                .eq(SysTodo::getType, type)
                .eq(SysTodo::getRefType, refType)
                .eq(SysTodo::getRefId, refId)
                .eq(SysTodo::getStatus, "PENDING")
                .set(SysTodo::getStatus, "DONE")
                .set(SysTodo::getDoneAt, LocalDateTime.now())
                .set(SysTodo::getDoneBy, doneBy));
    }

    /**
     * 批量关闭某类待办：积分充值到账后，该企业挂着的余额预警待办自动完成，避免老板继续看到过期提醒
     */
    public int closePending(Long orgId, String type, Long doneBy) {
        if (orgId == null || type == null || type.isBlank()) {
            return 0;
        }
        return todoMapper.update(null, new LambdaUpdateWrapper<SysTodo>()
                .eq(SysTodo::getOrgId, orgId)
                .eq(SysTodo::getType, type)
                .eq(SysTodo::getStatus, "PENDING")
                .set(SysTodo::getStatus, "DONE")
                .set(SysTodo::getDoneAt, LocalDateTime.now())
                .set(SysTodo::getDoneBy, doneBy));
    }
}
