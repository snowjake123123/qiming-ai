package com.qiming.ai.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qiming.ai.ai.AiService;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.PageResult;
import com.qiming.ai.common.RequireAction;
import com.qiming.ai.service.ActionPermissionService;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.CallLog;
import com.qiming.ai.entity.EduClass;
import com.qiming.ai.entity.EduOrder;
import com.qiming.ai.entity.Lead;
import com.qiming.ai.entity.LeadClaimLog;
import com.qiming.ai.entity.LeadIntentLog;
import com.qiming.ai.entity.Student;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.entity.WecomCustomerContact;
import com.qiming.ai.mapper.CallLogMapper;
import com.qiming.ai.mapper.EduClassMapper;
import com.qiming.ai.mapper.LeadClaimLogMapper;
import com.qiming.ai.mapper.LeadIntentLogMapper;
import com.qiming.ai.mapper.LeadMapper;
import com.qiming.ai.mapper.StudentMapper;
import com.qiming.ai.mapper.SysUserMapper;
import com.qiming.ai.mapper.WecomCustomerContactMapper;
import com.qiming.ai.service.CampusService;
import com.qiming.ai.service.DormantLeadService;
import com.qiming.ai.service.EnrollmentService;
import com.qiming.ai.service.LeadFollowupService;
import com.qiming.ai.service.LeadPhoneHistoryService;
import com.qiming.ai.service.LeadTestDataFilter;
import com.qiming.ai.service.ParentAccountService;
import com.qiming.ai.service.ReferralService;
import com.qiming.ai.service.SettingService;
import com.qiming.ai.wecom.WecomReadService;
import lombok.RequiredArgsConstructor;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class LeadController {

    private final LeadMapper leadMapper;
    private final CallLogMapper callLogMapper;
    private final SysUserMapper userMapper;
    private final StudentMapper studentMapper;
    private final EduClassMapper classMapper;
    private final ScopeService scopeService;
    private final ActionPermissionService actionPermissionService;
    private final AiService aiService;
    private final LeadIntentLogMapper intentLogMapper;
    private final LeadClaimLogMapper claimLogMapper;
    private final SettingService settingService;
    private final EnrollmentService enrollmentService;
    private final ParentAccountService parentAccountService;
    private final CampusService campusService;
    private final ReferralService referralService;
    private final DormantLeadService dormantLeadService;
    private final LeadFollowupService followupService;
    private final LeadPhoneHistoryService phoneHistoryService;
    private final LeadTestDataFilter leadTestDataFilter;
    private final WecomReadService readService;
    private final WecomCustomerContactMapper wecomCustomerContactMapper;
    private final ObjectMapper objectMapper;

    private static final Pattern PHONE_PATTERN = Pattern.compile("^1\\d{10}$");

    public record CallRequest(String result, LocalDate nextFollow, String remark) {
    }

    @GetMapping("/leads")
    public Result<PageResult<Map<String, Object>>> list(@RequestParam(required = false) String stage,
                                                        @RequestParam(required = false) String pool,
                                                        @RequestParam(required = false) String priority,
                                                        @RequestParam(required = false) String keyword,
                                                        @RequestParam(defaultValue = "1") long page,
                                                        @RequestParam(defaultValue = "20") long size) {
        scopeService.requireNotTeacher();
        if (page < 1) {
            throw new BizException(400, "页码从 1 开始");
        }
        if (size < 1 || size > 100) {
            throw new BizException(400, "每页数量需在 1~100 之间");
        }
        // 关键词用于孩子姓名 / 家长称呼 / 手机号三列 like 匹配，超长既拖慢查询也没有业务意义
        if (keyword != null && keyword.trim().length() > 50) {
            throw new BizException(400, "搜索关键词最多 50 个字");
        }
        LambdaQueryWrapper<Lead> query = new LambdaQueryWrapper<Lead>()
                .eq(Lead::getOrgId, UserContext.orgId())
                .eq(Lead::getDeleted, 0);
        Long campus = scopeService.campusFilter();
        if (campus != null) {
            query.eq(Lead::getCampusId, campus);
        }
        // 正式环境过滤自动化测试线索，避免污染公海与跟进数字
        leadTestDataFilter.exclude(query);
        // 公海 / 我的 / 全部：公海是所有销售都能看到的公共池，认领后才进入私海
        String scope = pool == null ? "ALL" : pool.trim().toUpperCase();
        Long me = UserContext.userId();
        if ("PUBLIC".equals(scope)) {
            query.isNull(Lead::getOwnerId);
        } else if ("MINE".equals(scope)) {
            query.eq(Lead::getOwnerId, me);
        } else if (scopeService.isSales()) {
            query.and(w -> w.isNull(Lead::getOwnerId).or().eq(Lead::getOwnerId, me));
        }
        if (stage != null && !stage.isBlank() && !"ALL".equals(stage)) {
            query.eq(Lead::getStage, stage);
        }
        String pri = priority == null ? "" : priority.trim().toUpperCase();
        LocalDate today = LocalDate.now();
        // 个人待办（逾期 / 今日 / 待首响）只算自己负责的线索；公海不计入个人逾期，
        // 否则首页 1 条逾期、列表 6 条，顾问无法判断自己到底欠多少件事
        if ("URGENT".equals(pri)) {
            // 逾期：已过计划跟进日期且任务未完成；全新未联系线索归入「待首响」，避免重复计数
            query.lt(Lead::getNextFollowDate, today)
                    .notIn(Lead::getStage, List.of("SIGNED", "LOST"))
                    .and(w -> w.ne(Lead::getStage, "NEW").or().isNotNull(Lead::getLastFollowAt));
            if (scopeService.isSales()) {
                query.eq(Lead::getOwnerId, me);
            }
        } else if ("TODAY".equals(pri)) {
            query.eq(Lead::getNextFollowDate, today)
                    .notIn(Lead::getStage, List.of("SIGNED", "LOST"))
                    .and(w -> w.ne(Lead::getStage, "NEW").or().isNotNull(Lead::getLastFollowAt));
            if (scopeService.isSales()) {
                query.eq(Lead::getOwnerId, me);
            }
        } else if ("FIRST_RESPONSE".equals(pri)) {
            // 待首响：新线索还没完成第一次有效联系，不依赖是否填了下一次跟进日期
            query.eq(Lead::getStage, "NEW").isNull(Lead::getLastFollowAt);
            if (scopeService.isSales()) {
                query.eq(Lead::getOwnerId, me);
            }
        } else if ("PUBLIC_OPEN".equals(pri)) {
            // 公海可认领：无负责人且未终结，页签数字与角标同源
            query.isNull(Lead::getOwnerId)
                    .notIn(Lead::getStage, List.of("SIGNED", "LOST"));
        } else if ("PUBLIC_STALE".equals(pri)) {
            query.isNull(Lead::getOwnerId)
                    .notIn(Lead::getStage, List.of("SIGNED", "LOST"))
                    .lt(Lead::getCreatedAt, today.minusDays(LeadFollowupService.PUBLIC_STALE_DAYS - 1L).atStartOfDay());
        } else if ("NEW".equals(pri)) {
            query.eq(Lead::getStage, "NEW");
        }
        if (keyword != null && !keyword.isBlank()) {
            query.and(w -> w.like(Lead::getChildName, keyword)
                    .or().like(Lead::getParentName, keyword)
                    .or().like(Lead::getPhone, keyword)
                    .or().like(Lead::getPhoneHistory, keyword));
        }
        // 着急（逾期/今日回访）置顶，其次新线索，再按意向分与回访日期
        query.last("ORDER BY CASE WHEN next_follow_date IS NOT NULL AND next_follow_date <= CURRENT_DATE "
                + "AND stage NOT IN ('SIGNED','LOST') THEN 0 WHEN stage = 'NEW' THEN 1 ELSE 2 END, "
                + "CASE WHEN next_follow_date IS NOT NULL AND next_follow_date <= CURRENT_DATE "
                + "AND stage NOT IN ('SIGNED','LOST') THEN next_follow_date END ASC, "
                + "intent_score DESC, created_at DESC");

        Page<Lead> result = leadMapper.selectPage(Page.of(page, size), query);
        Map<Long, SysUser> users = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getOrgId, UserContext.orgId())).stream()
                .collect(Collectors.toMap(SysUser::getId, Function.identity()));
        Map<Long, List<Integer>> trends = intentTrends(result.getRecords().stream().map(Lead::getId).toList());

        List<Map<String, Object>> items = result.getRecords().stream().map(lead -> {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("id", lead.getId());
            view.put("childName", lead.getChildName());
            view.put("parentName", lead.getParentName());
            view.put("phone", lead.getPhone());
            view.put("phoneHistory", phoneHistoryService.parse(lead.getPhoneHistory()));
            view.put("source", lead.getSource());
            view.put("stage", lead.getStage());
            view.put("intentLevel", lead.getIntentLevel());
            view.put("nextFollowDate", lead.getNextFollowDate());
            view.put("remark", lead.getRemark());
            view.put("createdAt", lead.getCreatedAt());
            view.put("lastFollowAt", lead.getLastFollowAt());
            view.put("studentId", lead.getStudentId());
            view.put("intentScore", lead.getIntentScore() == null ? 0 : lead.getIntentScore());
            view.put("channelCode", lead.getChannelCode());
            view.put("externalUserId", lead.getExternalUserId());
            view.put("claimedAt", lead.getClaimedAt());
            view.put("inPool", lead.getOwnerId() == null);
            view.put("ownerId", lead.getOwnerId());
            view.put("dormantFlag", lead.getDormantFlag());
            view.put("dormantType", lead.getDormantType());
            view.put("wakeAt", lead.getWakeAt());
            view.put("wakeCount", lead.getWakeCount());
            view.put("intentTrend", trends.getOrDefault(lead.getId(), List.of()));
            SysUser owner = users.get(lead.getOwnerId());
            view.put("ownerName", owner == null ? "" : owner.getName());
            view.put("callCount", callLogMapper.selectCount(new LambdaQueryWrapper<CallLog>()
                    .eq(CallLog::getLeadId, lead.getId())));
            // 逾期严格按「计划跟进日期已过」判断；今天到期是正常待办，不算逾期也不再显示逾期 0 天
            boolean overdue = lead.getNextFollowDate() != null
                    && lead.getNextFollowDate().isBefore(LocalDate.now())
                    && !List.of("SIGNED", "LOST").contains(lead.getStage());
            boolean dueToday = LocalDate.now().equals(lead.getNextFollowDate())
                    && !List.of("SIGNED", "LOST").contains(lead.getStage());
            boolean firstResponse = "NEW".equals(lead.getStage()) && lead.getLastFollowAt() == null;
            view.put("overdue", overdue);
            view.put("dueToday", dueToday);
            view.put("firstResponse", firstResponse);
            // urgent 保留给旧调用方，语义收紧为「已逾期」，不再把今日到期算作逾期
            view.put("urgent", overdue);
            view.put("priority", overdue ? "URGENT" : dueToday ? "TODAY"
                    : "NEW".equals(lead.getStage()) ? "NEW" : "NORMAL");
            view.put("overdueDays", overdue
                    ? (int) java.time.temporal.ChronoUnit.DAYS.between(lead.getNextFollowDate(), LocalDate.now()) : 0);
            return view;
        }).toList();

        return Result.ok(new PageResult<>(result.getTotal(), items));
    }

    /**
     * 线索导出（最小 CSV）：范围与线索列表同一口径，一次最多 5000 行
     */
    @RequireAction("lead.export")
    @GetMapping("/leads/export")
    public org.springframework.http.ResponseEntity<byte[]> export(@RequestParam(required = false) String stage,
                                                                  @RequestParam(required = false) String pool,
                                                                  @RequestParam(required = false) String keyword) {
        scopeService.requireNotTeacher();
        if (keyword != null && keyword.trim().length() > 50) {
            throw new BizException(400, "搜索关键词最多 50 个字");
        }
        LambdaQueryWrapper<Lead> query = new LambdaQueryWrapper<Lead>()
                .eq(Lead::getOrgId, UserContext.orgId())
                .eq(Lead::getDeleted, 0);
        Long campus = scopeService.campusFilter();
        if (campus != null) {
            query.eq(Lead::getCampusId, campus);
        }
        leadTestDataFilter.exclude(query);
        String scope = pool == null ? "ALL" : pool.trim().toUpperCase();
        Long me = UserContext.userId();
        if ("PUBLIC".equals(scope)) {
            query.isNull(Lead::getOwnerId);
        } else if ("MINE".equals(scope)) {
            query.eq(Lead::getOwnerId, me);
        } else if (scopeService.isSales()) {
            query.and(w -> w.isNull(Lead::getOwnerId).or().eq(Lead::getOwnerId, me));
        }
        if (stage != null && !stage.isBlank() && !"ALL".equals(stage)) {
            query.eq(Lead::getStage, stage);
        }
        if (keyword != null && !keyword.isBlank()) {
            query.and(w -> w.like(Lead::getChildName, keyword)
                    .or().like(Lead::getParentName, keyword)
                    .or().like(Lead::getPhone, keyword)
                    .or().like(Lead::getPhoneHistory, keyword));
        }
        List<Lead> leads = leadMapper.selectList(query
                .orderByDesc(Lead::getCreatedAt).orderByDesc(Lead::getId).last("limit 5000"));
        Map<Long, SysUser> users = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getOrgId, UserContext.orgId())).stream()
                .collect(Collectors.toMap(SysUser::getId, Function.identity()));
        StringBuilder builder = new StringBuilder("\uFEFF");
        builder.append("线索ID,孩子姓名,家长称呼,手机号,来源,阶段,意向分,负责人,下次跟进,创建时间\r\n");
        for (Lead lead : leads) {
            SysUser owner = users.get(lead.getOwnerId());
            appendCsvRow(builder, String.valueOf(lead.getId()), lead.getChildName(), lead.getParentName(),
                    lead.getPhone(), lead.getSource(), lead.getStage(),
                    lead.getIntentScore() == null ? "" : String.valueOf(lead.getIntentScore()),
                    owner == null ? "" : owner.getName(),
                    lead.getNextFollowDate() == null ? "" : lead.getNextFollowDate().toString(),
                    lead.getCreatedAt() == null ? "" : lead.getCreatedAt().toString().replace('T', ' '));
        }
        String fileName = "leads-" + LocalDate.now() + ".csv";
        return org.springframework.http.ResponseEntity.ok()
                .header(org.springframework.http.HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"" + fileName + "\"")
                .contentType(org.springframework.http.MediaType.parseMediaType("text/csv;charset=UTF-8"))
                .body(builder.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    private void appendCsvRow(StringBuilder builder, String... cells) {
        for (int i = 0; i < cells.length; i++) {
            if (i > 0) {
                builder.append(',');
            }
            String text = cells[i] == null ? "" : cells[i];
            if (text.contains(",") || text.contains("\"") || text.contains("\n")) {
                builder.append('"').append(text.replace("\"", "\"\"")).append('"');
            } else {
                builder.append(text);
            }
        }
        builder.append("\r\n");
    }

    @GetMapping("/leads/{id}")
    public Result<Map<String, Object>> detail(@PathVariable Long id) {
        Lead lead = requireLead(id);
        List<Map<String, Object>> calls = callLogMapper.selectList(new LambdaQueryWrapper<CallLog>()
                        .eq(CallLog::getLeadId, id).orderByDesc(CallLog::getCallAt))
                .stream().map(call -> {
                    Map<String, Object> view = new LinkedHashMap<>();
                    view.put("id", call.getId());
                    view.put("callAt", call.getCallAt());
                    view.put("result", call.getResult());
                    view.put("nextFollow", call.getNextFollow());
                    view.put("remarkRaw", call.getRemarkRaw());
                    view.put("objection", call.getObjection());
                    view.put("intentLevel", call.getIntentLevel());
                    view.put("aiNextAction", call.getAiNextAction());
                    return view;
                }).toList();

        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", lead.getId());
        view.put("childName", lead.getChildName());
        view.put("parentName", lead.getParentName());
        view.put("phone", lead.getPhone());
        view.put("phoneHistory", phoneHistoryService.parse(lead.getPhoneHistory()));
        view.put("source", lead.getSource());
        view.put("stage", lead.getStage());
        view.put("intentLevel", lead.getIntentLevel());
        view.put("nextFollowDate", lead.getNextFollowDate());
        view.put("remark", lead.getRemark());
        view.put("createdAt", lead.getCreatedAt());
        view.put("lastFollowAt", lead.getLastFollowAt());
        view.put("studentId", lead.getStudentId());
        view.put("intentScore", lead.getIntentScore() == null ? 0 : lead.getIntentScore());
        view.put("profile", readProfile(lead.getProfileJson()));
        view.put("channelCode", lead.getChannelCode());
        view.put("externalUserId", lead.getExternalUserId());
        view.put("claimedAt", lead.getClaimedAt());
        view.put("ownerId", lead.getOwnerId());
        view.put("inPool", lead.getOwnerId() == null);
        if (lead.getOwnerId() != null) {
            SysUser owner = userMapper.selectById(lead.getOwnerId());
            view.put("ownerName", owner == null ? "" : owner.getName());
        } else {
            view.put("ownerName", "");
        }
        view.put("claims", claimLogs(lead));
        view.put("calls", calls);
        view.put("dormantFlag", lead.getDormantFlag());
        view.put("dormantType", lead.getDormantType());
        view.put("dormantAt", lead.getDormantAt());
        view.put("wakeAt", lead.getWakeAt());
        view.put("wakeCount", lead.getWakeCount());
        view.put("wakeChannel", lead.getWakeChannel());
        return Result.ok(view);
    }

    @PostMapping("/leads")
    public Result<Lead> create(@RequestBody Lead lead) {
        if (lead.getChildName() == null || lead.getChildName().isBlank()) {
            throw new BizException("请填写孩子姓名");
        }
        lead.setChildName(lead.getChildName().trim());
        if (lead.getChildName().length() > 32) {
            throw new BizException("孩子姓名最多 32 个字，请精简后再保存");
        }
        if (lead.getParentName() != null) {
            lead.setParentName(lead.getParentName().trim());
            if (lead.getParentName().length() > 32) {
                throw new BizException("家长称呼最多 32 个字，请精简后再保存");
            }
        }
        if (lead.getPhone() == null || lead.getPhone().isBlank()) {
            throw new BizException("请填写联系电话");
        }
        lead.setPhone(lead.getPhone().trim());
        assertPhoneUsable(lead.getPhone(), null);
        lead.setId(null);
        lead.setOrgId(UserContext.orgId());
        if (lead.getCampusId() == null) {
            lead.setCampusId(campusService.currentCampusId());
        }
        lead.setOwnerId(UserContext.userId());
        lead.setDeleted(0);
        if (lead.getStage() == null) {
            lead.setStage("NEW");
        }
        if (lead.getIntentLevel() == null) {
            lead.setIntentLevel("C");
        }
        // source 非空约束：接口未传来源时按手动录入落库，避免直接 500
        if (lead.getSource() == null || lead.getSource().isBlank()) {
            lead.setSource("手动录入");
        }
        lead.setCreatedAt(LocalDateTime.now());
        lead.setUpdatedAt(LocalDateTime.now());
        if (lead.getIntentScore() == null) {
            lead.setIntentScore(35);
        }
        // 新线索必须有首响任务：没填下次跟进就按阶段 SLA 落到今天，避免无日期线索永远不进待办
        if (lead.getNextFollowDate() == null && !LeadFollowupService.terminal(lead.getStage())) {
            lead.setNextFollowDate(followupService.defaultFollowDate(lead.getStage()));
        }
        leadMapper.insert(lead);
        refreshIntent(lead, "CREATE", "新建线索");
        return Result.ok(lead);
    }

    @PutMapping("/leads/{id}")
    public Result<Lead> update(@PathVariable Long id, @RequestBody Lead payload) {
        Lead lead = requireLead(id);
        boolean intentChanged = false;
        if (payload.getChildName() != null) {
            String childName = payload.getChildName().trim();
            if (childName.isEmpty()) {
                throw new BizException("请填写孩子姓名");
            }
            if (childName.length() > 32) {
                throw new BizException("孩子姓名最多 32 个字，请精简后再保存");
            }
            lead.setChildName(childName);
        }
        if (payload.getParentName() != null) {
            String parentName = payload.getParentName().trim();
            if (parentName.length() > 32) {
                throw new BizException("家长称呼最多 32 个字，请精简后再保存");
            }
            lead.setParentName(parentName);
        }
        if (payload.getStage() != null && !payload.getStage().equals(lead.getStage())) {
            // 阶段变化时由状态机接管跟进任务：终态关闭，其余按新阶段重建截止日
            followupService.applyStage(lead, payload.getStage(), payload.getNextFollowDate());
            intentChanged = true;
        } else if (payload.getNextFollowDate() != null) {
            lead.setNextFollowDate(payload.getNextFollowDate());
        }
        if (payload.getIntentLevel() != null && !payload.getIntentLevel().equals(lead.getIntentLevel())) {
            lead.setIntentLevel(payload.getIntentLevel());
            intentChanged = true;
        }
        if (payload.getRemark() != null) lead.setRemark(payload.getRemark());
        String oldPhone = lead.getPhone() == null ? "" : lead.getPhone().trim();
        boolean phoneChanged = false;
        if (payload.getPhone() != null) {
            String phone = payload.getPhone().trim();
            if (!phone.isEmpty()) {
                assertPhoneUsable(phone, lead.getId());
            }
            phoneChanged = !Objects.equals(oldPhone, phone);
            lead.setPhone(phone);
        }
        LocalDateTime now = LocalDateTime.now();
        if (phoneChanged && !oldPhone.isEmpty()) {
            // 手动改号同样保留旧号码到历史号码列表，并记录旧号码、新号码与时间
            lead.setPhoneHistory(phoneHistoryService.recordChange(
                    lead.getPhoneHistory(), oldPhone, lead.getPhone(), "手动修改", now));
            lead.setRemark(phoneHistoryService.appendRemark(lead.getRemark(),
                    phoneHistoryService.phoneChangeRemark(oldPhone, lead.getPhone(), "手动修改", now)));
        }
        lead.setUpdatedAt(now);
        leadMapper.updateById(lead);
        if (phoneChanged) {
            // 企微客户关系单独存了手机号（H5 回填会写这里），线索改号时同步过去，避免客户列表显示旧号码
            wecomCustomerContactMapper.update(null, new LambdaUpdateWrapper<WecomCustomerContact>()
                    .eq(WecomCustomerContact::getOrgId, UserContext.orgId())
                    .eq(WecomCustomerContact::getLeadId, lead.getId())
                    .set(WecomCustomerContact::getPhone, lead.getPhone()));
        }
        if (intentChanged) {
            refreshIntent(lead, "STAGE", "阶段或意向调整");
        }
        return Result.ok(lead);
    }

    @GetMapping("/leads/stats")
    public Result<Map<String, Object>> stats() {
        scopeService.requireNotTeacher();
        Long me = UserContext.userId();
        // 标签数字必须跟列表用同一套校区口径，否则会出现「有数字没数据」
        Long campus = scopeService.campusFilter();
        LocalDateTime todayStart = LocalDate.now().atStartOfDay();
        LambdaQueryWrapper<Lead> publicQuery = new LambdaQueryWrapper<Lead>()
                .eq(Lead::getOrgId, UserContext.orgId())
                .eq(Lead::getDeleted, 0)
                .eq(campus != null, Lead::getCampusId, campus)
                .isNull(Lead::getOwnerId);
        leadTestDataFilter.exclude(publicQuery);
        long publicCount = leadMapper.selectCount(publicQuery);
        LambdaQueryWrapper<Lead> mineQuery = new LambdaQueryWrapper<Lead>()
                .eq(Lead::getOrgId, UserContext.orgId())
                .eq(Lead::getDeleted, 0)
                .eq(campus != null, Lead::getCampusId, campus)
                .eq(Lead::getOwnerId, me);
        leadTestDataFilter.exclude(mineQuery);
        long mineCount = leadMapper.selectCount(mineQuery);
        long total;
        if (scopeService.isSales()) {
            total = publicCount + mineCount;
        } else {
            LambdaQueryWrapper<Lead> totalQuery = new LambdaQueryWrapper<Lead>()
                    .eq(Lead::getOrgId, UserContext.orgId())
                    .eq(Lead::getDeleted, 0)
                    .eq(campus != null, Lead::getCampusId, campus);
            leadTestDataFilter.exclude(totalQuery);
            total = leadMapper.selectCount(totalQuery);
        }
        LambdaQueryWrapper<Lead> claimedQuery = new LambdaQueryWrapper<Lead>()
                .eq(Lead::getOrgId, UserContext.orgId())
                .eq(Lead::getDeleted, 0)
                .eq(campus != null, Lead::getCampusId, campus)
                .eq(Lead::getOwnerId, me)
                .ge(Lead::getClaimedAt, todayStart);
        leadTestDataFilter.exclude(claimedQuery);
        long todayClaimed = leadMapper.selectCount(claimedQuery);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("publicCount", publicCount);
        result.put("mineCount", mineCount);
        result.put("total", total);
        result.put("todayClaimed", todayClaimed);
        result.put("claimLimit", settingService.claimDailyLimit(UserContext.orgId()));
        result.put("releaseCooldownDays", settingService.releaseCooldownDays(UserContext.orgId()));
        // 统一的待办口径：个人 / 公海 / 校区三个范围，所有入口（首页、角标、列表页头）共用
        result.putAll(followupService.stats(UserContext.orgId(), campus, me));
        return Result.ok(result);
    }

    /**
     * 公海认领：销售从公共池拿到私海，受每日认领上限与释放冷却期约束
     */
    @PostMapping("/leads/{id}/claim")
    public Result<Map<String, Object>> claim(@PathVariable Long id) {
        scopeService.requireNotTeacher();
        Lead lead = loadLead(id);
        if (lead.getOwnerId() != null) {
            throw new BizException("该线索已被认领，不能重复认领");
        }
        Long me = UserContext.userId();
        int limit = settingService.claimDailyLimit(UserContext.orgId());
        long today = leadMapper.selectCount(new LambdaQueryWrapper<Lead>()
                .eq(Lead::getOrgId, UserContext.orgId())
                .eq(Lead::getDeleted, 0)
                .eq(Lead::getOwnerId, me)
                .ge(Lead::getClaimedAt, LocalDate.now().atStartOfDay()));
        if (today >= limit) {
            throw new BizException("今天最多认领 " + limit + " 条线索，明天再来或找校长分配");
        }
        checkReclaimCooldown(lead, me);
        lead.setOwnerId(me);
        // 认领即生成当天首响任务，公海线索不带旧的回访日期进私海
        followupService.onClaim(lead);
        lead.setUpdatedAt(LocalDateTime.now());
        leadMapper.updateById(lead);
        logClaim(lead.getId(), me, "CLAIM", "认领进入私海");
        dormantLeadService.clearOnFollow(lead);
        // 公海认领：负责人从「无」变成当前用户，新负责人只承接最后一条我方回复之后的客户消息
        readService.onOwnerChanged(UserContext.orgId(), lead.getExternalUserId(), me, "CLAIM", LocalDateTime.now());
        return Result.ok(refreshIntent(lead, "CLAIM", "认领进入私海"));
    }

    /**
     * 释放冷却：同一顾问释放过的客户，冷却期内（0 天表示永久）不能再次认领
     */
    private void checkReclaimCooldown(Lead lead, Long userId) {
        LeadClaimLog last = claimLogMapper.selectOne(new LambdaQueryWrapper<LeadClaimLog>()
                .eq(LeadClaimLog::getLeadId, lead.getId())
                .eq(LeadClaimLog::getUserId, userId)
                .eq(LeadClaimLog::getAction, "RELEASE")
                .orderByDesc(LeadClaimLog::getCreatedAt)
                .last("limit 1"));
        if (last == null || last.getCreatedAt() == null) {
            return;
        }
        int cooldown = settingService.releaseCooldownDays(UserContext.orgId());
        if (cooldown <= 0) {
            throw new BizException("你已释放过该客户，按当前规则不能再认领，请联系校长分配");
        }
        LocalDate allowDate = last.getCreatedAt().toLocalDate().plusDays(cooldown);
        if (LocalDate.now().isBefore(allowDate)) {
            throw new BizException("该客户你已释放，需 " + allowDate + " 之后才能再次认领（冷却 " + cooldown + " 天）");
        }
    }

    /**
     * 校长分配：把公海或他人线索转给指定顾问
     */
    @RequireAction("lead.assign")
    @PostMapping("/leads/{id}/assign")
    public Result<Map<String, Object>> assign(@PathVariable Long id, @RequestBody Map<String, Object> body) {
        if (!actionPermissionService.passThroughLegacy()
                && !scopeService.isBoss() && !scopeService.isPlatformAdmin()) {
            throw actionPermissionService.legacyDenied("分配线索");
        }
        Lead lead = loadLead(id);
        Long ownerId = body.get("ownerId") == null ? null : Long.valueOf(String.valueOf(body.get("ownerId")));
        if (ownerId == null) {
            throw new BizException("请选择要分配的顾问");
        }
        SysUser owner = userMapper.selectById(ownerId);
        if (owner == null || !Objects.equals(owner.getOrgId(), UserContext.orgId())) {
            throw new BizException("顾问不存在");
        }
        Long previousOwner = lead.getOwnerId();
        lead.setOwnerId(ownerId);
        lead.setClaimedAt(LocalDateTime.now());
        // 分配后同样从当天开始计算首响 / 回访，不继承公海或前任顾问的旧日期
        if (!LeadFollowupService.terminal(lead.getStage())
                && (lead.getNextFollowDate() == null || lead.getNextFollowDate().isBefore(LocalDate.now()))) {
            lead.setNextFollowDate(LocalDate.now());
        }
        lead.setUpdatedAt(LocalDateTime.now());
        leadMapper.updateById(lead);
        logClaim(lead.getId(), ownerId, "ASSIGN", "分配给 " + owner.getName());
        dormantLeadService.transferWakeTodo(lead.getId(), ownerId);
        // 只有负责人真的换了才写交接基线；同人重复分配不产生任何水位变化
        if (!Objects.equals(previousOwner, ownerId)) {
            readService.onOwnerChanged(UserContext.orgId(), lead.getExternalUserId(), ownerId, "ASSIGN", LocalDateTime.now());
        }
        Map<String, Object> result = refreshIntent(lead, "ASSIGN", "分配给 " + owner.getName());
        result.put("ownerName", owner.getName());
        return Result.ok(result);
    }

    /**
     * 释放到公海：离职、请假或跟进不动时把客户放回公共池，其他顾问可认领
     */
    @RequireAction("lead.release")
    @PostMapping("/leads/{id}/release")
    public Result<Map<String, Object>> release(@PathVariable Long id,
                                               @RequestBody(required = false) Map<String, Object> body) {
        Lead lead = loadLead(id);
        if (lead.getOwnerId() == null) {
            throw new BizException("该线索已经在公海");
        }
        if (!scopeService.isBoss() && !scopeService.isPlatformAdmin()
                && !Objects.equals(lead.getOwnerId(), UserContext.userId())) {
            throw new BizException(403, "只能释放自己负责的线索");
        }
        Long previousOwner = lead.getOwnerId();
        String reason = body == null ? null : Objects.toString(body.get("reason"), null);
        // owner_id 置空必须显式更新，updateById 会忽略 null 字段
        leadMapper.update(null, new LambdaUpdateWrapper<Lead>()
                .eq(Lead::getId, lead.getId())
                .set(Lead::getOwnerId, null)
                .set(Lead::getClaimedAt, null)
                // 公海不承担任何人头逾期：清掉旧跟进日期，认领时再按当天生成首响任务
                .set(Lead::getNextFollowDate, null)
                .set(Lead::getUpdatedAt, LocalDateTime.now()));
        lead.setOwnerId(null);
        lead.setClaimedAt(null);
        lead.setNextFollowDate(null);
        logClaim(lead.getId(), previousOwner, "RELEASE",
                reason == null || reason.isBlank() ? "释放到公海" : reason);
        dormantLeadService.clearOnFollow(lead);
        return Result.ok(refreshIntent(lead, "RELEASE", "释放到公海"));
    }

    /**
     * 家长 / 孩子画像：兴趣、强项、消费能力、家长类型，直接影响推课与话术
     */
    @PutMapping("/leads/{id}/profile")
    public Result<Map<String, Object>> saveProfile(@PathVariable Long id, @RequestBody Map<String, Object> profile) {
        Lead lead = requireLead(id);
        // 人工填写的字段覆盖，AI 生成的画像保留
        Map<String, Object> merged = new LinkedHashMap<>(readProfile(lead.getProfileJson()));
        merged.putAll(profile);
        writeProfile(lead, merged);
        Map<String, Object> result = refreshIntent(lead, "PROFILE", "补充家长与孩子画像");
        result.put("profile", merged);
        return Result.ok(result);
    }

    /**
     * AI 家长画像：像家长端的成长雷达一样，六个维度自动生成并给出推课与话术建议
     */
    @PostMapping("/leads/{id}/profile/ai")
    public Result<Map<String, Object>> generateProfile(@PathVariable Long id) {
        Lead lead = requireLead(id);
        Map<String, Object> ai = aiService.parentProfile(id);
        Map<String, Object> merged = new LinkedHashMap<>(readProfile(lead.getProfileJson()));
        merged.put("ai", ai);
        writeProfile(lead, merged);
        Map<String, Object> result = refreshIntent(lead, "PROFILE", "AI 生成家长画像");
        result.put("profile", merged);
        result.put("aiProfile", ai);
        return Result.ok(result);
    }

    private void writeProfile(Lead lead, Map<String, Object> profile) {
        try {
            lead.setProfileJson(objectMapper.writeValueAsString(profile));
        } catch (Exception e) {
            throw new BizException("画像保存失败");
        }
        lead.setUpdatedAt(LocalDateTime.now());
        leadMapper.updateById(lead);
    }

    @PostMapping("/leads/{id}/intent")
    public Result<Map<String, Object>> refresh(@PathVariable Long id) {
        return Result.ok(refreshIntent(requireLead(id), "MANUAL", "手动刷新意向分"));
    }

    @GetMapping("/leads/{id}/intent-curve")
    public Result<List<Map<String, Object>>> intentCurve(@PathVariable Long id) {
        requireLead(id);
        List<LeadIntentLog> logs = intentLogMapper.selectList(new LambdaQueryWrapper<LeadIntentLog>()
                .eq(LeadIntentLog::getLeadId, id)
                .orderByAsc(LeadIntentLog::getCreatedAt)
                .orderByAsc(LeadIntentLog::getId));
        return Result.ok(logs.stream().map(log -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", log.getId());
            item.put("score", log.getScore());
            item.put("level", log.getLevel());
            item.put("reason", log.getReason());
            item.put("source", log.getSource());
            item.put("createdAt", log.getCreatedAt());
            return item;
        }).toList());
    }

    @GetMapping("/leads/{id}/calls")
    public Result<List<CallLog>> calls(@PathVariable Long id) {
        requireLead(id);
        return Result.ok(callLogMapper.selectList(new LambdaQueryWrapper<CallLog>()
                .eq(CallLog::getLeadId, id).orderByDesc(CallLog::getCallAt)));
    }

    @PostMapping("/leads/{id}/calls")
    public Result<Map<String, Object>> addCall(@PathVariable Long id, @RequestBody CallRequest request) {
        Lead lead = requireLead(id);
        if (request.result() == null || request.result().isBlank()) {
            throw new BizException("请选择通话结果");
        }
        CallLog call = new CallLog();
        call.setOrgId(UserContext.orgId());
        call.setLeadId(id);
        call.setUserId(UserContext.userId());
        call.setCallAt(LocalDateTime.now());
        call.setResult(request.result());
        call.setNextFollow(request.nextFollow());
        call.setRemarkRaw(request.remark());
        call.setDeleted(0);
        call.setCreatedAt(LocalDateTime.now());

        Map<String, Object> structured = null;
        if (request.remark() != null && !request.remark().isBlank()) {
            structured = aiService.noteStructure(request.remark());
            call.setObjection((String) structured.get("objection"));
            call.setIntentLevel((String) structured.get("intentLevel"));
            call.setAiNextAction((String) structured.get("nextAction"));
        }
        call.setFilledAt(LocalDateTime.now());
        callLogMapper.insert(call);

        lead.setLastFollowAt(LocalDateTime.now());
        if (call.getIntentLevel() != null) {
            lead.setIntentLevel(call.getIntentLevel());
        }
        if ("SIGNED".equals(lead.getStage()) == false && "no_answer".equals(request.result())) {
            lead.setStage("CONTACTED");
        } else if (!"SIGNED".equals(lead.getStage()) && !"LOST".equals(lead.getStage())) {
            lead.setStage("CONTACTED");
        }
        // 保存小结即重建跟进任务：填了下次跟进用新日期，没填按当前阶段 SLA，不留旧日期
        followupService.afterCall(lead, request.nextFollow());
        leadMapper.updateById(lead);
        refreshIntent(lead, "CALL", "新增通话小结");
        dormantLeadService.clearOnFollow(lead);

        Map<String, Object> view = new LinkedHashMap<>();
        view.put("call", call);
        view.put("structured", structured);
        return Result.ok(view);
    }

    @PostMapping("/ai/sales-opening")
    public Result<Map<String, Object>> salesOpening(@RequestBody Map<String, Object> body) {
        Long leadId = body.get("leadId") == null ? null : Long.valueOf(body.get("leadId").toString());
        if (leadId == null) {
            throw new BizException("缺少 leadId");
        }
        return Result.ok(aiService.salesOpening(leadId, Objects.toString(body.get("tone"), "warm")));
    }

    @PostMapping("/ai/note-structure")
    public Result<Map<String, Object>> noteStructure(@RequestBody Map<String, Object> body) {
        return Result.ok(aiService.noteStructure(Objects.toString(body.get("text"), "")));
    }

    public record ConvertRequest(Long classId, Long courseId, Integer totalLessons, BigDecimal amount,
                                 BigDecimal discount, BigDecimal paid, String payMethod,
                                 LocalDate enrollEndDate) {
    }

    /**
     * 线索签约：建档并生成报名收费单。收清即发课时，未收清则生成待收款单，
     * 课时等收款到账后再发放，避免出现"有课时没营收"的账实不符
     */
    @Transactional
    @PostMapping("/leads/{id}/convert")
    public Result<Map<String, Object>> convert(@PathVariable Long id, @RequestBody(required = false) ConvertRequest request) {
        Lead lead = requireLead(id);
        if (lead.getStudentId() != null) {
            throw new BizException("该线索已转为学员，可在学员档案查看");
        }
        ConvertRequest body = request == null
                ? new ConvertRequest(null, null, null, null, null, null, null, null) : request;
        if (body.classId() != null) {
            EduClass clazz = classMapper.selectById(body.classId());
            if (clazz == null || !Objects.equals(clazz.getOrgId(), UserContext.orgId())) {
                throw new BizException("班级不存在");
            }
            if (clazz.getCapacity() != null && clazz.getCapacity() > 0) {
                long inClass = studentMapper.selectCount(new LambdaQueryWrapper<Student>()
                        .eq(Student::getOrgId, UserContext.orgId())
                        .eq(Student::getClassId, clazz.getId()));
                if (inClass >= clazz.getCapacity()) {
                    throw new BizException("班级已满（" + inClass + "/" + clazz.getCapacity()
                            + "），请选择其他班级或先调整班级容量");
                }
            }
        }
        int lessons = body.totalLessons() == null ? 0 : Math.max(0, body.totalLessons());
        boolean noOwner = lead.getOwnerId() == null;
        Student student = new Student();
        student.setOrgId(UserContext.orgId());
        student.setCampusId(lead.getCampusId() != null ? lead.getCampusId() : campusService.currentCampusId());
        // 学员分管人默认是线索负责人，离职交接时才能跟着人一起切换
        student.setOwnerId(lead.getOwnerId() != null ? lead.getOwnerId() : UserContext.userId());
        student.setName(lead.getChildName());
        student.setParentName(lead.getParentName());
        student.setParentPhone(lead.getPhone());
        student.setClassId(body.classId());
        student.setStatus("ACTIVE");
        student.setTotalLessons(0);
        student.setUsedLessons(0);
        student.setContinueSignDays(0);
        student.setEnrollEndDate(body.enrollEndDate());
        String[] colors = {"#17524A", "#C0452F", "#2E7D5B", "#A96B2A", "#3E5C76", "#7A4E48"};
        String name = lead.getChildName() == null ? "" : lead.getChildName();
        student.setAvatarColor(colors[Math.abs(name.hashCode()) % colors.length]);
        student.setCreatedAt(LocalDateTime.now());
        studentMapper.insert(student);
        parentAccountService.ensure(student);
        referralService.ensureReferralCode(student);
        // 线索原本没有负责人、转化人成为学员分管人：补一次交接基线，历史消息不算新负责人的未读
        if (noOwner) {
            readService.onOwnerChanged(UserContext.orgId(), lead.getExternalUserId(), student.getOwnerId(),
                    "CONVERT", LocalDateTime.now());
        }

        EduOrder order = enrollmentService.createOrder(new EnrollmentService.OrderDraft(
                student.getId(), body.courseId(), null, "ENROLL", lessons,
                body.amount() == null ? BigDecimal.ZERO : body.amount(),
                body.discount() == null ? BigDecimal.ZERO : body.discount(),
                body.paid() == null ? BigDecimal.ZERO : body.paid(),
                body.payMethod(), "线索签约自动开单", UserContext.userId()), true);

        lead.setStudentId(student.getId());
        // 已报名属于终态：关闭跟进任务，不再出现在任何人的逾期清单里
        followupService.applyStage(lead, "SIGNED", null);
        lead.setLastFollowAt(LocalDateTime.now());
        leadMapper.updateById(lead);
        dormantLeadService.clearOnFollow(lead);
        // 老带新：这条线索如果来自转介绍，签约后回写被推荐学员，等待发放奖励
        referralService.markSigned(lead, student.getId());

        if (student.getClassId() != null) {
            long count = studentMapper.selectCount(new LambdaQueryWrapper<Student>()
                    .eq(Student::getClassId, student.getClassId())
                    .eq(Student::getOrgId, UserContext.orgId())
                    // 班级人数只计在读学员
                    .eq(Student::getStatus, "ACTIVE"));
            EduClass clazz = classMapper.selectById(student.getClassId());
            if (clazz != null) {
                clazz.setStudentCount((int) count);
                classMapper.updateById(clazz);
            }
        }
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("studentId", student.getId());
        view.put("studentName", student.getName());
        view.put("orderId", order.getId());
        view.put("orderNo", order.getOrderNo());
        view.put("orderStatus", order.getStatus());
        view.put("lessons", lessons);
        view.put("granted", "PAID".equals(order.getStatus()));
        return Result.ok(view);
    }

    private Map<Long, List<Integer>> intentTrends(List<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return Map.of();
        }
        List<LeadIntentLog> logs = intentLogMapper.selectList(new LambdaQueryWrapper<LeadIntentLog>()
                .in(LeadIntentLog::getLeadId, ids)
                .orderByAsc(LeadIntentLog::getCreatedAt)
                .orderByAsc(LeadIntentLog::getId));
        Map<Long, List<Integer>> trends = new LinkedHashMap<>();
        for (LeadIntentLog log : logs) {
            List<Integer> scores = trends.computeIfAbsent(log.getLeadId(), key -> new ArrayList<>());
            scores.add(log.getScore() == null ? 0 : log.getScore());
            if (scores.size() > 8) {
                scores.remove(0);
            }
        }
        return trends;
    }

    private List<Map<String, Object>> claimLogs(Lead lead) {
        Map<Long, SysUser> users = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getOrgId, UserContext.orgId())).stream()
                .collect(Collectors.toMap(SysUser::getId, Function.identity()));
        return claimLogMapper.selectList(new LambdaQueryWrapper<LeadClaimLog>()
                        .eq(LeadClaimLog::getLeadId, lead.getId())
                        .orderByDesc(LeadClaimLog::getCreatedAt)
                        .orderByDesc(LeadClaimLog::getId)
                        .last("limit 12"))
                .stream().map(log -> {
                    Map<String, Object> view = new LinkedHashMap<>();
                    view.put("id", log.getId());
                    view.put("action", log.getAction());
                    view.put("userId", log.getUserId());
                    SysUser user = users.get(log.getUserId());
                    view.put("userName", user == null ? "—" : user.getName());
                    view.put("remark", log.getRemark());
                    view.put("createdAt", log.getCreatedAt());
                    return view;
                }).toList();
    }

    private void logClaim(Long leadId, Long userId, String action, String remark) {
        LeadClaimLog log = new LeadClaimLog();
        log.setOrgId(UserContext.orgId());
        log.setLeadId(leadId);
        log.setUserId(userId);
        log.setAction(action);
        log.setRemark(remark);
        log.setCreatedAt(LocalDateTime.now());
        claimLogMapper.insert(log);
    }

    /**
     * 手机号校验：非空必须是 11 位且以 1 开头；同机构内已存在同号的线索直接拦截，避免重复录入
     */
    private void assertPhoneUsable(String phone, Long excludeId) {
        if (phone == null || phone.isBlank()) {
            return;
        }
        String value = phone.trim();
        if (!PHONE_PATTERN.matcher(value).matches()) {
            throw new BizException("请填写正确的 11 位手机号");
        }
        Lead exists = leadMapper.selectOne(new LambdaQueryWrapper<Lead>()
                .eq(Lead::getOrgId, UserContext.orgId())
                .eq(Lead::getDeleted, 0)
                .eq(Lead::getPhone, value)
                .ne(excludeId != null, Lead::getId, excludeId)
                .last("limit 1"));
        if (exists != null) {
            String childName = exists.getChildName() == null || exists.getChildName().isBlank()
                    ? "未知学员" : exists.getChildName();
            throw new BizException("该手机号已存在线索：" + childName + "，请勿重复录入");
        }
    }

    private Lead loadLead(Long id) {
        Lead lead = leadMapper.selectById(id);
        if (lead == null || !Objects.equals(lead.getOrgId(), UserContext.orgId())) {
            throw new BizException("线索不存在");
        }
        return lead;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> readProfile(String json) {
        if (json == null || json.isBlank()) {
            return new LinkedHashMap<>();
        }
        try {
            return objectMapper.readValue(json, Map.class);
        } catch (Exception e) {
            return new LinkedHashMap<>();
        }
    }

    /**
     * 意向分：人工等级打底，再叠加阶段、通话次数、跟进时效与画像完整度，写入曲线
     */
    private Map<String, Object> refreshIntent(Lead lead, String source, String extra) {
        int score = computeScore(lead);
        String level = score >= 80 ? "A" : score >= 65 ? "B" : score >= 45 ? "C" : "D";
        String reason = intentReason(lead, score);
        lead.setIntentScore(score);
        lead.setIntentLevel(level);
        lead.setUpdatedAt(LocalDateTime.now());
        // 沉睡与唤醒状态由专门的服务维护，这里不能拿旧对象把它覆盖回去
        lead.setDormantFlag(null);
        lead.setDormantType(null);
        lead.setDormantAt(null);
        lead.setWakeAt(null);
        lead.setWakeCount(null);
        lead.setWakeChannel(null);
        leadMapper.updateById(lead);

        LeadIntentLog log = new LeadIntentLog();
        log.setOrgId(UserContext.orgId());
        log.setLeadId(lead.getId());
        log.setScore(score);
        log.setLevel(level);
        log.setReason(extra == null || extra.isBlank() ? reason : reason + "；" + extra);
        log.setSource(source);
        log.setCreatedAt(LocalDateTime.now());
        intentLogMapper.insert(log);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("score", score);
        result.put("level", level);
        result.put("reason", log.getReason());
        return result;
    }

    private int computeScore(Lead lead) {
        String level = lead.getIntentLevel() == null ? "C" : lead.getIntentLevel();
        int score = switch (level) {
            case "A" -> 80;
            case "B" -> 65;
            case "D" -> 25;
            default -> 45;
        };
        String stage = lead.getStage() == null ? "NEW" : lead.getStage();
        score += switch (stage) {
            case "CONTACTED" -> 5;
            case "BOOKED" -> 10;
            case "ARRIVED" -> 15;
            case "TRIAL" -> 18;
            case "SIGNED" -> 30;
            case "LOST" -> -35;
            default -> 0;
        };
        long calls = callLogMapper.selectCount(new LambdaQueryWrapper<CallLog>()
                .eq(CallLog::getLeadId, lead.getId()));
        score += Math.min(10, (int) calls * 2);
        if (lead.getNextFollowDate() != null) {
            if (lead.getNextFollowDate().isBefore(LocalDate.now())) {
                score -= 8;
            } else if (!lead.getNextFollowDate().isAfter(LocalDate.now().plusDays(2))) {
                score += 3;
            }
        }
        if (lead.getProfileJson() != null && lead.getProfileJson().length() > 10) {
            score += 5;
        }
        if (lead.getExternalUserId() != null && !lead.getExternalUserId().isBlank()) {
            score += 3;
        }
        return Math.max(0, Math.min(100, score));
    }

    private String intentReason(Lead lead, int score) {
        StringBuilder sb = new StringBuilder("综合评分 ").append(score).append("：");
        sb.append("人工等级 ").append(lead.getIntentLevel() == null ? "C" : lead.getIntentLevel());
        if (lead.getStage() != null && !"NEW".equals(lead.getStage())) {
            sb.append("，阶段 ").append(lead.getStage());
        }
        long calls = callLogMapper.selectCount(new LambdaQueryWrapper<CallLog>()
                .eq(CallLog::getLeadId, lead.getId()));
        if (calls > 0) {
            sb.append("，已跟进 ").append(calls).append(" 次");
        }
        if (lead.getNextFollowDate() != null) {
            sb.append("，下次跟进 ").append(lead.getNextFollowDate());
        }
        if (lead.getProfileJson() != null && lead.getProfileJson().length() > 10) {
            // 这里只说明评分用到了画像信息：画像四项没填全时页面会显示「待补画像」，
            // 文案不能写死「画像完整」，否则同页出现互相矛盾的两个状态
            sb.append("，含画像信息");
        }
        return sb.toString();
    }

    private Lead requireLead(Long id) {
        Lead lead = loadLead(id);
        Long campus = scopeService.campusFilter();
        if (campus != null && lead.getCampusId() != null && !Objects.equals(campus, lead.getCampusId())) {
            throw new BizException(403, "该线索属于其他校区，请切换校区后再操作");
        }
        Long owner = scopeService.leadOwnerFilter();
        if (owner != null && lead.getOwnerId() != null && !Objects.equals(lead.getOwnerId(), owner)) {
            throw new BizException(403, "该线索由其他顾问负责");
        }
        return lead;
    }
}
