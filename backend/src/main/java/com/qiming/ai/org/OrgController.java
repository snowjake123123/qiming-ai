package com.qiming.ai.org;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.auth.PasswordUtil;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.LoginUser;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.*;
import com.qiming.ai.mapper.*;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * 平台超管：企业（租户）与账号管理
 */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class OrgController {

    private final OrgMapper orgMapper;
    private final SysUserMapper userMapper;
    private final StudentMapper studentMapper;
    private final LeadMapper leadMapper;
    private final WecomConfigMapper wecomConfigMapper;
    private final WecomProviderAuthMapper wecomProviderAuthMapper;
    private final AiQuotaMapper quotaMapper;
    private final EduClassMapper classMapper;
    private final WecomConversationMapper conversationMapper;
    private final com.qiming.ai.mapper.CampusMapper campusMapper;
    private final com.qiming.ai.service.FeatureService featureService;
    private final PlatformAccessLogMapper accessLogMapper;
    private final com.qiming.ai.service.TodoService todoService;
    private final com.qiming.ai.service.ActionPermissionService actionPermissionService;
    private final com.qiming.ai.service.PermissionService permissionService;

    private void requirePlatformAdmin() {
        if (!"PLATFORM_ADMIN".equals(UserContext.get().role())) {
            throw new BizException(403, "仅平台管理员可操作");
        }
    }

    @GetMapping("/orgs")
    public Result<List<Map<String, Object>>> orgs() {
        requirePlatformAdmin();
        List<Org> orgs = orgMapper.selectList(new LambdaQueryWrapper<Org>().orderByAsc(Org::getId));
        return Result.ok(orgs.stream().map(this::orgView).toList());
    }

    public record CreateOrgRequest(String name, String code, String contactName, String contactPhone,
                                   String adminName, String adminUsername, String adminPassword,
                                   String category) {
    }

    @PostMapping("/orgs")
    @Transactional
    public Result<Map<String, Object>> create(@RequestBody CreateOrgRequest request) {
        requirePlatformAdmin();
        if (request.name() == null || request.name().isBlank()) {
            throw new BizException("请填写企业名称");
        }
        if (request.adminUsername() == null || request.adminUsername().isBlank()) {
            throw new BizException("请填写管理员账号");
        }
        String username = request.adminUsername().trim();
        if (userMapper.selectCount(new LambdaQueryWrapper<SysUser>().eq(SysUser::getUsername, username)) > 0) {
            throw new BizException("账号已被占用：" + username);
        }
        Org org = new Org();
        org.setName(request.name().trim());
        org.setCode(notBlank(request.code()) ? request.code().trim() : "ORG" + System.currentTimeMillis());
        org.setContactName(request.contactName());
        org.setContactPhone(request.contactPhone());
        org.setCategory(normalizeCategory(request.category()));
        org.setStatus("ACTIVE");
        org.setCreatedAt(LocalDateTime.now());
        orgMapper.insert(org);
        // 新机构立即初始化动作权限矩阵，否则非管理员角色会因「缺行 = 拒绝」被全部 4031
        actionPermissionService.initializeOrg(org.getId());

        // 新企业默认一个「总部」校区，校长与后续新增人员都从这里归属
        Campus headquarters = new Campus();
        headquarters.setOrgId(org.getId());
        headquarters.setName("总部");
        headquarters.setStatus("ACTIVE");
        headquarters.setSortNo(1);
        headquarters.setCreatedAt(LocalDateTime.now());
        campusMapper.insert(headquarters);

        SysUser admin = new SysUser();
        admin.setOrgId(org.getId());
        admin.setCampusId(headquarters.getId());
        admin.setName(notBlank(request.adminName()) ? request.adminName().trim() : "校长");
        admin.setUsername(username);
        admin.setPassword(PasswordUtil.encode(
                notBlank(request.adminPassword()) ? request.adminPassword() : "123456", username + "-salt"));
        admin.setRole("BOSS");
        admin.setTitle("校长");
        admin.setStatus("ACTIVE");
        admin.setCreatedAt(LocalDateTime.now());
        userMapper.insert(admin);

        AiQuota quota = new AiQuota();
        quota.setOrgId(org.getId());
        quota.setTotal(featureService.monthlyCredits(org.getId()));
        quota.setUsed(0);
        quota.setBonus(0);
        quota.setAlertStage(0);
        quota.setResetDate(LocalDate.now().plusDays(30));
        quotaMapper.insert(quota);
        // 新企业默认基础版，需要质检 / 话术库 / 测评时由平台升级套餐
        featureService.activate(org.getId(), "BASIC");

        return Result.ok(orgView(org));
    }

    public record UpdateOrgRequest(String name, String contactName, String contactPhone, String status,
                                   String category) {
    }

    @PutMapping("/orgs/{id}")
    public Result<Map<String, Object>> update(@PathVariable Long id, @RequestBody UpdateOrgRequest request) {
        requirePlatformAdmin();
        Org org = orgMapper.selectById(id);
        if (org == null) {
            throw new BizException("企业不存在");
        }
        if (notBlank(request.name())) org.setName(request.name().trim());
        if (request.contactName() != null) {
            if (request.contactName().isBlank()) {
                throw new BizException("请填写机构联系人");
            }
            org.setContactName(request.contactName().trim());
        }
        if (request.contactPhone() != null) org.setContactPhone(request.contactPhone());
        if (notBlank(request.status())) org.setStatus(request.status());
        if (notBlank(request.category())) org.setCategory(normalizeCategory(request.category()));
        if (!notBlank(org.getContactName())) {
            throw new BizException("请填写机构联系人，合同与通知需要能联系到负责人");
        }
        orgMapper.updateById(org);
        return Result.ok(orgView(org));
    }

    @GetMapping("/orgs/{id}/users")
    public Result<Map<String, Object>> users(@PathVariable Long id) {
        requirePlatformAdmin();
        Map<Long, String> campusNames = campusNames(id);
        List<Map<String, Object>> items = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getOrgId, id).orderByAsc(SysUser::getId))
                .stream().map(user -> userView(user, campusNames)).toList();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("items", items);
        result.put("campuses", campusMapper.selectList(new LambdaQueryWrapper<Campus>()
                        .eq(Campus::getOrgId, id)
                        .orderByAsc(Campus::getSortNo)
                        .orderByAsc(Campus::getId))
                .stream().map(campus -> {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("id", campus.getId());
                    item.put("name", campus.getName());
                    return item;
                }).toList());
        result.put("defaultCampusId", defaultCampusId(id));
        // 角色下拉：内置角色 + 该企业「角色与权限」中新建的自定义角色
        List<Map<String, Object>> roles = new ArrayList<>();
        for (String code : List.of("BOSS", "SALES", "TEACHER", "FINANCE")) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("code", code);
            item.put("name", permissionService.labelFor(id, code));
            item.put("custom", false);
            roles.add(item);
        }
        for (Map<String, Object> custom : permissionService.customRoles(id)) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("code", custom.get("code"));
            item.put("name", custom.get("name"));
            item.put("custom", true);
            item.put("menuCount", custom.get("menuCount"));
            roles.add(item);
        }
        result.put("roles", roles);
        return Result.ok(result);
    }

    public record CreateUserRequest(String name, String username, String password, String role,
                                    String title, String phone, Long campusId) {
    }

    @PostMapping("/orgs/{id}/users")
    public Result<Map<String, Object>> createUser(@PathVariable Long id, @RequestBody CreateUserRequest request) {
        requirePlatformAdmin();
        Org org = orgMapper.selectById(id);
        if (org == null) {
            throw new BizException("企业不存在");
        }
        if (request.username() == null || request.username().isBlank()) {
            throw new BizException("请填写登录账号");
        }
        String username = request.username().trim();
        if (userMapper.selectCount(new LambdaQueryWrapper<SysUser>().eq(SysUser::getUsername, username)) > 0) {
            throw new BizException("账号已被占用：" + username);
        }
        String role = notBlank(request.role()) ? request.role().trim().toUpperCase() : "SALES";
        if (!permissionService.roleExists(id, role)) {
            throw new BizException("角色不合法");
        }
        SysUser user = new SysUser();
        user.setOrgId(id);
        // 人员必须归属校区，平台没指定时落到该企业总部
        user.setCampusId(checkCampus(id, request.campusId()));
        user.setName(notBlank(request.name()) ? request.name().trim() : username);
        user.setUsername(username);
        user.setPassword(PasswordUtil.encode(
                notBlank(request.password()) ? request.password() : "123456", username + "-salt"));
        user.setRole(role);
        user.setTitle(notBlank(request.title()) ? request.title() : permissionService.labelFor(id, role));
        user.setPhone(request.phone());
        user.setStatus("ACTIVE");
        user.setCreatedAt(LocalDateTime.now());
        userMapper.insert(user);
        return Result.ok(userView(user, campusNames(id)));
    }

    public record UpdateUserRequest(String name, String role, String title, String phone,
                                    String password, String status, Long campusId) {
    }

    @PutMapping("/orgs/{orgId}/users/{userId}")
    public Result<Map<String, Object>> updateUser(@PathVariable Long orgId, @PathVariable Long userId,
                                                  @RequestBody UpdateUserRequest request) {
        requirePlatformAdmin();
        SysUser user = userMapper.selectById(userId);
        if (user == null || !Objects.equals(user.getOrgId(), orgId)) {
            throw new BizException("成员不存在");
        }
        if (notBlank(request.name())) user.setName(request.name().trim());
        if (notBlank(request.role())) {
            String role = request.role().trim().toUpperCase();
            if (!permissionService.roleExists(orgId, role)) {
                throw new BizException("角色不合法");
            }
            user.setRole(role);
        }
        if (request.title() != null) user.setTitle(request.title());
        if (request.phone() != null) user.setPhone(request.phone());
        if (notBlank(request.status())) user.setStatus(request.status());
        if (request.campusId() != null) {
            user.setCampusId(checkCampus(orgId, request.campusId()));
        }
        if (notBlank(request.password())) {
            user.setPassword(PasswordUtil.encode(request.password(),
                    user.getUsername() + "-salt"));
        }
        userMapper.updateById(user);
        return Result.ok(userView(user, campusNames(orgId)));
    }

    @DeleteMapping("/orgs/{orgId}/users/{userId}")
    public Result<Void> deleteUser(@PathVariable Long orgId, @PathVariable Long userId) {
        requirePlatformAdmin();
        SysUser user = userMapper.selectById(userId);
        if (user == null || !Objects.equals(user.getOrgId(), orgId)) {
            throw new BizException("成员不存在");
        }
        if (Objects.equals(user.getId(), UserContext.userId())) {
            throw new BizException("不能删除当前登录账号");
        }
        userMapper.deleteById(userId);
        return Result.ok();
    }

    /**
     * 超管切换当前操作的企业（仅影响本次请求头，不改变身份）
     */
    @GetMapping("/orgs/switchable")
    public Result<List<Map<String, Object>>> switchable() {
        LoginUser user = UserContext.get();
        if (!"PLATFORM_ADMIN".equals(user.role())) {
            return Result.ok(List.of());
        }
        return Result.ok(orgMapper.selectList(new LambdaQueryWrapper<Org>().orderByAsc(Org::getId))
                .stream().map(this::orgView).toList());
    }

    public record SwitchAccessRequest(String reason) {
    }

    /**
     * 平台管理员代企业登录：必须填写事由，写代登录记录 + 操作审计，并给该企业校长留一条站内待办
     */
    @PostMapping("/orgs/{id}/switch-access")
    @Transactional
    public Result<Map<String, Object>> switchAccess(@PathVariable Long id,
                                                    @RequestBody(required = false) SwitchAccessRequest request,
                                                    HttpServletRequest http) {
        requirePlatformAdmin();
        Org org = orgMapper.selectById(id);
        if (org == null) {
            throw new BizException("企业不存在");
        }
        String reason = request == null || request.reason() == null ? "" : request.reason().trim();
        if (reason.length() < 5) {
            throw new BizException("请填写进入该企业的事由（不少于 5 个字）");
        }
        LoginUser admin = UserContext.get();
        LocalDateTime now = LocalDateTime.now();
        PlatformAccessLog record = new PlatformAccessLog();
        record.setOrgId(id);
        record.setAdminId(admin.id());
        record.setAdminName(admin.name());
        record.setReason(reason);
        record.setIp(clientIp(http));
        record.setCreatedAt(now);
        accessLogMapper.insert(record);

        // 企业侧可见：该企业校长收到一条站内待办，说明平台管理员何时进入、为什么进入
        String timeText = now.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));
        // 默认管理员名字就是「平台管理员」，避免出现「平台管理员 平台管理员」
        String who = admin.name() == null || admin.name().isBlank() || "平台管理员".equals(admin.name())
                ? "平台管理员" : "平台管理员 " + admin.name();
        String content = who + "于 " + timeText + " 进入企业，事由：" + reason;
        int notified = 0;
        List<SysUser> bosses = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getOrgId, id)
                .eq(SysUser::getRole, "BOSS")
                .eq(SysUser::getStatus, "ACTIVE"));
        for (SysUser boss : bosses) {
            todoService.create(id, boss.getCampusId(), "PLATFORM_ACCESS",
                    "平台管理员进入企业：" + timeText, content,
                    "PLATFORM_ACCESS", record.getId(), boss.getId(), now.plusDays(3));
            notified++;
        }
        // 操作审计的 detail 带上事由，普通审计日志里也能看到为什么进入
        http.setAttribute(com.qiming.ai.config.OperationLogInterceptor.AUDIT_DETAIL_ATTR, content);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("accessLogId", record.getId());
        result.put("orgId", id);
        result.put("orgName", org.getName());
        result.put("reason", reason);
        result.put("notified", notified);
        result.put("createdAt", now);
        return Result.ok(result);
    }

    /**
     * 代登录记录：最近 N 条，企业 / 管理员 / 事由 / 时间
     */
    @GetMapping("/orgs/access-logs")
    public Result<List<Map<String, Object>>> accessLogs(@RequestParam(defaultValue = "20") Integer limit) {
        requirePlatformAdmin();
        int size = limit == null ? 20 : Math.min(Math.max(limit, 1), 100);
        List<PlatformAccessLog> logs = accessLogMapper.selectList(new LambdaQueryWrapper<PlatformAccessLog>()
                .orderByDesc(PlatformAccessLog::getId)
                .last("limit " + size));
        Map<Long, String> orgNames = new LinkedHashMap<>();
        for (Org org : orgMapper.selectList(null)) {
            orgNames.put(org.getId(), org.getName());
        }
        List<Map<String, Object>> items = new ArrayList<>();
        for (PlatformAccessLog log : logs) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", log.getId());
            row.put("orgId", log.getOrgId());
            row.put("orgName", orgNames.getOrDefault(log.getOrgId(), "企业#" + log.getOrgId()));
            row.put("adminId", log.getAdminId());
            row.put("adminName", log.getAdminName() == null ? "" : log.getAdminName());
            row.put("reason", log.getReason());
            row.put("ip", log.getIp());
            row.put("createdAt", log.getCreatedAt());
            items.add(row);
        }
        return Result.ok(items);
    }

    private String clientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        String real = request.getHeader("X-Real-IP");
        return real != null && !real.isBlank() ? real.trim() : request.getRemoteAddr();
    }

    private Map<String, Object> orgView(Org org) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", org.getId());
        view.put("name", org.getName());
        view.put("code", org.getCode() == null ? "" : org.getCode());
        view.put("contactName", org.getContactName() == null ? "" : org.getContactName());
        view.put("contactPhone", org.getContactPhone() == null ? "" : org.getContactPhone());
        view.put("category", org.getCategory() == null || org.getCategory().isBlank()
                ? "ENGLISH" : org.getCategory());
        view.put("categoryName", com.qiming.ai.common.SubjectProfile.of(org.getCategory()).name());
        view.put("status", org.getStatus() == null ? "ACTIVE" : org.getStatus());
        view.put("createdAt", org.getCreatedAt());
        view.put("userCount", userMapper.selectCount(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getOrgId, org.getId())));
        view.put("studentCount", studentMapper.selectCount(new LambdaQueryWrapper<Student>()
                .eq(Student::getOrgId, org.getId())));
        view.put("leadCount", leadMapper.selectCount(new LambdaQueryWrapper<Lead>()
                .eq(Lead::getOrgId, org.getId())));
        view.put("conversationCount", conversationMapper.selectCount(
                new LambdaQueryWrapper<WecomConversation>()
                        .eq(WecomConversation::getOrgId, org.getId())));
        WecomConfig wecomConfig = wecomConfigMapper.selectOne(new LambdaQueryWrapper<WecomConfig>()
                .eq(WecomConfig::getOrgId, org.getId())
                .last("limit 1"));
        String accessMode = wecomConfig != null && "PROVIDER".equalsIgnoreCase(wecomConfig.getAccessMode())
                ? "PROVIDER" : "SELF";
        WecomProviderAuth providerAuth = wecomProviderAuthMapper.selectOne(new LambdaQueryWrapper<WecomProviderAuth>()
                .eq(WecomProviderAuth::getOrgId, org.getId())
                .orderByDesc(WecomProviderAuth::getId)
                .last("limit 1"));
        String authStatus = providerAuth == null || !notBlank(providerAuth.getStatus())
                ? "NONE" : providerAuth.getStatus().trim().toUpperCase();
        boolean providerAuthorized = "ACTIVE".equals(authStatus);
        boolean wecomConfigured = providerAuthorized
                || (wecomConfig != null && notBlank(wecomConfig.getCorpId()));
        view.put("wecomConfigured", wecomConfigured);
        view.put("accessMode", accessMode);
        view.put("accessLabel", "PROVIDER".equals(accessMode) ? "服务商代管" : "自营");
        view.put("providerAuthStatus", authStatus);
        view.put("providerAuthStatusLabel", switch (authStatus) {
            case "ACTIVE" -> "已授权 ACTIVE";
            case "CANCELED" -> "已取消授权 CANCELED";
            case "DISABLED" -> "已停用 DISABLED";
            case "PENDING" -> "待绑定机构 PENDING";
            case "REAUTH_REQUIRED" -> "需重新授权 REAUTH_REQUIRED";
            default -> "未授权";
        });
        view.put("providerAuthorized", providerAuthorized);
        view.put("authorizedCorpName", providerAuth == null || providerAuth.getCorpName() == null
                ? "" : providerAuth.getCorpName());
        view.put("authorizedCorpId", providerAuth == null || providerAuth.getAuthorizedCorpId() == null
                ? "" : providerAuth.getAuthorizedCorpId());
        view.put("providerCleanupStatus", providerAuth == null || providerAuth.getCleanupStatus() == null
                ? "" : providerAuth.getCleanupStatus());
        AiQuota quota = quotaMapper.selectOne(new LambdaQueryWrapper<AiQuota>()
                .eq(AiQuota::getOrgId, org.getId()).last("limit 1"));
        int total = quota == null ? 0 : (quota.getTotal() == null ? 0 : quota.getTotal());
        int bonus = quota == null ? 0 : (quota.getBonus() == null ? 0 : quota.getBonus());
        int used = quota == null ? 0 : (quota.getUsed() == null ? 0 : quota.getUsed());
        view.put("aiUsed", used);
        view.put("aiTotal", total + bonus);
        view.put("aiRemaining", Math.max(0, total + bonus - used));
        com.qiming.ai.service.FeatureService.Plan plan = featureService.planOf(org.getId());
        view.put("packageCode", plan.code());
        view.put("packageName", plan.label());
        return view;
    }

    private Map<String, Object> userView(SysUser user, Map<Long, String> campusNames) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", user.getId());
        view.put("orgId", user.getOrgId());
        view.put("name", user.getName());
        view.put("username", user.getUsername());
        view.put("role", user.getRole());
        view.put("roleName", permissionService.labelFor(user.getOrgId(), user.getRole()));
        view.put("title", user.getTitle());
        view.put("phone", user.getPhone());
        view.put("status", user.getStatus() == null ? "ACTIVE" : user.getStatus());
        view.put("campusId", user.getCampusId());
        view.put("campusName", user.getCampusId() == null ? "总部"
                : campusNames.getOrDefault(user.getCampusId(), "总部"));
        view.put("lastLoginAt", user.getLastLoginAt());
        view.put("createdAt", user.getCreatedAt());
        return view;
    }

    private Map<Long, String> campusNames(Long orgId) {
        Map<Long, String> names = new LinkedHashMap<>();
        for (Campus campus : campusMapper.selectList(new LambdaQueryWrapper<Campus>()
                .eq(Campus::getOrgId, orgId))) {
            names.put(campus.getId(), campus.getName());
        }
        return names;
    }

    /**
     * 人员所属校区校验：没传就落到总部，传了必须是该企业自己的校区
     */
    private Long checkCampus(Long orgId, Long campusId) {
        if (campusId == null) {
            return defaultCampusId(orgId);
        }
        Campus campus = campusMapper.selectById(campusId);
        if (campus == null || !Objects.equals(campus.getOrgId(), orgId)) {
            throw new BizException("校区不存在");
        }
        return campusId;
    }

    private Long defaultCampusId(Long orgId) {
        Campus campus = campusMapper.selectOne(new LambdaQueryWrapper<Campus>()
                .eq(Campus::getOrgId, orgId)
                .eq(Campus::getStatus, "ACTIVE")
                .orderByAsc(Campus::getSortNo)
                .orderByAsc(Campus::getId)
                .last("limit 1"));
        return campus == null ? null : campus.getId();
    }

    private String roleTitle(String role) {
        return switch (role == null ? "" : role) {
            case "BOSS" -> "校长";
            case "TEACHER" -> "老师";
            case "FINANCE" -> "财务";
            default -> "招生顾问";
        };
    }

    private boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    /**
     * 机构培训品类：未知值回退英语，避免前端传错导致学科画像为空
     */
    private String normalizeCategory(String category) {
        if (category == null || category.isBlank()) {
            return "ENGLISH";
        }
        String value = category.trim().toUpperCase();
        return com.qiming.ai.common.SubjectProfile.exists(value) ? value : "ENGLISH";
    }
}
