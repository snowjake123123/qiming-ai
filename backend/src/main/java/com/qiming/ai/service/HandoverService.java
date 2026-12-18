package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.entity.EduClass;
import com.qiming.ai.entity.Lead;
import com.qiming.ai.entity.LeadClaimLog;
import com.qiming.ai.entity.Student;
import com.qiming.ai.entity.SysHandover;
import com.qiming.ai.entity.SysTodo;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.entity.Trial;
import com.qiming.ai.mapper.EduClassMapper;
import com.qiming.ai.mapper.LeadClaimLogMapper;
import com.qiming.ai.mapper.LeadMapper;
import com.qiming.ai.mapper.StudentMapper;
import com.qiming.ai.mapper.SysHandoverMapper;
import com.qiming.ai.mapper.SysTodoMapper;
import com.qiming.ai.mapper.SysUserMapper;
import com.qiming.ai.mapper.TrialMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 离职交接：把离职人员名下的线索、学员（分管人）、班级（授课老师）、试听与待办
 * 一次性转给接收人，然后停用原账号。原账号不能再登录，数据全部归接收人。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class HandoverService {

    public static final String SCOPE_LEAD = "LEAD";
    public static final String SCOPE_STUDENT = "STUDENT";
    public static final String SCOPE_CLASS = "CLASS";
    public static final String SCOPE_TRIAL = "TRIAL";
    public static final String SCOPE_TODO = "TODO";
    private static final List<String> ALL_SCOPES = List.of(SCOPE_LEAD, SCOPE_STUDENT, SCOPE_CLASS,
            SCOPE_TRIAL, SCOPE_TODO);

    private final SysUserMapper userMapper;
    private final LeadMapper leadMapper;
    private final StudentMapper studentMapper;
    private final EduClassMapper classMapper;
    private final TrialMapper trialMapper;
    private final SysTodoMapper todoMapper;
    private final LeadClaimLogMapper claimLogMapper;
    private final SysHandoverMapper handoverMapper;
    private final TodoService todoService;
    private final com.qiming.ai.wecom.WecomReadService readService;
    private final ObjectMapper objectMapper;

    public Map<String, Object> preview(Long orgId, Long fromId) {
        SysUser from = requireStaff(orgId, fromId);
        Map<String, Long> counts = counts(orgId, fromId);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("fromUser", userView(from));
        result.put("counts", counts);
        result.put("total", counts.values().stream().mapToLong(Long::longValue).sum());
        result.put("items", scopeItems(counts));
        return result;
    }

    @Transactional
    public Map<String, Object> execute(Long orgId, Long operatorId, Long fromId, Map<String, Object> body) {
        SysUser from = requireStaff(orgId, fromId);
        if (Objects.equals(fromId, operatorId)) {
            throw new BizException("不能给自己做离职交接");
        }
        boolean redo = from.getHandoverToId() != null;
        if (redo) {
            // 已离职但还有没勾选的数据（如只交接了线索没交接学员），允许继续交接剩余部分
            Map<String, Long> remaining = counts(orgId, fromId);
            if (remaining.values().stream().allMatch(value -> value == null || value == 0)) {
                throw new BizException("该账号已经完成过离职交接，且没有剩余数据需要交接");
            }
        }
        Long toId = body == null || body.get("toUserId") == null
                ? null : Long.valueOf(String.valueOf(body.get("toUserId")));
        if (toId == null) {
            throw new BizException("请选择接收人");
        }
        if (Objects.equals(toId, fromId)) {
            throw new BizException("接收人不能是离职人员本人");
        }
        SysUser to = requireStaff(orgId, toId);
        if (!"ACTIVE".equalsIgnoreCase(to.getStatus())) {
            throw new BizException("接收人账号已停用，请选择在职员工");
        }
        // 跨校区交接会导致接手人按校区看不到这些数据，先拦截
        if (from.getCampusId() != null && to.getCampusId() != null
                && !Objects.equals(from.getCampusId(), to.getCampusId())) {
            throw new BizException("接收人和离职人员不在同一校区，请选择本校区的员工接手");
        }
        if (!redo) {
            requireNotLastBoss(orgId, from);
        }

        List<String> scopes = scopes(body == null ? null : body.get("scopes"));
        String reason = body == null || body.get("reason") == null
                ? null : String.valueOf(body.get("reason")).trim();
        LocalDateTime now = LocalDateTime.now();

        Map<String, Long> counts = new LinkedHashMap<>();
        for (String scope : ALL_SCOPES) {
            counts.put(scope, 0L);
        }
        // 交接涉及的微信客户：线索与学员可能指向同一个人，最后按 externalUserId 去重批量写一次已读基线
        List<String> handoverExternalUserIds = new ArrayList<>();
        if (scopes.contains(SCOPE_LEAD)) {
            counts.put(SCOPE_LEAD, transferLeads(orgId, from, to, now, handoverExternalUserIds));
            // 沉睡唤醒待办跟着线索走，不能留在停用账号上无人处理
            transferDormantTodos(orgId, fromId, toId);
        }
        if (scopes.contains(SCOPE_STUDENT)) {
            counts.put(SCOPE_STUDENT, transferStudents(orgId, fromId, toId, handoverExternalUserIds));
        }
        if (scopes.contains(SCOPE_CLASS)) {
            counts.put(SCOPE_CLASS, transferClasses(orgId, fromId, toId));
        }
        if (scopes.contains(SCOPE_TRIAL)) {
            counts.put(SCOPE_TRIAL, transferTrials(orgId, fromId, toId));
        }
        if (scopes.contains(SCOPE_TODO)) {
            counts.put(SCOPE_TODO, transferTodos(orgId, fromId, toId));
        }
        // 归属变更已经落库，再写新负责人的已读水位：交接前的历史不算未读，失败也不回滚归属
        if (!handoverExternalUserIds.isEmpty()) {
            readService.onOwnerChangedBatch(orgId, handoverExternalUserIds, toId, "HANDOVER", now);
        }

        from.setStatus("DISABLED");
        from.setHandoverToId(toId);
        from.setHandoverAt(now);
        userMapper.updateById(from);

        SysHandover record = new SysHandover();
        record.setOrgId(orgId);
        record.setFromUserId(fromId);
        record.setFromUserName(from.getName());
        record.setToUserId(toId);
        record.setToUserName(to.getName());
        record.setScopes(String.join(",", scopes));
        record.setCountsJson(toJson(counts));
        record.setReason(reason);
        record.setCreatedBy(operatorId);
        record.setCreatedAt(now);
        handoverMapper.insert(record);

        long total = counts.values().stream().mapToLong(Long::longValue).sum();
        todoService.create(orgId, to.getCampusId(), "HANDOVER",
                "离职交接：" + from.getName() + " 的客户与学员已转给你",
                "共接手 " + total + " 项：" + summaryText(counts) + "。"
                        + (reason == null || reason.isBlank() ? "" : "交接说明：" + reason)
                        + "。请尽快回访线索与学员家长，避免客户流失。",
                "USER", fromId, toId, now.plusDays(3));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", record.getId());
        result.put("fromUser", userView(from));
        result.put("toUser", userView(to));
        result.put("scopes", scopes);
        result.put("counts", counts);
        result.put("total", total);
        result.put("reason", reason);
        result.put("createdAt", now);
        log.info("handover org={} from={} to={} scopes={} counts={}", orgId, fromId, toId, scopes, counts);
        return result;
    }

    public List<Map<String, Object>> history(Long orgId) {
        return handoverMapper.selectList(new LambdaQueryWrapper<SysHandover>()
                        .eq(SysHandover::getOrgId, orgId)
                        .orderByDesc(SysHandover::getId)
                        .last("limit 30")).stream()
                .map(record -> {
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("id", record.getId());
                    row.put("fromUserId", record.getFromUserId());
                    row.put("fromUserName", record.getFromUserName());
                    row.put("toUserId", record.getToUserId());
                    row.put("toUserName", record.getToUserName());
                    row.put("scopes", record.getScopes());
                    row.put("counts", readCounts(record.getCountsJson()));
                    row.put("reason", record.getReason());
                    row.put("createdAt", record.getCreatedAt());
                    return row;
                }).toList();
    }

    // ---------------------------------------------------------------- 统计

    private Map<String, Long> counts(Long orgId, Long userId) {
        Map<String, Long> counts = new LinkedHashMap<>();
        counts.put(SCOPE_LEAD, count(leadMapper.selectCount(new LambdaQueryWrapper<Lead>()
                .eq(Lead::getOrgId, orgId)
                .eq(Lead::getDeleted, 0)
                .eq(Lead::getOwnerId, userId))));
        counts.put(SCOPE_STUDENT, count(studentMapper.selectCount(new LambdaQueryWrapper<Student>()
                .eq(Student::getOrgId, orgId)
                .eq(Student::getOwnerId, userId))));
        counts.put(SCOPE_CLASS, count(classMapper.selectCount(new LambdaQueryWrapper<EduClass>()
                .eq(EduClass::getOrgId, orgId)
                .eq(EduClass::getTeacherId, userId))));
        counts.put(SCOPE_TRIAL, count(trialMapper.selectCount(new LambdaQueryWrapper<Trial>()
                .eq(Trial::getOrgId, orgId)
                .and(w -> w.eq(Trial::getCreatedBy, userId).or().eq(Trial::getTeacherId, userId)))));
        counts.put(SCOPE_TODO, count(todoMapper.selectCount(new LambdaQueryWrapper<SysTodo>()
                .eq(SysTodo::getOrgId, orgId)
                .eq(SysTodo::getAssigneeId, userId)
                .eq(SysTodo::getStatus, "PENDING"))));
        return counts;
    }

    private List<Map<String, Object>> scopeItems(Map<String, Long> counts) {
        List<Map<String, Object>> items = new ArrayList<>();
        items.add(scopeItem(SCOPE_LEAD, "名下线索", counts.get(SCOPE_LEAD), "含公海认领与分配的私海线索，交接后归接收人跟进"));
        items.add(scopeItem(SCOPE_STUDENT, "分管学员", counts.get(SCOPE_STUDENT), "学员档案上的分管人改为接收人"));
        items.add(scopeItem(SCOPE_CLASS, "授课班级", counts.get(SCOPE_CLASS), "班级授课老师改为接收人，课表与点名同步"));
        items.add(scopeItem(SCOPE_TRIAL, "试听记录", counts.get(SCOPE_TRIAL), "预约人与试听老师改为接收人，避免试听跟进断档"));
        items.add(scopeItem(SCOPE_TODO, "未完成待办", counts.get(SCOPE_TODO), "未完成待办转给接收人继续处理"));
        return items;
    }

    private Map<String, Object> scopeItem(String key, String label, Long countValue, String hint) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("key", key);
        item.put("label", label);
        item.put("count", countValue == null ? 0 : countValue);
        item.put("hint", hint);
        return item;
    }

    // ---------------------------------------------------------------- 转移

    private long transferLeads(Long orgId, SysUser from, SysUser to, LocalDateTime now,
                               List<String> externalUserIds) {
        List<Lead> leads = leadMapper.selectList(new LambdaQueryWrapper<Lead>()
                .eq(Lead::getOrgId, orgId)
                .eq(Lead::getDeleted, 0)
                .eq(Lead::getOwnerId, from.getId()));
        if (leads.isEmpty()) {
            return 0;
        }
        leadMapper.update(null, new LambdaUpdateWrapper<Lead>()
                .eq(Lead::getOrgId, orgId)
                .eq(Lead::getDeleted, 0)
                .eq(Lead::getOwnerId, from.getId())
                .set(Lead::getOwnerId, to.getId())
                .set(Lead::getUpdatedAt, now));
        for (Lead lead : leads) {
            if (lead.getExternalUserId() != null && !lead.getExternalUserId().isBlank()) {
                externalUserIds.add(lead.getExternalUserId());
            }
            LeadClaimLog log = new LeadClaimLog();
            log.setOrgId(orgId);
            log.setLeadId(lead.getId());
            log.setUserId(to.getId());
            log.setAction("HANDOVER");
            log.setRemark("离职交接：从 " + from.getName() + " 转给 " + to.getName());
            log.setCreatedAt(now);
            claimLogMapper.insert(log);
        }
        return leads.size();
    }

    private long transferStudents(Long orgId, Long fromId, Long toId, List<String> externalUserIds) {
        List<Student> students = studentMapper.selectList(new LambdaQueryWrapper<Student>()
                .eq(Student::getOrgId, orgId)
                .eq(Student::getOwnerId, fromId));
        if (students.isEmpty()) {
            return 0;
        }
        for (Student student : students) {
            if (student.getWecomExternalUserId() != null && !student.getWecomExternalUserId().isBlank()) {
                externalUserIds.add(student.getWecomExternalUserId());
            }
        }
        studentMapper.update(null, new LambdaUpdateWrapper<Student>()
                .eq(Student::getOrgId, orgId)
                .eq(Student::getOwnerId, fromId)
                .set(Student::getOwnerId, toId));
        return students.size();
    }

    private long transferClasses(Long orgId, Long fromId, Long toId) {
        long before = count(classMapper.selectCount(new LambdaQueryWrapper<EduClass>()
                .eq(EduClass::getOrgId, orgId)
                .eq(EduClass::getTeacherId, fromId)));
        if (before == 0) {
            return 0;
        }
        classMapper.update(null, new LambdaUpdateWrapper<EduClass>()
                .eq(EduClass::getOrgId, orgId)
                .eq(EduClass::getTeacherId, fromId)
                .set(EduClass::getTeacherId, toId));
        return before;
    }

    private long transferTrials(Long orgId, Long fromId, Long toId) {
        List<Trial> trials = trialMapper.selectList(new LambdaQueryWrapper<Trial>()
                .eq(Trial::getOrgId, orgId)
                .and(w -> w.eq(Trial::getCreatedBy, fromId).or().eq(Trial::getTeacherId, fromId)));
        if (trials.isEmpty()) {
            return 0;
        }
        trialMapper.update(null, new LambdaUpdateWrapper<Trial>()
                .eq(Trial::getOrgId, orgId)
                .eq(Trial::getCreatedBy, fromId)
                .set(Trial::getCreatedBy, toId));
        trialMapper.update(null, new LambdaUpdateWrapper<Trial>()
                .eq(Trial::getOrgId, orgId)
                .eq(Trial::getTeacherId, fromId)
                .set(Trial::getTeacherId, toId));
        return trials.size();
    }

    private void transferDormantTodos(Long orgId, Long fromId, Long toId) {
        todoMapper.update(null, new LambdaUpdateWrapper<SysTodo>()
                .eq(SysTodo::getOrgId, orgId)
                .eq(SysTodo::getAssigneeId, fromId)
                .eq(SysTodo::getType, "DORMANT_WAKE")
                .eq(SysTodo::getStatus, "PENDING")
                .set(SysTodo::getAssigneeId, toId));
    }

    private long transferTodos(Long orgId, Long fromId, Long toId) {        long before = count(todoMapper.selectCount(new LambdaQueryWrapper<SysTodo>()
                .eq(SysTodo::getOrgId, orgId)
                .eq(SysTodo::getAssigneeId, fromId)
                .eq(SysTodo::getStatus, "PENDING")));
        if (before == 0) {
            return 0;
        }
        todoMapper.update(null, new LambdaUpdateWrapper<SysTodo>()
                .eq(SysTodo::getOrgId, orgId)
                .eq(SysTodo::getAssigneeId, fromId)
                .eq(SysTodo::getStatus, "PENDING")
                .set(SysTodo::getAssigneeId, toId));
        return before;
    }

    // ---------------------------------------------------------------- 校验

    private SysUser requireStaff(Long orgId, Long id) {
        SysUser user = userMapper.selectById(id);
        if (user == null || !Objects.equals(user.getOrgId(), orgId)) {
            throw new BizException("员工不存在");
        }
        if ("PARENT".equals(user.getRole())) {
            throw new BizException("家长账号不参与离职交接");
        }
        return user;
    }

    private void requireNotLastBoss(Long orgId, SysUser from) {
        if (!"BOSS".equals(from.getRole()) || !"ACTIVE".equalsIgnoreCase(from.getStatus())) {
            return;
        }
        long activeBosses = count(userMapper.selectCount(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getOrgId, orgId)
                .eq(SysUser::getRole, "BOSS")
                .eq(SysUser::getStatus, "ACTIVE")));
        if (activeBosses <= 1) {
            throw new BizException("该账号是机构唯一在用校长，请先新增或启用其他校长再交接");
        }
    }

    private List<String> scopes(Object raw) {
        List<String> scopes = new ArrayList<>();
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                String value = String.valueOf(item).trim().toUpperCase();
                if (ALL_SCOPES.contains(value) && !scopes.contains(value)) {
                    scopes.add(value);
                }
            }
        }
        return scopes.isEmpty() ? new ArrayList<>(ALL_SCOPES) : scopes;
    }

    private Map<String, Object> userView(SysUser user) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", user.getId());
        view.put("name", user.getName());
        view.put("username", user.getUsername());
        view.put("role", user.getRole());
        view.put("campusId", user.getCampusId());
        view.put("status", user.getStatus());
        return view;
    }

    private long count(Long value) {
        return value == null ? 0 : value;
    }

    private String toJson(Map<String, Long> counts) {
        try {
            return objectMapper.writeValueAsString(counts);
        } catch (Exception e) {
            return "{}";
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> readCounts(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(json, Map.class);
        } catch (Exception e) {
            return Map.of();
        }
    }

    private String summaryText(Map<String, Long> counts) {
        List<String> parts = new ArrayList<>();
        if (counts.getOrDefault(SCOPE_LEAD, 0L) > 0) {
            parts.add("线索 " + counts.get(SCOPE_LEAD) + " 条");
        }
        if (counts.getOrDefault(SCOPE_STUDENT, 0L) > 0) {
            parts.add("学员 " + counts.get(SCOPE_STUDENT) + " 人");
        }
        if (counts.getOrDefault(SCOPE_CLASS, 0L) > 0) {
            parts.add("班级 " + counts.get(SCOPE_CLASS) + " 个");
        }
        if (counts.getOrDefault(SCOPE_TRIAL, 0L) > 0) {
            parts.add("试听 " + counts.get(SCOPE_TRIAL) + " 条");
        }
        if (counts.getOrDefault(SCOPE_TODO, 0L) > 0) {
            parts.add("待办 " + counts.get(SCOPE_TODO) + " 条");
        }
        return parts.isEmpty() ? "暂无需要交接的数据" : String.join("、", parts);
    }
}
