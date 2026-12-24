package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.Lead;
import com.qiming.ai.entity.LeadClaimLog;
import com.qiming.ai.entity.LeadWakeLog;
import com.qiming.ai.entity.SysTodo;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.entity.Trial;
import com.qiming.ai.mapper.LeadClaimLogMapper;
import com.qiming.ai.mapper.LeadMapper;
import com.qiming.ai.mapper.LeadWakeLogMapper;
import com.qiming.ai.mapper.SysTodoMapper;
import com.qiming.ai.mapper.SysUserMapper;
import com.qiming.ai.mapper.TrialMapper;
import com.qiming.ai.wecom.WecomService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 沉睡客户：识别（30 天未跟进且未成交 / 试听 14 天未转化，天数可在系统设置里改）
 * 与唤醒（站内待办 + 话术推荐，企微、短信触达由设置开关控制）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DormantLeadService {

    public static final String TYPE_INACTIVE = "INACTIVE";
    public static final String TYPE_TRIAL = "TRIAL";

    private final LeadMapper leadMapper;
    private final TrialMapper trialMapper;
    private final SysUserMapper userMapper;
    private final SysTodoMapper todoMapper;
    private final LeadWakeLogMapper wakeLogMapper;
    private final LeadClaimLogMapper claimLogMapper;
    private final SettingService settingService;
    private final ScopeService scopeService;
    private final TodoService todoService;
    private final WecomService wecomService;
    private final SmsService smsService;
    private final LeadTestDataFilter leadTestDataFilter;

    // ---------------------------------------------------------------- 识别

    /**
     * 扫描沉睡客户：标记沉睡、生成唤醒待办；开关打开时自动触达。
     * 唤醒过的客户从唤醒时间重新计时，不会第二天又被判定为沉睡。
     */
    public Map<String, Object> scan(Long orgId) {
        int inactiveDays = settingService.dormantInactiveDays(orgId);
        int trialDays = settingService.dormantTrialDays(orgId);
        int recycleDays = settingService.dormantRecycleDays(orgId);
        boolean wecomOn = settingService.wakeWecomEnabled(orgId);
        boolean smsOn = settingService.wakeSmsEnabled(orgId);
        LocalDate today = LocalDate.now();
        LocalDateTime now = LocalDateTime.now();

        LambdaQueryWrapper<Lead> scanQuery = new LambdaQueryWrapper<Lead>()
                .eq(Lead::getOrgId, orgId)
                .eq(Lead::getDeleted, 0)
                .isNotNull(Lead::getOwnerId)
                .notIn(Lead::getStage, List.of("SIGNED", "LOST"))
                .isNull(Lead::getStudentId);
        // 与线索池、工作台同一口径：QA / 回归 / 【闭环】等测试线索不参与沉睡识别，避免生成测试待办
        leadTestDataFilter.exclude(scanQuery);
        List<Lead> leads = leadMapper.selectList(scanQuery);

        Map<Long, Trial> trials = new LinkedHashMap<>();
        if (!leads.isEmpty()) {
            // 试听记录不限定单一状态：已完成 / 爽约 / 已成单等都要参与判定，是否算「试听未转化」由 match 统一判断
            List<Trial> trialList = trialMapper.selectList(new LambdaQueryWrapper<Trial>()
                    .eq(Trial::getOrgId, orgId)
                    .in(Trial::getLeadId, leads.stream().map(Lead::getId).toList())
                    .isNotNull(Trial::getTrialDate));
            for (Trial trial : trialList) {
                Trial exists = trials.get(trial.getLeadId());
                if (exists == null || trial.getTrialDate().isAfter(exists.getTrialDate())) {
                    trials.put(trial.getLeadId(), trial);
                }
            }
        }

        int flagged = 0;
        int recovered = 0;
        int recycled = 0;
        int todoCreated = 0;
        int wecomSent = 0;
        int smsSent = 0;

        for (Lead lead : leads) {
            Trial trial = trials.get(lead.getId());
            DormantMatch match = match(lead, trial, today, now, inactiveDays, trialDays);
            String type = match == null ? null : match.type();
            int dormantDays = match == null ? 0 : match.days();

            if (type == null) {
                if (lead.getDormantFlag() != null && lead.getDormantFlag() == 1) {
                    clearDormant(lead.getId());
                    recovered++;
                }
                continue;
            }

            // 已到回收天数直接放回公海，不再生成唤醒待办，避免刚建待办就被关掉
            if (recycleDays > 0 && dormantDays >= recycleDays) {
                recycle(lead, dormantDays, now);
                recycled++;
                continue;
            }

            boolean fresh = lead.getDormantFlag() == null || lead.getDormantFlag() == 0;
            if (fresh) {
                leadMapper.update(null, new LambdaUpdateWrapper<Lead>()
                        .eq(Lead::getId, lead.getId())
                        .set(Lead::getDormantFlag, 1)
                        .set(Lead::getDormantType, type)
                        .set(Lead::getDormantAt, now));
                flagged++;
                Lead updated = leadMapper.selectById(lead.getId());
                String script = script(updated, trial, type, dormantDays);
                todoService.upsertPending(orgId, lead.getCampusId(), "DORMANT_WAKE",
                        "沉睡客户唤醒：" + lead.getChildName() + "（" + typeName(type) + " " + dormantDays + " 天）",
                        script, "LEAD", lead.getId(), lead.getOwnerId(), now.plusDays(1));
                todoCreated++;
                // 自动触达只对第一次被识别为沉睡的客户执行，避免每天重复打扰家长
                if ((lead.getWakeCount() == null || lead.getWakeCount() == 0)) {
                    if (wecomOn && touchWecom(updated, script)) {
                        wecomSent++;
                    }
                    if (smsOn && touchSms(updated, script)) {
                        smsSent++;
                    }
                }
            } else if (!Objects.equals(type, lead.getDormantType())) {
                leadMapper.update(null, new LambdaUpdateWrapper<Lead>()
                        .eq(Lead::getId, lead.getId())
                        .set(Lead::getDormantType, type)
                        .set(Lead::getDormantAt, now));
                // 沉睡类型从「长期未跟进」纠正为「试听未转化」时，同步刷新待办标题和触达话术
                Lead updated = leadMapper.selectById(lead.getId());
                String script = script(updated, trial, type, dormantDays);
                todoService.upsertPending(orgId, lead.getCampusId(), "DORMANT_WAKE",
                        "沉睡客户唤醒：" + lead.getChildName() + "（" + typeName(type) + " " + dormantDays + " 天）",
                        script, "LEAD", lead.getId(), lead.getOwnerId(), now.plusDays(1));
                todoCreated++;
            }
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("flagged", flagged);
        result.put("recovered", recovered);
        result.put("recycled", recycled);
        result.put("todoCreated", todoCreated);
        result.put("wecomSent", wecomSent);
        result.put("smsSent", smsSent);
        result.put("inactiveDays", inactiveDays);
        result.put("trialDays", trialDays);
        result.put("recycleDays", recycleDays);
        result.put("scanned", leads.size());
        if (flagged + recovered + recycled > 0) {
            log.info("dormant scan org={} flagged={} recovered={} recycled={} todo={} wecom={} sms={}",
                    orgId, flagged, recovered, recycled, todoCreated, wecomSent, smsSent);
        }
        return result;
    }

    /**
     * 按当前规则判定单个客户是否沉睡；命中返回类型与沉睡天数，未命中返回 null。
     * 扫描与影响面预览共用这套判定，避免预览结果和实际执行对不上。
     */
    private DormantMatch match(Lead lead, Trial trial, LocalDate today, LocalDateTime now,
                               int inactiveDays, int trialDays) {
        if (trial != null && trial.getTrialDate() != null && trialFinished(lead, trial)) {
            // 唤醒后从唤醒时间重新计时，避免试听客户一唤醒就又被判定沉睡
            LocalDate trialBase = trial.getTrialDate();
            if (lead.getWakeAt() != null && lead.getWakeAt().toLocalDate().isAfter(trialBase)) {
                trialBase = lead.getWakeAt().toLocalDate();
            }
            if (!trialBase.isAfter(today.minusDays(trialDays))) {
                return new DormantMatch(TYPE_TRIAL,
                        (int) ChronoUnit.DAYS.between(trial.getTrialDate(), today));
            }
        }
        LocalDateTime base = baseTime(lead);
        if (base != null && base.isBefore(now.minusDays(inactiveDays))) {
            return new DormantMatch(TYPE_INACTIVE,
                    (int) ChronoUnit.DAYS.between(base.toLocalDate(), today));
        }
        return null;
    }

    /**
     * 是否属于「试听后未转化」：已完成（DONE）、爽约（NO_SHOW），或线索阶段已推进到试听完成（TRIAL）；
     * 已转化（CONVERTED）、取消（CANCELED）以及尚未到试听时间的预约（BOOKED）不算。
     */
    private boolean trialFinished(Lead lead, Trial trial) {
        if (trial == null || trial.getTrialDate() == null) {
            return false;
        }
        String status = trial.getStatus() == null ? "" : trial.getStatus().trim().toUpperCase();
        if ("DONE".equals(status) || "NO_SHOW".equals(status)) {
            return true;
        }
        if ("CONVERTED".equals(status) || "CANCELED".equals(status)) {
            return false;
        }
        return "TRIAL".equalsIgnoreCase(lead.getStage());
    }

    private record DormantMatch(String type, int days) {
    }

    private LocalDateTime baseTime(Lead lead) {
        LocalDateTime base = lead.getLastFollowAt();
        if (base == null) {
            base = lead.getClaimedAt();
        }
        if (base == null) {
            base = lead.getCreatedAt();
        }
        if (lead.getWakeAt() != null && (base == null || lead.getWakeAt().isAfter(base))) {
            base = lead.getWakeAt();
        }
        return base;
    }

    private void clearDormant(Long leadId) {
        leadMapper.update(null, new LambdaUpdateWrapper<Lead>()
                .eq(Lead::getId, leadId)
                .set(Lead::getDormantFlag, 0)
                .set(Lead::getDormantType, null)
                .set(Lead::getDormantAt, null));
        // 客户已恢复跟进，残留的唤醒待办一起关掉
        todoMapper.update(null, new LambdaUpdateWrapper<SysTodo>()
                .eq(SysTodo::getRefType, "LEAD")
                .eq(SysTodo::getRefId, leadId)
                .eq(SysTodo::getType, "DORMANT_WAKE")
                .eq(SysTodo::getStatus, "PENDING")
                .set(SysTodo::getStatus, "DONE")
                .set(SysTodo::getDoneAt, LocalDateTime.now()));
    }

    private void recycle(Lead lead, int dormantDays, LocalDateTime now) {
        leadMapper.update(null, new LambdaUpdateWrapper<Lead>()
                .eq(Lead::getId, lead.getId())
                .set(Lead::getOwnerId, null)
                .set(Lead::getClaimedAt, null)
                .set(Lead::getDormantFlag, 0)
                .set(Lead::getDormantType, null)
                .set(Lead::getDormantAt, null)
                .set(Lead::getUpdatedAt, now));
        LeadClaimLog log = new LeadClaimLog();
        log.setOrgId(lead.getOrgId());
        log.setLeadId(lead.getId());
        log.setUserId(lead.getOwnerId());
        log.setAction("RECYCLE");
        log.setRemark("沉睡 " + dormantDays + " 天未跟进，自动回收到公海");
        log.setCreatedAt(now);
        claimLogMapper.insert(log);
        todoMapper.update(null, new LambdaUpdateWrapper<SysTodo>()
                .eq(SysTodo::getRefType, "LEAD")
                .eq(SysTodo::getRefId, lead.getId())
                .eq(SysTodo::getType, "DORMANT_WAKE")
                .eq(SysTodo::getStatus, "PENDING")
                .set(SysTodo::getStatus, "DONE")
                .set(SysTodo::getDoneAt, now)
                .set(SysTodo::getDoneBy, 0L));
        writeLog(lead, "RECYCLE", null, "沉睡 " + dormantDays + " 天，自动回收公海");
    }

    // ---------------------------------------------------------------- 列表

    public Map<String, Object> list(String type, Long ownerId, String keyword, Integer page, Integer size) {
        scopeService.requireNotTeacher();
        Long orgId = UserContext.orgId();
        LambdaQueryWrapper<Lead> query = new LambdaQueryWrapper<Lead>()
                .eq(Lead::getOrgId, orgId)
                .eq(Lead::getDeleted, 0)
                .eq(Lead::getDormantFlag, 1);
        Long campus = scopeService.campusFilter();
        if (campus != null) {
            query.eq(Lead::getCampusId, campus);
        }
        if (scopeService.isSales()) {
            query.eq(Lead::getOwnerId, UserContext.userId());
        } else if (ownerId != null) {
            query.eq(Lead::getOwnerId, ownerId);
        }
        String normalized = type == null ? "ALL" : type.trim().toUpperCase();
        if (TYPE_INACTIVE.equals(normalized) || TYPE_TRIAL.equals(normalized)) {
            query.eq(Lead::getDormantType, normalized);
        }
        leadTestDataFilter.exclude(query);
        if (keyword != null && !keyword.isBlank()) {
            query.and(w -> w.like(Lead::getChildName, keyword)
                    .or().like(Lead::getParentName, keyword)
                    .or().like(Lead::getPhone, keyword)
                    .or().like(Lead::getPhoneHistory, keyword));
        }
        int pageNo = page == null || page < 1 ? 1 : page;
        int pageSize = size == null ? 20 : Math.min(Math.max(size, 1), 100);
        // 先统计再排序：COUNT 查询带上 ORDER BY 会被 H2 判定为非法分组
        Long total = leadMapper.selectCount(query);
        query.orderByDesc(Lead::getDormantAt).orderByDesc(Lead::getId);
        List<Lead> leads = leadMapper.selectList(query
                .last("limit " + pageSize + " offset " + ((long) (pageNo - 1) * pageSize)));

        Map<Long, SysUser> users = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getOrgId, orgId)).stream()
                .collect(Collectors.toMap(SysUser::getId, Function.identity(), (a, b) -> a));
        Map<Long, Trial> trials = latestTrials(orgId, leads.stream().map(Lead::getId).toList());

        List<Map<String, Object>> items = new ArrayList<>();
        for (Lead lead : leads) {
            Trial trial = trials.get(lead.getId());
            int days = dormantDays(lead, trial);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", lead.getId());
            row.put("childName", lead.getChildName());
            row.put("parentName", lead.getParentName());
            row.put("phone", lead.getPhone());
            row.put("source", lead.getSource());
            row.put("stage", lead.getStage());
            row.put("intentLevel", lead.getIntentLevel());
            row.put("intentScore", lead.getIntentScore());
            row.put("ownerId", lead.getOwnerId());
            SysUser owner = users.get(lead.getOwnerId());
            row.put("ownerName", owner == null ? "" : owner.getName());
            row.put("campusId", lead.getCampusId());
            row.put("nextFollowDate", lead.getNextFollowDate());
            row.put("lastFollowAt", lead.getLastFollowAt());
            row.put("createdAt", lead.getCreatedAt());
            row.put("dormantType", lead.getDormantType());
            row.put("dormantTypeName", typeName(lead.getDormantType()));
            row.put("dormantDays", days);
            row.put("dormantAt", lead.getDormantAt());
            row.put("wakeCount", lead.getWakeCount() == null ? 0 : lead.getWakeCount());
            row.put("wakeAt", lead.getWakeAt());
            row.put("wakeChannel", lead.getWakeChannel());
            row.put("externalUserId", lead.getExternalUserId());
            if (trial != null) {
                row.put("trialDate", trial.getTrialDate());
                row.put("trialCourse", trial.getCourseName());
                row.put("trialStatus", trial.getStatus());
            }
            row.put("script", script(lead, trial, lead.getDormantType(), days));
            items.add(row);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("items", items);
        result.put("total", total == null ? 0 : total);
        result.put("page", pageNo);
        result.put("size", pageSize);
        result.put("inactiveDays", settingService.dormantInactiveDays(orgId));
        result.put("trialDays", settingService.dormantTrialDays(orgId));
        result.put("recycleDays", settingService.dormantRecycleDays(orgId));
        result.put("wakeWecomEnabled", settingService.wakeWecomEnabled(orgId));
        result.put("wakeSmsEnabled", settingService.wakeSmsEnabled(orgId));
        return result;
    }

    public Map<String, Object> stats() {
        scopeService.requireNotTeacher();
        Long orgId = UserContext.orgId();
        Long campus = scopeService.campusFilter();
        long total = count(dormantQuery(orgId, campus, null));
        long inactive = count(dormantQuery(orgId, campus, TYPE_INACTIVE));
        long trial = count(dormantQuery(orgId, campus, TYPE_TRIAL));

        LocalDateTime monthStart = LocalDate.now().withDayOfMonth(1).atStartOfDay();
        List<LeadWakeLog> woken = wakeLogMapper.selectList(new LambdaQueryWrapper<LeadWakeLog>()
                .eq(LeadWakeLog::getOrgId, orgId)
                .ge(LeadWakeLog::getCreatedAt, monthStart)
                .ne(LeadWakeLog::getChannel, "DISMISS"));
        long wokenLeads = 0;
        List<Long> wokenLeadIds = woken.stream().map(LeadWakeLog::getLeadId).filter(Objects::nonNull).distinct().toList();
        if (!wokenLeadIds.isEmpty()) {
            LambdaQueryWrapper<Lead> wokenQuery = new LambdaQueryWrapper<Lead>()
                    .eq(Lead::getOrgId, orgId)
                    .in(Lead::getId, wokenLeadIds)
                    .eq(campus != null, Lead::getCampusId, campus);
            if (scopeService.isSales()) {
                wokenQuery.eq(Lead::getOwnerId, UserContext.userId());
            }
            wokenLeads = count(wokenQuery);
        }
        Long pendingTodos = todoMapper.selectCount(new LambdaQueryWrapper<SysTodo>()
                .eq(SysTodo::getOrgId, orgId)
                .eq(SysTodo::getType, "DORMANT_WAKE")
                .eq(SysTodo::getStatus, "PENDING")
                .eq(campus != null, SysTodo::getCampusId, campus)
                .eq(scopeService.isSales(), SysTodo::getAssigneeId, UserContext.userId()));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("total", total);
        result.put("inactive", inactive);
        result.put("trial", trial);
        result.put("wokenThisMonth", wokenLeads);
        result.put("pendingTodos", pendingTodos == null ? 0 : pendingTodos);
        result.put("inactiveDays", settingService.dormantInactiveDays(orgId));
        result.put("trialDays", settingService.dormantTrialDays(orgId));
        result.put("recycleDays", settingService.dormantRecycleDays(orgId));
        result.put("wakeWecomEnabled", settingService.wakeWecomEnabled(orgId));
        result.put("wakeSmsEnabled", settingService.wakeSmsEnabled(orgId));
        return result;
    }

    /**
     * 影响面预览：按当前规则试算命中人数与名单前 20 条，只读不改任何数据。
     * 只统计「有负责人、未成交、未转学员」的线索，和扫描口径保持一致。
     */
    public Map<String, Object> preview() {
        scopeService.requireNotTeacher();
        Long orgId = UserContext.orgId();
        Long campus = scopeService.campusFilter();
        int inactiveDays = settingService.dormantInactiveDays(orgId);
        int trialDays = settingService.dormantTrialDays(orgId);
        int recycleDays = settingService.dormantRecycleDays(orgId);
        boolean wecomOn = settingService.wakeWecomEnabled(orgId);
        boolean smsOn = settingService.wakeSmsEnabled(orgId);
        LocalDate today = LocalDate.now();
        LocalDateTime now = LocalDateTime.now();

        LambdaQueryWrapper<Lead> previewQuery = new LambdaQueryWrapper<Lead>()
                .eq(Lead::getOrgId, orgId)
                .eq(Lead::getDeleted, 0)
                .isNotNull(Lead::getOwnerId)
                .notIn(Lead::getStage, List.of("SIGNED", "LOST"))
                .isNull(Lead::getStudentId)
                .eq(campus != null, Lead::getCampusId, campus)
                .eq(scopeService.isSales(), Lead::getOwnerId, UserContext.userId());
        leadTestDataFilter.exclude(previewQuery);
        List<Lead> leads = leadMapper.selectList(previewQuery);

        Map<Long, Trial> trials = new LinkedHashMap<>();
        if (!leads.isEmpty()) {
            // 试听记录不限定单一状态：已完成 / 爽约 / 已成单等都要参与判定，是否算「试听未转化」由 match 统一判断
            List<Trial> trialList = trialMapper.selectList(new LambdaQueryWrapper<Trial>()
                    .eq(Trial::getOrgId, orgId)
                    .in(Trial::getLeadId, leads.stream().map(Lead::getId).toList())
                    .isNotNull(Trial::getTrialDate));
            for (Trial trial : trialList) {
                Trial exists = trials.get(trial.getLeadId());
                if (exists == null || trial.getTrialDate().isAfter(exists.getTrialDate())) {
                    trials.put(trial.getLeadId(), trial);
                }
            }
        }

        Map<Long, SysUser> users = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getOrgId, orgId)).stream()
                .collect(Collectors.toMap(SysUser::getId, Function.identity(), (a, b) -> a));

        int total = 0;
        int toFlag = 0;
        int already = 0;
        int toRecycle = 0;
        List<Map<String, Object>> rows = new ArrayList<>();
        for (Lead lead : leads) {
            DormantMatch match = match(lead, trials.get(lead.getId()), today, now, inactiveDays, trialDays);
            if (match == null) {
                continue;
            }
            total++;
            boolean dormant = lead.getDormantFlag() != null && lead.getDormantFlag() == 1;
            boolean recycle = recycleDays > 0 && match.days() >= recycleDays;
            if (recycle) {
                toRecycle++;
            } else if (dormant) {
                already++;
            } else {
                toFlag++;
            }
            SysUser owner = users.get(lead.getOwnerId());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", lead.getId());
            row.put("childName", lead.getChildName());
            row.put("parentName", lead.getParentName());
            row.put("phone", lead.getPhone());
            row.put("ownerName", owner == null ? "" : owner.getName());
            row.put("dormantType", match.type());
            row.put("dormantTypeName", typeName(match.type()));
            row.put("dormantDays", match.days());
            row.put("action", recycle ? "回收公海" : dormant ? "已沉睡" : "标记沉睡");
            rows.add(row);
        }
        rows.sort(Comparator.comparingInt(row -> -((Integer) row.get("dormantDays"))));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("total", total);
        result.put("toFlag", toFlag);
        result.put("alreadyDormant", already);
        result.put("toRecycle", toRecycle);
        result.put("inactiveDays", inactiveDays);
        result.put("trialDays", trialDays);
        result.put("recycleDays", recycleDays);
        result.put("wakeWecomEnabled", wecomOn);
        result.put("wakeSmsEnabled", smsOn);
        result.put("autoTouch", wecomOn || smsOn);
        result.put("items", rows.stream().limit(20).toList());
        return result;
    }

    private LambdaQueryWrapper<Lead> dormantQuery(Long orgId, Long campus, String type) {
        LambdaQueryWrapper<Lead> query = new LambdaQueryWrapper<Lead>()
                .eq(Lead::getOrgId, orgId)
                .eq(Lead::getDeleted, 0)
                .eq(Lead::getDormantFlag, 1)
                .eq(campus != null, Lead::getCampusId, campus)
                .eq(type != null, Lead::getDormantType, type);
        if (scopeService.isSales()) {
            query.eq(Lead::getOwnerId, UserContext.userId());
        }
        leadTestDataFilter.exclude(query);
        return query;
    }

    private long count(LambdaQueryWrapper<Lead> query) {
        Long value = leadMapper.selectCount(query);
        return value == null ? 0 : value;
    }

    // ---------------------------------------------------------------- 唤醒

    /**
     * 唤醒：生成/刷新站内待办与话术，按选择的渠道触达客户并留痕。
     * 唤醒后重新计时，沉睡标记先清掉，后续仍不跟进会在下个周期重新进入沉睡。
     */
    public Map<String, Object> wake(Long leadId, Map<String, Object> body) {
        scopeService.requireNotTeacher();
        Lead lead = requireLead(leadId);
        if (scopeService.isSales() && !Objects.equals(lead.getOwnerId(), UserContext.userId())) {
            throw new BizException(403, "只能唤醒自己负责的客户");
        }
        List<String> channels = channels(body);
        Trial trial = latestTrials(lead.getOrgId(), List.of(lead.getId())).get(lead.getId());
        int days = dormantDays(lead, trial);
        String script = script(lead, trial, lead.getDormantType(), days);
        LocalDateTime now = LocalDateTime.now();

        Map<String, Object> results = new LinkedHashMap<>();
        if (channels.contains("TODO")) {
            SysTodo todo = todoService.upsertPending(lead.getOrgId(), lead.getCampusId(), "DORMANT_WAKE",
                    "沉睡客户唤醒：" + lead.getChildName() + "（" + typeName(lead.getDormantType()) + " " + days + " 天）",
                    script, "LEAD", lead.getId(), lead.getOwnerId(), now.plusDays(1));
            results.put("todoId", todo.getId());
            results.put("todo", "已生成跟进待办");
            writeLog(lead, "TODO", script, "已生成站内待办 #" + todo.getId());
        }
        if (channels.contains("WECOM")) {
            boolean ok = touchWecom(lead, script);
            results.put("wecom", ok ? "企微消息已发送" : "未发送：客户没有绑定企微或企微未配置");
        }
        if (channels.contains("SMS")) {
            boolean ok = touchSms(lead, script);
            results.put("sms", ok ? "短信已提交" : "未发送：手机号无效或短信未配置");
        }

        List<String> sentChannels = new ArrayList<>();
        if (results.get("todoId") != null) {
            sentChannels.add("待办");
        }
        if (String.valueOf(results.getOrDefault("wecom", "")).startsWith("企微")) {
            sentChannels.add("企微");
        }
        if (String.valueOf(results.getOrDefault("sms", "")).startsWith("短信")) {
            sentChannels.add("短信");
        }

        leadMapper.update(null, new LambdaUpdateWrapper<Lead>()
                .eq(Lead::getId, lead.getId())
                .set(Lead::getDormantFlag, 0)
                .set(Lead::getDormantType, null)
                .set(Lead::getDormantAt, null)
                .set(Lead::getWakeAt, now)
                .set(Lead::getWakeCount, (lead.getWakeCount() == null ? 0 : lead.getWakeCount()) + 1)
                .set(Lead::getWakeChannel, sentChannels.isEmpty() ? null : String.join(",", sentChannels)));

        results.put("script", script);
        results.put("channels", sentChannels);
        results.put("wakeCount", (lead.getWakeCount() == null ? 0 : lead.getWakeCount()) + 1);
        return results;
    }

    /**
     * 忽略 / 稍后再说：本轮不再提醒，N 天后仍未跟进会重新进入沉睡
     */
    public Map<String, Object> dismiss(Long leadId) {
        scopeService.requireNotTeacher();
        Lead lead = requireLead(leadId);
        if (scopeService.isSales() && !Objects.equals(lead.getOwnerId(), UserContext.userId())) {
            throw new BizException(403, "只能处理自己负责的客户");
        }
        LocalDateTime now = LocalDateTime.now();
        clearDormant(lead.getId());
        leadMapper.update(null, new LambdaUpdateWrapper<Lead>()
                .eq(Lead::getId, lead.getId())
                .set(Lead::getWakeAt, now));
        todoMapper.update(null, new LambdaUpdateWrapper<SysTodo>()
                .eq(SysTodo::getRefType, "LEAD")
                .eq(SysTodo::getRefId, lead.getId())
                .eq(SysTodo::getType, "DORMANT_WAKE")
                .eq(SysTodo::getStatus, "PENDING")
                .set(SysTodo::getStatus, "DONE")
                .set(SysTodo::getDoneAt, now)
                .set(SysTodo::getDoneBy, UserContext.userId()));
        writeLog(lead, "DISMISS", null, "本轮忽略，重新计时");
        return Map.of("ignored", true);
    }

    /**
     * 有实际跟进（通话、签约）或待办完成时，立即退出沉睡并关闭唤醒待办，
     * 不用等第二天扫描，避免客户已经跟进过还挂着沉睡标记。
     */
    public void clearOnFollow(Lead lead) {
        if (lead == null || lead.getId() == null) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        leadMapper.update(null, new LambdaUpdateWrapper<Lead>()
                .eq(Lead::getId, lead.getId())
                .set(Lead::getDormantFlag, 0)
                .set(Lead::getDormantType, null)
                .set(Lead::getDormantAt, null)
                .set(Lead::getWakeAt, now));
        todoMapper.update(null, new LambdaUpdateWrapper<SysTodo>()
                .eq(SysTodo::getRefType, "LEAD")
                .eq(SysTodo::getRefId, lead.getId())
                .eq(SysTodo::getType, "DORMANT_WAKE")
                .eq(SysTodo::getStatus, "PENDING")
                .set(SysTodo::getStatus, "DONE")
                .set(SysTodo::getDoneAt, now)
                .set(SysTodo::getDoneBy, operatorId()));
    }

    /**
     * 线索改派后，唤醒待办要同步给新负责人，否则旧负责人会收到不属于他的待办
     */
    public void transferWakeTodo(Long leadId, Long ownerId) {
        if (leadId == null || ownerId == null) {
            return;
        }
        todoMapper.update(null, new LambdaUpdateWrapper<SysTodo>()
                .eq(SysTodo::getRefType, "LEAD")
                .eq(SysTodo::getRefId, leadId)
                .eq(SysTodo::getType, "DORMANT_WAKE")
                .eq(SysTodo::getStatus, "PENDING")
                .set(SysTodo::getAssigneeId, ownerId));
    }

    private List<String> channels(Map<String, Object> body) {
        List<String> channels = new ArrayList<>();
        if (body != null && body.get("channels") instanceof List<?> list) {
            for (Object item : list) {
                String value = String.valueOf(item).trim().toUpperCase();
                if (List.of("TODO", "WECOM", "SMS").contains(value) && !channels.contains(value)) {
                    channels.add(value);
                }
            }
        }
        if (channels.isEmpty()) {
            channels.add("TODO");
        }
        return channels;
    }

    private boolean touchWecom(Lead lead, String script) {
        if (lead.getExternalUserId() == null || lead.getExternalUserId().isBlank()) {
            return false;
        }
        try {
            String text = wecomText(lead, script);
            wecomService.send(lead.getOrgId(), lead.getExternalUserId(), text, null);
            writeLog(lead, "WECOM", text, "发送成功");
            return true;
        } catch (Exception e) {
            writeLog(lead, "WECOM", null, "发送失败：" + e.getMessage());
            log.warn("dormant wecom wake failed lead={}: {}", lead.getId(), e.getMessage());
            return false;
        }
    }

    private boolean touchSms(Lead lead, String script) {
        if (lead.getPhone() == null || !lead.getPhone().matches("^1\\d{10}$")) {
            return false;
        }
        try {
            boolean sent = smsService.sendText(lead.getOrgId(), null, lead.getPhone(),
                    "启明教育 课程提醒", smsText(lead));
            writeLog(lead, "SMS", smsText(lead), sent ? "发送成功" : "未发送（短信未启用或配置不全）");
            return sent;
        } catch (Exception e) {
            writeLog(lead, "SMS", null, "发送失败：" + e.getMessage());
            return false;
        }
    }

    private String wecomText(Lead lead, String script) {
        String name = lead.getParentName() == null || lead.getParentName().isBlank()
                ? lead.getChildName() + "家长" : lead.getParentName();
        return name + "您好，我是启明教育的课程顾问。最近一直在整理孩子的学习情况，"
                + "想跟您同步一下近期适合" + (lead.getChildName() == null ? "孩子" : lead.getChildName())
                + "的课程安排，您看这两天方便聊几分钟吗？";
    }

    private String smsText(Lead lead) {
        return "【启明教育】" + (lead.getChildName() == null ? "孩子" : lead.getChildName())
                + "家长您好，本周有一节适合孩子的体验课，回复 1 我帮您预留名额，或直接回电咨询。";
    }

    // ---------------------------------------------------------------- 话术

    private String script(Lead lead, Trial trial, String type, int days) {
        String child = lead.getChildName() == null || lead.getChildName().isBlank() ? "孩子" : lead.getChildName();
        String parent = lead.getParentName() == null || lead.getParentName().isBlank() ? child + "家长" : lead.getParentName();
        String stage = stageName(lead.getStage());
        StringBuilder text = new StringBuilder();
        text.append("【沉睡客户唤醒】").append(child).append("（").append(parent).append("）");
        if (TYPE_TRIAL.equals(type)) {
            text.append(" 试听后 ").append(days).append(" 天还没报名");
            if (trial != null && trial.getCourseName() != null) {
                text.append("，试听课程：").append(trial.getCourseName());
            }
        } else {
            text.append(" 已 ").append(days).append(" 天未跟进");
        }
        text.append("，当前阶段：").append(stage).append("。\n");
        if (TYPE_TRIAL.equals(type)) {
            text.append("建议话术：\n")
                    .append("1. ").append(parent).append("您好，我是启明教育的老师，上次").append(child)
                    .append("试听课后我一直留意孩子的表现，整体适应得不错。\n")
                    .append("2. 这两周我们按孩子的水平排了新班，想跟您确认下时间，看哪个班更合适？\n")
                    .append("3. 如果近期忙，我先发您一份试听反馈和班级安排，您有空再看。");
        } else {
            int score = lead.getIntentScore() == null ? 0 : lead.getIntentScore();
            text.append("建议话术：\n")
                    .append("1. ").append(parent).append("您好，我是启明教育的课程顾问，之前跟您聊过")
                    .append(child).append("的学习规划，最近孩子进度怎么样？\n");
            if (score >= 60) {
                text.append("2. 这周新开了一个和孩子水平匹配的班，名额不多，我先帮孩子留一个试听位？\n")
                        .append("3. 您更方便工作日晚上还是周末？我按您的时间安排。");
            } else if (score >= 30) {
                text.append("2. 我们本周有一场学习规划活动，可以带孩子来做一次能力测评，我先帮您约上？\n")
                        .append("3. 如果这周不方便，我下周一再跟您确认。");
            } else {
                text.append("2. 最近机构整理了分龄学习资料，我先发您一份，孩子用得上。\n")
                        .append("3. 后面有合适的班型我再第一时间告诉您，不打扰您。");
            }
        }
        return text.toString();
    }

    private String stageName(String stage) {
        return switch (stage == null ? "" : stage) {
            case "NEW" -> "新线索";
            case "CONTACTED" -> "已联系";
            case "BOOKED" -> "已约试听";
            case "ARRIVED" -> "已到店";
            case "TRIAL" -> "试听完成";
            case "SIGNED" -> "已报名";
            case "LOST" -> "已流失";
            default -> stage == null ? "未知" : stage;
        };
    }

    public static String typeName(String type) {
        if (TYPE_TRIAL.equals(type)) {
            return "试听未转化";
        }
        if (TYPE_INACTIVE.equals(type)) {
            return "长期未跟进";
        }
        return "沉睡";
    }

    private int dormantDays(Lead lead, Trial trial) {
        if (TYPE_TRIAL.equals(lead.getDormantType()) && trial != null && trial.getTrialDate() != null) {
            return (int) Math.max(0, ChronoUnit.DAYS.between(trial.getTrialDate(), LocalDate.now()));
        }
        LocalDateTime base = baseTime(lead);
        if (base == null) {
            return 0;
        }
        return (int) Math.max(0, ChronoUnit.DAYS.between(base.toLocalDate(), LocalDate.now()));
    }

    private Map<Long, Trial> latestTrials(Long orgId, List<Long> leadIds) {
        if (leadIds == null || leadIds.isEmpty()) {
            return Map.of();
        }
        List<Trial> trials = trialMapper.selectList(new LambdaQueryWrapper<Trial>()
                .eq(Trial::getOrgId, orgId)
                .in(Trial::getLeadId, leadIds)
                .isNotNull(Trial::getTrialDate));
        return trials.stream()
                .sorted(Comparator.comparing(Trial::getTrialDate))
                .collect(Collectors.toMap(Trial::getLeadId, Function.identity(), (a, b) -> b));
    }

    private Lead requireLead(Long id) {
        Lead lead = leadMapper.selectById(id);
        if (lead == null || !Objects.equals(lead.getOrgId(), UserContext.orgId())
                || (lead.getDeleted() != null && lead.getDeleted() == 1)) {
            throw new BizException("线索不存在");
        }
        return lead;
    }

    private void writeLog(Lead lead, String channel, String content, String result) {
        try {
            LeadWakeLog record = new LeadWakeLog();
            record.setOrgId(lead.getOrgId());
            record.setLeadId(lead.getId());
            record.setUserId(operatorId());
            record.setChannel(channel);
            record.setContent(content == null ? null : content.substring(0, Math.min(content.length(), 990)));
            record.setResult(result == null ? null : result.substring(0, Math.min(result.length(), 490)));
            record.setCreatedAt(LocalDateTime.now());
            wakeLogMapper.insert(record);
        } catch (Exception e) {
            log.debug("write wake log failed: {}", e.getMessage());
        }
    }

    /**
     * 定时任务里没有登录上下文，留痕不记操作人
     */
    private Long operatorId() {
        try {
            return UserContext.userId();
        } catch (Exception e) {
            return null;
        }
    }
}
