package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.qiming.ai.auth.PasswordUtil;
import com.qiming.ai.common.BizException;
import com.qiming.ai.entity.Campus;
import com.qiming.ai.entity.SysDepartment;
import com.qiming.ai.entity.SysOrgSyncConfig;
import com.qiming.ai.entity.SysOrgSyncLog;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.entity.WecomDepartment;
import com.qiming.ai.mapper.CampusMapper;
import com.qiming.ai.mapper.SysDepartmentMapper;
import com.qiming.ai.mapper.SysOrgSyncConfigMapper;
import com.qiming.ai.mapper.SysOrgSyncLogMapper;
import com.qiming.ai.mapper.SysUserMapper;
import com.qiming.ai.mapper.WecomDepartmentMapper;
import com.qiming.ai.wecom.WecomAccessCenterService;
import com.qiming.ai.wecom.WecomService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 企微组织架构自动同步：企微部门/成员 → 平台部门/员工自动创建、绑定、调岗、离职停用。
 * 只做安全自动处理：冲突、重名、手机号重复等进入冲突列表，不覆盖已有数据。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WecomOrgSyncService {

    private final SysDepartmentMapper departmentMapper;
    private final SysOrgSyncConfigMapper configMapper;
    private final SysOrgSyncLogMapper logMapper;
    private final SysUserMapper userMapper;
    private final CampusMapper campusMapper;
    private final WecomDepartmentMapper wecomDepartmentMapper;
    private final CampusService campusService;
    private final PermissionService permissionService;
    private final TodoService todoService;
    private final ObjectProvider<WecomService> wecomServiceProvider;
    private final ObjectProvider<WecomAccessCenterService> accessCenterProvider;

    // ==================== 配置 ====================

    public SysOrgSyncConfig ensureConfig(Long orgId) {
        SysOrgSyncConfig config = configMapper.selectOne(new LambdaQueryWrapper<SysOrgSyncConfig>()
                .eq(SysOrgSyncConfig::getOrgId, orgId).last("limit 1"));
        if (config == null) {
            config = new SysOrgSyncConfig();
            config.setOrgId(orgId);
            config.setAutoCreateDepartment(1);
            // 默认不自动创建员工账号，需管理员在同步策略中明确开启
            config.setAutoCreateStaff(0);
            config.setDefaultRole("SALES");
            config.setDefaultStatus("ACTIVE");
            config.setAutoAssignCampus(1);
            config.setAutoDisableOnLeave(1);
            // 默认不自动覆盖岗位（title），需管理员明确开启
            config.setAutoSyncPosition(0);
            config.setCreatedAt(LocalDateTime.now());
            config.setUpdatedAt(LocalDateTime.now());
            configMapper.insert(config);
        }
        return config;
    }

    public Map<String, Object> configView(Long orgId) {
        SysOrgSyncConfig config = ensureConfig(orgId);
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("autoCreateDepartment", nvl(config.getAutoCreateDepartment()) == 1);
        view.put("autoCreateStaff", nvl(config.getAutoCreateStaff()) == 1);
        view.put("defaultRole", safe(config.getDefaultRole(), "SALES"));
        view.put("defaultStatus", safe(config.getDefaultStatus(), "ACTIVE"));
        view.put("defaultCampusId", config.getDefaultCampusId());
        view.put("autoAssignCampus", nvl(config.getAutoAssignCampus()) == 1);
        view.put("autoDisableOnLeave", nvl(config.getAutoDisableOnLeave()) == 1);
        view.put("autoSyncPosition", nvl(config.getAutoSyncPosition()) == 1);
        view.put("departmentCount", departmentMapper.selectCount(new LambdaQueryWrapper<SysDepartment>()
                .eq(SysDepartment::getOrgId, orgId)));
        view.put("lastLog", lastLogView(orgId));
        return view;
    }

    public Map<String, Object> saveConfig(Long orgId, Map<String, Object> body) {
        SysOrgSyncConfig config = ensureConfig(orgId);
        config.setAutoCreateDepartment(flag(body.get("autoCreateDepartment"), true) ? 1 : 0);
        config.setAutoCreateStaff(flag(body.get("autoCreateStaff"), false) ? 1 : 0);
        String role = text(body.get("defaultRole")).toUpperCase();
        if (role.isEmpty()) {
            role = "SALES";
        }
        if (List.of("PARENT", "PLATFORM_ADMIN").contains(role)) {
            throw new BizException("默认角色不能是家长或平台管理员");
        }
        config.setDefaultRole(role);
        String status = text(body.get("defaultStatus")).toUpperCase();
        if (!List.of("ACTIVE", "DISABLED").contains(status)) {
            status = "ACTIVE";
        }
        config.setDefaultStatus(status);
        Long campusId = longValue(body.get("defaultCampusId"));
        if (campusId != null && campusId > 0) {
            Campus campus = campusMapper.selectOne(new LambdaQueryWrapper<Campus>()
                    .eq(Campus::getOrgId, orgId).eq(Campus::getId, campusId).last("limit 1"));
            if (campus == null) {
                throw new BizException("默认校区不存在或不属于当前机构");
            }
            config.setDefaultCampusId(campusId);
        } else {
            config.setDefaultCampusId(null);
        }
        config.setAutoAssignCampus(flag(body.get("autoAssignCampus"), true) ? 1 : 0);
        config.setAutoDisableOnLeave(flag(body.get("autoDisableOnLeave"), true) ? 1 : 0);
        config.setAutoSyncPosition(flag(body.get("autoSyncPosition"), false) ? 1 : 0);
        config.setUpdatedAt(LocalDateTime.now());
        configMapper.updateById(config);
        // updateById 默认忽略 null，取消默认校区时需显式置空
        if (campusId == null) {
            configMapper.update(null, new LambdaUpdateWrapper<SysOrgSyncConfig>()
                    .eq(SysOrgSyncConfig::getId, config.getId())
                    .set(SysOrgSyncConfig::getDefaultCampusId, null));
        }
        audit(orgId, "ORG_SYNC_CONFIG_SAVE", "保存组织同步策略：自动创建部门="
                + (nvl(config.getAutoCreateDepartment()) == 1) + "，自动创建员工="
                + (nvl(config.getAutoCreateStaff()) == 1) + "，自动同步岗位="
                + (nvl(config.getAutoSyncPosition()) == 1) + "，离职停用="
                + (nvl(config.getAutoDisableOnLeave()) == 1), "");
        return configView(orgId);
    }

    // ==================== 预览 ====================

    public Map<String, Object> preview(Long orgId) {
        assertAddressBookUsable(orgId);
        SysOrgSyncConfig config = ensureConfig(orgId);
        Plan plan = buildPlan(orgId, config);
        return planView(plan);
    }

    public Map<String, Object> apply(Long orgId, Long operatorId, String syncType) {
        assertAddressBookUsable(orgId);
        SysOrgSyncConfig config = ensureConfig(orgId);
        Plan plan = buildPlan(orgId, config);
        LocalDateTime now = LocalDateTime.now();
        Map<Long, Long> wecomToPlatform = new LinkedHashMap<>();
        for (SysDepartment dept : departmentMapper.selectList(new LambdaQueryWrapper<SysDepartment>()
                .eq(SysDepartment::getOrgId, orgId))) {
            if (dept.getWecomDeptId() != null) {
                wecomToPlatform.put(dept.getWecomDeptId(), dept.getId());
            }
        }
        int deptCreated = 0;
        int deptUpdated = 0;
        for (DeptPlan dept : plan.depts()) {
            if ("NEED_MAP".equals(dept.action())) {
                continue;
            }
            Long parentPlatformId = dept.parentWecomId() != null && dept.parentWecomId() > 0
                    ? wecomToPlatform.get(dept.parentWecomId()) : null;
            if ("CREATE".equals(dept.action())) {
                SysDepartment row = new SysDepartment();
                row.setOrgId(orgId);
                row.setCampusId(dept.campusId());
                row.setParentId(parentPlatformId == null ? 0L : parentPlatformId);
                row.setName(dept.name());
                row.setCode("WECOM-" + dept.wecomDeptId());
                row.setSortNo(dept.orderNo());
                row.setStatus("ACTIVE");
                row.setWecomDeptId(dept.wecomDeptId());
                row.setSource("WECOM");
                row.setCreatedAt(now);
                row.setUpdatedAt(now);
                departmentMapper.insert(row);
                wecomToPlatform.put(dept.wecomDeptId(), row.getId());
                deptCreated++;
            } else if ("UPDATE".equals(dept.action()) && dept.id() != null) {
                SysDepartment row = departmentMapper.selectById(dept.id());
                if (row != null) {
                    row.setName(dept.name());
                    if (parentPlatformId != null) {
                        row.setParentId(parentPlatformId);
                    }
                    if (dept.campusId() != null) {
                        row.setCampusId(dept.campusId());
                    }
                    row.setSortNo(dept.orderNo());
                    row.setUpdatedAt(now);
                    departmentMapper.updateById(row);
                    wecomToPlatform.put(dept.wecomDeptId(), row.getId());
                    deptUpdated++;
                }
            }
        }
        Map<Long, SysDepartment> platformDeptById = new LinkedHashMap<>();
        for (SysDepartment dept : departmentMapper.selectList(new LambdaQueryWrapper<SysDepartment>()
                .eq(SysDepartment::getOrgId, orgId))) {
            platformDeptById.put(dept.getId(), dept);
            if (dept.getWecomDeptId() != null) {
                wecomToPlatform.put(dept.getWecomDeptId(), dept.getId());
            }
        }
        int staffCreated = 0;
        int staffUpdated = 0;
        int staffDisabled = 0;
        List<Map<String, Object>> conflicts = new ArrayList<>();
        for (StaffPlan sp : plan.staff()) {
            if ("CONFLICT".equals(sp.action()) || "PENDING".equals(sp.action())
                    || "KEEP".equals(sp.action()) || "SAME".equals(sp.action())) {
                if ("CONFLICT".equals(sp.action())) {
                    conflicts.add(staffPlanView(sp));
                }
                continue;
            }
            Long deptId = sp.wecomDeptId() != null ? wecomToPlatform.get(sp.wecomDeptId()) : sp.departmentId();
            SysDepartment platformDept = deptId == null ? null : platformDeptById.get(deptId);
            Long campusId = platformDept != null && platformDept.getCampusId() != null
                    ? platformDept.getCampusId() : sp.campusId();
            if (campusId == null) {
                campusId = config.getDefaultCampusId();
            }
            if ("CREATE".equals(sp.action())) {
                if (campusId == null) {
                    campusId = campusService.ensureHeadquarters(orgId);
                }
                String username = uniqueUsername(sp.wecomUserId(), sp.memberPhone());
                String role = safe(config.getDefaultRole(), "SALES");
                String roleTitle = permissionService.labelFor(orgId, role);
                SysUser user = new SysUser();
                user.setOrgId(orgId);
                user.setCampusId(campusId);
                user.setDepartmentId(deptId);
                user.setName(safe(sp.memberName(), safe(sp.staffName(), username)));
                user.setUsername(username);
                user.setPassword(PasswordUtil.encode("123456", username + "-salt"));
                user.setRole(role);
                user.setTitle(nvl(config.getAutoSyncPosition()) == 1 && notBlank(sp.memberPosition())
                        ? sp.memberPosition() : safe(roleTitle, role));
                user.setPhone(safe(sp.memberPhone()));
                user.setWecomUserId(safe(sp.wecomUserId()));
                user.setWecomQrUrl("");
                user.setStatus(safe(config.getDefaultStatus(), "ACTIVE"));
                user.setCreatedAt(now);
                userMapper.insert(user);
                staffCreated++;
            } else if (("BIND".equals(sp.action()) || "UPDATE".equals(sp.action())) && sp.staffId() != null) {
                SysUser user = userMapper.selectById(sp.staffId());
                if (user == null) {
                    continue;
                }
                boolean changed = false;
                if (notBlank(sp.wecomUserId()) && !Objects.equals(safe(user.getWecomUserId()), sp.wecomUserId())) {
                    user.setWecomUserId(sp.wecomUserId());
                    changed = true;
                }
                if (deptId != null && !Objects.equals(user.getDepartmentId(), deptId)) {
                    user.setDepartmentId(deptId);
                    changed = true;
                }
                if (nvl(config.getAutoAssignCampus()) == 1 && campusId != null
                        && !Objects.equals(user.getCampusId(), campusId)) {
                    user.setCampusId(campusId);
                    changed = true;
                }
                if (!notBlank(user.getPhone()) && notBlank(sp.memberPhone())) {
                    user.setPhone(sp.memberPhone());
                    changed = true;
                }
                if (nvl(config.getAutoSyncPosition()) == 1 && notBlank(sp.memberPosition())
                        && !Objects.equals(safe(user.getTitle()), sp.memberPosition())) {
                    user.setTitle(sp.memberPosition());
                    changed = true;
                }
                if (changed) {
                    userMapper.updateById(user);
                    staffUpdated++;
                }
            } else if ("LEAVE".equals(sp.action()) && sp.staffId() != null) {
                if (nvl(config.getAutoDisableOnLeave()) == 1) {
                    SysUser user = userMapper.selectById(sp.staffId());
                    if (user != null && !"DISABLED".equalsIgnoreCase(safe(user.getStatus()))) {
                        user.setStatus("DISABLED");
                        userMapper.updateById(user);
                        staffDisabled++;
                        createLeaveTodo(orgId, user, sp.reason(), now);
                    }
                }
            }
        }
        int conflictCount = conflicts.size();
        SysOrgSyncLog logRow = new SysOrgSyncLog();
        logRow.setOrgId(orgId);
        logRow.setSyncType(notBlank(syncType) ? syncType : "MANUAL");
        logRow.setOperatorId(operatorId);
        logRow.setDeptCreated(deptCreated);
        logRow.setDeptUpdated(deptUpdated);
        logRow.setStaffCreated(staffCreated);
        logRow.setStaffUpdated(staffUpdated);
        logRow.setStaffDisabled(staffDisabled);
        logRow.setConflictCount(conflictCount);
        String summary = "新增部门 " + deptCreated + "、更新部门 " + deptUpdated
                + "、新增员工 " + staffCreated + "、更新员工 " + staffUpdated
                + "、停用离职员工 " + staffDisabled + "、冲突 " + conflictCount;
        logRow.setSummary(summary.length() > 480 ? summary.substring(0, 480) : summary);
        logRow.setCreatedAt(now);
        logMapper.insert(logRow);
        recordUnifiedSync(orgId, operatorId, summary,
                deptCreated + deptUpdated + staffCreated + staffUpdated + staffDisabled, conflictCount, syncType);
        Map<String, Object> result = planView(plan);
        Map<String, Object> applied = new LinkedHashMap<>();
        applied.put("deptCreated", deptCreated);
        applied.put("deptUpdated", deptUpdated);
        applied.put("staffCreated", staffCreated);
        applied.put("staffUpdated", staffUpdated);
        applied.put("staffDisabled", staffDisabled);
        applied.put("conflictCount", conflictCount);
        applied.put("initialPasswordNote", staffCreated > 0 ? "自动创建的员工初始密码为 123456，请提醒员工首次登录后修改" : "");
        applied.put("message", summary);
        result.put("applied", applied);
        result.put("conflicts", conflicts);
        result.put("logId", logRow.getId());
        return result;
    }

    @Scheduled(cron = "0 50 3 * * ?")
    public void scheduledOrgSync() {
        List<SysOrgSyncConfig> configs = configMapper.selectList(null);
        for (SysOrgSyncConfig config : configs) {
            try {
                apply(config.getOrgId(), null, "SCHEDULED");
            } catch (Exception e) {
                log.debug("scheduled org sync skipped org={}: {}", config.getOrgId(), e.getMessage());
            }
        }
    }

    public List<Map<String, Object>> logs(Long orgId) {
        List<SysOrgSyncLog> rows = logMapper.selectList(new LambdaQueryWrapper<SysOrgSyncLog>()
                .eq(SysOrgSyncLog::getOrgId, orgId).orderByDesc(SysOrgSyncLog::getId).last("limit 30"));
        List<Map<String, Object>> list = new ArrayList<>();
        for (SysOrgSyncLog row : rows) {
            list.add(logView(row));
        }
        return list;
    }

    // ==================== 差异计划 ====================

    private Plan buildPlan(Long orgId, SysOrgSyncConfig config) {
        @SuppressWarnings("unchecked")
        Map<String, Object> ab = wecomServiceProvider.getObject().orgAddressBook(orgId);
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> wDepts = (List<Map<String, Object>>) ab.getOrDefault("departments", List.of());
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> wMembers = (List<Map<String, Object>>) ab.getOrDefault("members", List.of());
        @SuppressWarnings("unchecked")
        Map<String, Integer> inactiveStatus = (Map<String, Integer>) ab.getOrDefault("inactiveStatus", Map.of());
        @SuppressWarnings("unchecked")
        Map<String, String> inactiveNames = (Map<String, String>) ab.getOrDefault("inactiveNames", Map.of());
        Map<Long, Campus> campusMap = new LinkedHashMap<>();
        for (Campus campus : campusMapper.selectList(new LambdaQueryWrapper<Campus>()
                .eq(Campus::getOrgId, orgId))) {
            campusMap.put(campus.getId(), campus);
        }
        List<SysDepartment> platformDepts = departmentMapper.selectList(new LambdaQueryWrapper<SysDepartment>()
                .eq(SysDepartment::getOrgId, orgId));
        Map<Long, SysDepartment> deptById = new LinkedHashMap<>();
        Map<Long, SysDepartment> deptByWecom = new LinkedHashMap<>();
        for (SysDepartment dept : platformDepts) {
            deptById.put(dept.getId(), dept);
            if (dept.getWecomDeptId() != null) {
                deptByWecom.put(dept.getWecomDeptId(), dept);
            }
        }
        Map<Long, Long> legacyCampusByWecomDept = new LinkedHashMap<>();
        for (WecomDepartment dept : wecomDepartmentMapper.selectList(new LambdaQueryWrapper<WecomDepartment>()
                .eq(WecomDepartment::getOrgId, orgId))) {
            if (dept.getCampusId() != null) {
                legacyCampusByWecomDept.put(dept.getDeptId(), dept.getCampusId());
            }
        }
        Map<Long, Map<String, Object>> wDeptById = new LinkedHashMap<>();
        for (Map<String, Object> row : wDepts) {
            Long deptId = longValue(row.get("deptId"));
            if (deptId != null) {
                wDeptById.put(deptId, row);
            }
        }
        List<Map<String, Object>> orderedDepts = orderDepts(wDepts);
        Map<Long, DeptPlan> planByWecom = new LinkedHashMap<>();
        List<DeptPlan> deptPlans = new ArrayList<>();
        for (Map<String, Object> row : orderedDepts) {
            Long wecomDeptId = longValue(row.get("deptId"));
            if (wecomDeptId == null) {
                continue;
            }
            String name = safe(String.valueOf(row.getOrDefault("name", "")));
            Long parentWecomId = longValue(row.get("parentId"));
            int orderNo = intValue(row.get("orderNo"));
            SysDepartment existing = deptByWecom.get(wecomDeptId);
            Long parentPlatformId = null;
            if (parentWecomId != null && parentWecomId > 0) {
                DeptPlan parentPlan = planByWecom.get(parentWecomId);
                if (parentPlan != null && parentPlan.id() != null) {
                    parentPlatformId = parentPlan.id();
                } else if (deptByWecom.containsKey(parentWecomId)) {
                    parentPlatformId = deptByWecom.get(parentWecomId).getId();
                }
            }
            Long campusId = existing != null && existing.getCampusId() != null ? existing.getCampusId() : null;
            if (campusId == null) {
                campusId = longValue(row.get("campusId"));
            }
            if (campusId == null) {
                campusId = legacyCampusByWecomDept.get(wecomDeptId);
            }
            if (campusId == null && parentPlatformId != null && deptById.get(parentPlatformId) != null) {
                campusId = deptById.get(parentPlatformId).getCampusId();
            }
            if (campusId == null && parentWecomId != null && planByWecom.get(parentWecomId) != null) {
                campusId = planByWecom.get(parentWecomId).campusId();
            }
            if (campusId == null) {
                campusId = config.getDefaultCampusId();
            }
            String action;
            String reason;
            if (existing != null) {
                boolean changed = !Objects.equals(safe(existing.getName()), name)
                        || (parentPlatformId != null && !Objects.equals(existing.getParentId(), parentPlatformId))
                        || (campusId != null && !Objects.equals(existing.getCampusId(), campusId));
                action = changed ? "UPDATE" : "SAME";
                reason = changed ? "更新部门名称/上级/校区" : "与企微部门一致";
            } else if (nvl(config.getAutoCreateDepartment()) == 1) {
                action = "CREATE";
                reason = "企微新增部门，将自动创建到平台";
            } else {
                action = "NEED_MAP";
                reason = "未开启自动创建部门，需手动映射";
            }
            DeptPlan plan = new DeptPlan(existing == null ? null : existing.getId(), wecomDeptId, name,
                    parentWecomId, parentPlatformId, campusId, campusName(campusMap, campusId), orderNo, action, reason);
            deptPlans.add(plan);
            planByWecom.put(wecomDeptId, plan);
        }

        // 员工匹配
        List<SysUser> staff = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getOrgId, orgId)
                .ne(SysUser::getRole, "PARENT")
                .ne(SysUser::getRole, "PLATFORM_ADMIN")
                .orderByAsc(SysUser::getId));
        Map<Long, SysUser> staffById = new LinkedHashMap<>();
        Map<String, List<SysUser>> staffByWecom = new LinkedHashMap<>();
        Map<String, List<SysUser>> staffByPhone = new LinkedHashMap<>();
        Map<String, List<SysUser>> staffByName = new LinkedHashMap<>();
        for (SysUser user : staff) {
            staffById.put(user.getId(), user);
            String wu = safe(user.getWecomUserId()).trim();
            if (!wu.isEmpty()) {
                staffByWecom.computeIfAbsent(wu, k -> new ArrayList<>()).add(user);
            }
            String phone = normalizePhone(user.getPhone());
            if (!phone.isEmpty()) {
                staffByPhone.computeIfAbsent(phone, k -> new ArrayList<>()).add(user);
            }
            if (notBlank(user.getName())) {
                staffByName.computeIfAbsent(user.getName().trim(), k -> new ArrayList<>()).add(user);
            }
        }
        Set<String> activeWecomIds = new LinkedHashSet<>();
        Set<Long> matchedStaffIds = new LinkedHashSet<>();
        List<StaffPlan> staffPlans = new ArrayList<>();
        for (Map<String, Object> member : wMembers) {
            String wecomUserId = safe(String.valueOf(member.getOrDefault("userId", ""))).trim();
            if (wecomUserId.isEmpty()) {
                continue;
            }
            activeWecomIds.add(wecomUserId);
            String memberName = safe(String.valueOf(member.getOrDefault("name", ""))).trim();
            String memberPhone = safe(String.valueOf(member.getOrDefault("mobile", ""))).trim();
            String memberPosition = safe(String.valueOf(member.getOrDefault("position", ""))).trim();
            Long mainDeptId = longValue(member.get("mainDepartmentId"));
            if (mainDeptId == null) {
                Object deptIdsRaw = member.get("departmentIds");
                if (deptIdsRaw instanceof List<?> list && !list.isEmpty()) {
                    mainDeptId = longValue(list.get(0));
                }
            }
            DeptPlan deptPlan = mainDeptId == null ? null : planByWecom.get(mainDeptId);
            Long targetDeptId = deptPlan == null ? null : deptPlan.id();
            String targetDeptName = deptPlan == null ? "" : deptPlan.name();
            Long targetCampusId = deptPlan == null ? null : deptPlan.campusId();
            String targetCampusName = deptPlan == null ? "" : deptPlan.campusName();
            if (targetCampusId == null) {
                targetCampusId = config.getDefaultCampusId();
                targetCampusName = campusName(campusMap, targetCampusId);
            }
            SysUser matched = null;
            String action = null;
            String reason = null;
            List<SysUser> bound = staffByWecom.get(wecomUserId);
            if (bound != null && bound.size() > 1) {
                action = "CONFLICT";
                reason = "该企微成员同时绑定了多位平台员工：" + bound.stream().map(SysUser::getName).toList();
            } else if (bound != null && bound.size() == 1) {
                matched = bound.get(0);
            } else {
                String phoneKey = normalizePhone(memberPhone);
                List<SysUser> byPhone = phoneKey.isEmpty() ? List.of() : staffByPhone.getOrDefault(phoneKey, List.of());
                if (byPhone.size() > 1) {
                    action = "CONFLICT";
                    reason = "手机号匹配到多位平台员工，需人工确认";
                } else if (byPhone.size() == 1) {
                    matched = byPhone.get(0);
                } else if (notBlank(memberName)) {
                    List<SysUser> byName = staffByName.getOrDefault(memberName, List.of());
                    if (byName.size() == 1) {
                        matched = byName.get(0);
                    } else if (byName.size() > 1) {
                        List<SysUser> narrowed = new ArrayList<>();
                        for (SysUser candidate : byName) {
                            if (targetCampusId != null && Objects.equals(candidate.getCampusId(), targetCampusId)) {
                                narrowed.add(candidate);
                            }
                        }
                        if (narrowed.size() == 1) {
                            matched = narrowed.get(0);
                        } else {
                            action = "CONFLICT";
                            reason = "姓名匹配到多位平台员工，需人工确认";
                        }
                    }
                }
            }
            if (action != null) {
                staffPlans.add(new StaffPlan(null, memberName, "", memberPhone, wecomUserId, mainDeptId,
                        targetDeptId, targetDeptName, targetCampusId, targetCampusName, action, reason,
                        memberName, memberPhone, memberPosition));
                continue;
            }
            if (matched != null) {
                matchedStaffIds.add(matched.getId());
                boolean disabled = "DISABLED".equalsIgnoreCase(safe(matched.getStatus()));
                if (disabled) {
                    staffPlans.add(new StaffPlan(matched.getId(), matched.getName(), matched.getUsername(),
                            matched.getPhone(), wecomUserId, mainDeptId, targetDeptId, targetDeptName,
                            targetCampusId, targetCampusName, "SAME", "平台账号已停用，不自动启用", memberName, memberPhone,
                            memberPosition));
                    continue;
                }
                boolean bind = !Objects.equals(safe(matched.getWecomUserId()), wecomUserId);
                boolean deptChanged = deptPlan != null && (deptPlan.id() == null
                        || !Objects.equals(matched.getDepartmentId(), deptPlan.id()));
                boolean campusChanged = nvl(config.getAutoAssignCampus()) == 1 && targetCampusId != null
                        && !Objects.equals(matched.getCampusId(), targetCampusId);
                boolean positionChanged = nvl(config.getAutoSyncPosition()) == 1 && notBlank(memberPosition)
                        && !Objects.equals(safe(matched.getTitle()), memberPosition);
                if (bind || deptChanged || campusChanged || positionChanged) {
                    List<String> changes = new ArrayList<>();
                    if (bind) changes.add("绑定企微账号");
                    if (deptChanged) changes.add("更新部门");
                    if (campusChanged) changes.add("更新校区");
                    if (positionChanged) changes.add("同步岗位");
                    action = bind ? "BIND" : "UPDATE";
                    reason = String.join("、", changes);
                } else {
                    action = "SAME";
                    reason = "与平台员工一致";
                }
                staffPlans.add(new StaffPlan(matched.getId(), matched.getName(), matched.getUsername(),
                        matched.getPhone(), wecomUserId, mainDeptId, targetDeptId, targetDeptName,
                        targetCampusId, targetCampusName, action, reason, memberName, memberPhone, memberPosition));
            } else {
                boolean autoCreate = nvl(config.getAutoCreateStaff()) == 1;
                action = autoCreate ? "CREATE" : "PENDING";
                reason = autoCreate ? "企微新增员工，将自动创建平台账号" : "企微新增员工，未开启自动创建账号";
                staffPlans.add(new StaffPlan(null, memberName, "", memberPhone, wecomUserId, mainDeptId,
                        targetDeptId, targetDeptName, targetCampusId, targetCampusName, action, reason,
                        memberName, memberPhone, memberPosition));
            }
        }
        // 平台已绑定企微账号但不在在职成员中：判断离职/禁用/不可见
        for (SysUser user : staff) {
            if (matchedStaffIds.contains(user.getId())) {
                continue;
            }
            String wecomUserId = safe(user.getWecomUserId()).trim();
            if (wecomUserId.isEmpty()) {
                continue;
            }
            if (activeWecomIds.contains(wecomUserId)) {
                continue;
            }
            Integer status = inactiveStatus.get(wecomUserId);
            if (status != null && status != 1) {
                boolean autoDisable = nvl(config.getAutoDisableOnLeave()) == 1;
                staffPlans.add(new StaffPlan(user.getId(), user.getName(), user.getUsername(), user.getPhone(),
                        wecomUserId, null, user.getDepartmentId(), "", user.getCampusId(), "",
                        "LEAVE", autoDisable ? "企微成员已禁用/退出，平台账号将自动停用并生成交接待办"
                        : "企微成员已禁用/退出，待人工处理", safe(inactiveNames.get(wecomUserId), user.getName()),
                        user.getPhone(), ""));
            } else {
                staffPlans.add(new StaffPlan(user.getId(), user.getName(), user.getUsername(), user.getPhone(),
                        wecomUserId, null, user.getDepartmentId(), "", user.getCampusId(), "",
                        "KEEP", "通讯录未返回该成员（可能不在应用可见范围），保留原账号", "", user.getPhone(), ""));
            }
        }
        List<String> warnings = new ArrayList<>();
        long conflicts = staffPlans.stream().filter(s -> "CONFLICT".equals(s.action())).count();
        long pending = staffPlans.stream().filter(s -> "PENDING".equals(s.action())).count();
        if (conflicts > 0) {
            warnings.add("有 " + conflicts + " 项员工冲突需要人工处理，自动同步不会覆盖");
        }
        if (pending > 0) {
            warnings.add("有 " + pending + " 位企微新员工未创建平台账号：如需自动创建，请在同步策略中开启「自动创建平台员工」");
        }
        if (wMembers.isEmpty()) {
            warnings.add("企微通讯录未返回在职成员：请确认应用可见范围和通讯录权限");
        }
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("wecomDeptCount", wDepts.size());
        summary.put("wecomMemberCount", wMembers.size());
        summary.put("deptCreateCount", countDept(deptPlans, "CREATE"));
        summary.put("deptUpdateCount", countDept(deptPlans, "UPDATE"));
        summary.put("deptNeedMapCount", countDept(deptPlans, "NEED_MAP"));
        summary.put("staffCreateCount", countStaff(staffPlans, "CREATE"));
        summary.put("staffBindUpdateCount", countStaff(staffPlans, "BIND") + countStaff(staffPlans, "UPDATE"));
        summary.put("staffLeaveCount", countStaff(staffPlans, "LEAVE"));
        summary.put("staffConflictCount", countStaff(staffPlans, "CONFLICT"));
        summary.put("staffPendingCount", countStaff(staffPlans, "PENDING"));
        summary.put("staffSameCount", countStaff(staffPlans, "SAME") + countStaff(staffPlans, "KEEP"));
        return new Plan(deptPlans, staffPlans, warnings, summary);
    }

    private List<Map<String, Object>> orderDepts(List<Map<String, Object>> rows) {
        Map<Long, Map<String, Object>> byId = new LinkedHashMap<>();
        for (Map<String, Object> row : rows) {
            Long id = longValue(row.get("deptId"));
            if (id != null) {
                byId.put(id, row);
            }
        }
        Map<Long, List<Map<String, Object>>> children = new LinkedHashMap<>();
        List<Map<String, Object>> roots = new ArrayList<>();
        Comparator<Map<String, Object>> comparator = Comparator
                .comparingInt((Map<String, Object> r) -> intValue(r.get("orderNo")))
                .thenComparingLong(r -> {
                    Long id = longValue(r.get("deptId"));
                    return id == null ? 0L : id;
                });
        for (Map<String, Object> row : rows) {
            Long id = longValue(row.get("deptId"));
            if (id == null) {
                continue;
            }
            Long parentId = longValue(row.get("parentId"));
            if (parentId == null || parentId <= 0 || !byId.containsKey(parentId) || parentId.equals(id)) {
                roots.add(row);
            } else {
                children.computeIfAbsent(parentId, k -> new ArrayList<>()).add(row);
            }
        }
        roots.sort(comparator);
        children.values().forEach(list -> list.sort(comparator));
        List<Map<String, Object>> ordered = new ArrayList<>();
        Set<Long> visited = new LinkedHashSet<>();
        for (Map<String, Object> root : roots) {
            appendOrderedDept(ordered, root, children, visited);
        }
        for (Map<String, Object> row : rows) {
            Long id = longValue(row.get("deptId"));
            if (id != null && !visited.contains(id)) {
                appendOrderedDept(ordered, row, children, visited);
            }
        }
        return ordered;
    }

    private void appendOrderedDept(List<Map<String, Object>> ordered, Map<String, Object> row,
                                   Map<Long, List<Map<String, Object>>> children, Set<Long> visited) {
        Long id = longValue(row.get("deptId"));
        if (id == null || !visited.add(id)) {
            return;
        }
        ordered.add(row);
        for (Map<String, Object> child : children.getOrDefault(id, List.of())) {
            appendOrderedDept(ordered, child, children, visited);
        }
    }

    private Map<String, Object> planView(Plan plan) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("summary", plan.summary());
        result.put("warnings", plan.warnings());
        List<Map<String, Object>> deptRows = new ArrayList<>();
        for (DeptPlan dept : plan.depts()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", dept.id());
            row.put("wecomDeptId", dept.wecomDeptId());
            row.put("name", dept.name());
            row.put("parentWecomId", dept.parentWecomId());
            row.put("campusId", dept.campusId());
            row.put("campusName", dept.campusName());
            row.put("action", dept.action());
            row.put("reason", dept.reason());
            deptRows.add(row);
        }
        result.put("departments", deptRows);
        List<Map<String, Object>> staffRows = new ArrayList<>();
        for (StaffPlan staff : plan.staff()) {
            staffRows.add(staffPlanView(staff));
        }
        result.put("staff", staffRows);
        result.put("conflicts", staffRows.stream()
                .filter(row -> "CONFLICT".equals(row.get("action"))).toList());
        return result;
    }

    private Map<String, Object> staffPlanView(StaffPlan staff) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("staffId", staff.staffId());
        row.put("staffName", safe(staff.staffName(), staff.memberName()));
        row.put("username", safe(staff.username()));
        row.put("phone", safe(staff.phone(), staff.memberPhone()));
        row.put("wecomUserId", safe(staff.wecomUserId()));
        row.put("memberName", safe(staff.memberName()));
        row.put("memberPhone", safe(staff.memberPhone()));
        row.put("memberPosition", safe(staff.memberPosition()));
        row.put("departmentName", safe(staff.departmentName()));
        row.put("campusId", staff.campusId());
        row.put("campusName", safe(staff.campusName()));
        row.put("action", staff.action());
        row.put("reason", safe(staff.reason()));
        return row;
    }

    private Map<String, Object> lastLogView(Long orgId) {
        SysOrgSyncLog row = logMapper.selectOne(new LambdaQueryWrapper<SysOrgSyncLog>()
                .eq(SysOrgSyncLog::getOrgId, orgId).orderByDesc(SysOrgSyncLog::getId).last("limit 1"));
        return row == null ? null : logView(row);
    }

    private Map<String, Object> logView(SysOrgSyncLog row) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", row.getId());
        view.put("syncType", safe(row.getSyncType(), "MANUAL"));
        view.put("operatorId", row.getOperatorId());
        view.put("deptCreated", nvl(row.getDeptCreated()));
        view.put("deptUpdated", nvl(row.getDeptUpdated()));
        view.put("staffCreated", nvl(row.getStaffCreated()));
        view.put("staffUpdated", nvl(row.getStaffUpdated()));
        view.put("staffDisabled", nvl(row.getStaffDisabled()));
        view.put("conflictCount", nvl(row.getConflictCount()));
        view.put("summary", safe(row.getSummary()));
        view.put("createdAt", row.getCreatedAt());
        return view;
    }

    private void createLeaveTodo(Long orgId, SysUser staff, String reason, LocalDateTime now) {
        try {
            SysUser boss = userMapper.selectOne(new LambdaQueryWrapper<SysUser>()
                    .eq(SysUser::getOrgId, orgId)
                    .eq(SysUser::getRole, "BOSS")
                    .eq(SysUser::getStatus, "ACTIVE")
                    .orderByAsc(SysUser::getId).last("limit 1"));
            Long assignee = boss == null ? null : boss.getId();
            todoService.upsertPending(orgId, staff.getCampusId(), "STAFF_LEAVE_HANDOVER",
                    "企微离职员工待交接",
                    "员工「" + safe(staff.getName()) + "」的企微成员已离职/禁用，平台账号已停用（" + safe(reason)
                            + "）。请到「角色与员工」完成离职交接，并在企微客户继承中处理其客户。",
                    "USER", staff.getId(), assignee, now.plusDays(1));
        } catch (Exception e) {
            log.warn("org sync leave todo failed org={} staff={}: {}", orgId, staff.getId(), e.getMessage());
        }
    }

    private void assertAddressBookUsable(Long orgId) {
        WecomAccessCenterService center = accessCenterProvider.getIfAvailable();
        if (center != null) {
            center.assertCapabilityUsable(orgId, "ADDRESS_BOOK");
        }
    }

    private void audit(Long orgId, String action, String detail, String reason) {
        WecomAccessCenterService center = accessCenterProvider.getIfAvailable();
        if (center == null) {
            return;
        }
        try {
            center.recordAudit(orgId, action, detail, reason);
        } catch (Exception e) {
            log.debug("org sync audit failed org={} action={}: {}", orgId, action, e.getMessage());
        }
    }

    private void recordUnifiedSync(Long orgId, Long operatorId, String summary, int success, int fail,
                                   String syncType) {
        WecomAccessCenterService center = accessCenterProvider.getIfAvailable();
        if (center == null) {
            return;
        }
        try {
            if ("SCHEDULED".equalsIgnoreCase(safe(syncType)) || "CALLBACK".equalsIgnoreCase(safe(syncType))) {
                center.recordScheduledSync(orgId, "ORG_SYNC", success, fail, "");
            } else {
                center.recordExternalSync(orgId, "ORG_SYNC", success, fail, "", operatorId);
            }
            center.markCapabilitySynced(orgId, "ADDRESS_BOOK");
            center.recordAudit(orgId, "ORG_SYNC_APPLY", summary, "组织架构同步");
        } catch (Exception e) {
            log.warn("org sync unified log failed org={}: {}", orgId, e.getMessage());
        }
    }

    private String uniqueUsername(String wecomUserId, String phone) {
        String base = safe(wecomUserId).replaceAll("[^A-Za-z0-9_.-]", "");
        if (base.isEmpty()) {
            base = normalizePhone(phone);
        }
        if (base.isEmpty()) {
            base = "wecom_user";
        }
        if (base.length() > 40) {
            base = base.substring(0, 40);
        }
        String candidate = base;
        int seq = 1;
        while (userMapper.selectCount(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getUsername, candidate)) > 0) {
            candidate = base + "_" + (++seq);
        }
        return candidate;
    }

    private String campusName(Map<Long, Campus> campusMap, Long campusId) {
        if (campusId == null) {
            return "";
        }
        Campus campus = campusMap.get(campusId);
        return campus == null ? "" : safe(campus.getName());
    }

    private String normalizePhone(String raw) {
        if (raw == null) {
            return "";
        }
        String digits = raw.replaceAll("[^0-9]", "");
        if (digits.length() == 15 && digits.startsWith("0086")) {
            digits = digits.substring(4);
        } else if (digits.length() == 13 && digits.startsWith("86")) {
            digits = digits.substring(2);
        }
        return digits;
    }

    private int countDept(List<DeptPlan> list, String action) {
        return (int) list.stream().filter(d -> action.equals(d.action())).count();
    }

    private int countStaff(List<StaffPlan> list, String action) {
        return (int) list.stream().filter(s -> action.equals(s.action())).count();
    }

    private Long longValue(Object raw) {
        if (raw == null) {
            return null;
        }
        String value = String.valueOf(raw).trim();
        if (value.isEmpty() || "null".equals(value)) {
            return null;
        }
        try {
            return Long.valueOf(value);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private int intValue(Object raw) {
        if (raw == null) {
            return 0;
        }
        try {
            return Integer.parseInt(String.valueOf(raw).trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private boolean flag(Object value, boolean fallback) {
        if (value == null) {
            return fallback;
        }
        if (value instanceof Boolean b) {
            return b;
        }
        String raw = String.valueOf(value).trim();
        if (raw.isEmpty()) {
            return fallback;
        }
        return "true".equalsIgnoreCase(raw) || "1".equals(raw) || "on".equalsIgnoreCase(raw);
    }

    private String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private String safe(String value) {
        return value == null ? "" : value;
    }

    private String safe(String value, String fallback) {
        return value == null || value.isBlank() ? (fallback == null ? "" : fallback) : value;
    }

    private boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    private int nvl(Integer value) {
        return value == null ? 0 : value;
    }

    private record DeptPlan(Long id, Long wecomDeptId, String name, Long parentWecomId, Long parentPlatformId,
                            Long campusId, String campusName, int orderNo, String action, String reason) {
    }

    private record StaffPlan(Long staffId, String staffName, String username, String phone, String wecomUserId,
                             Long wecomDeptId, Long departmentId, String departmentName, Long campusId,
                             String campusName, String action, String reason, String memberName, String memberPhone,
                             String memberPosition) {
    }

    private record Plan(List<DeptPlan> depts, List<StaffPlan> staff, List<String> warnings,
                        Map<String, Object> summary) {
    }
}
