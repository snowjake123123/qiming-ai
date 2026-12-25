package com.qiming.ai.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.qiming.ai.auth.PasswordUtil;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.CampusContext;
import com.qiming.ai.common.RequireAction;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.service.ActionPermissionService;
import com.qiming.ai.service.PermissionService;
import com.qiming.ai.entity.Campus;
import com.qiming.ai.entity.SysDepartment;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.mapper.SysDepartmentMapper;
import com.qiming.ai.mapper.SysUserMapper;
import com.qiming.ai.service.CampusService;
import com.qiming.ai.service.HandoverService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * 角色与员工：校长 / 平台管理员维护本机构的人员并分配角色（内置角色 + 「角色与权限」新建的自定义角色），
 * 人员必须归属到某个校区。企业原有人员统一在总部，各校区在「角色与员工」里维护自己的员工。
 */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class StaffController {

    /** 可维护的岗位：校长、招生顾问、老师 */
    private static final List<String> ROLES = List.of("BOSS", "SALES", "TEACHER", "FINANCE");

    private final SysUserMapper userMapper;
    private final SysDepartmentMapper departmentMapper;
    private final CampusService campusService;
    private final ScopeService scopeService;
    private final ActionPermissionService actionPermissionService;
    private final PermissionService permissionService;
    private final HandoverService handoverService;

    public record StaffRequest(String name, String username, String password, String role, String title,
                               String phone, Long campusId, Long departmentId, String status,
                               String wecomUserId, String wecomQrUrl) {
    }

    @GetMapping("/staff")
    public Result<Map<String, Object>> list(@RequestParam(required = false) Long campusId,
                                            @RequestParam(required = false) String role,
                                            @RequestParam(required = false) Long departmentId,
                                            @RequestParam(required = false) String keyword) {
        requireManager();
        Long orgId = UserContext.orgId();
        campusService.ensureHeadquarters(orgId);
        List<Campus> campuses = campusService.list(orgId);
        Map<Long, String> campusNames = campuses.stream()
                .collect(Collectors.toMap(Campus::getId, Campus::getName));
        Long locked = lockedCampusId(orgId);
        Long scope = locked != null ? locked : (campusId != null ? campusId : CampusContext.get());

        LambdaQueryWrapper<SysUser> query = new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getOrgId, orgId)
                .ne(SysUser::getRole, "PARENT")
                // 平台管理员属于平台侧账号，不混进机构员工列表
                .ne(SysUser::getRole, "PLATFORM_ADMIN");
        if (scope != null) {
            query.eq(SysUser::getCampusId, scope);
        }
        if (role != null && !role.isBlank() && !"ALL".equalsIgnoreCase(role)) {
            query.eq(SysUser::getRole, role.trim().toUpperCase());
        }
        if (departmentId != null && departmentId > 0) {
            query.eq(SysUser::getDepartmentId, departmentId);
        }
        if (keyword != null && !keyword.isBlank()) {
            query.and(w -> w.like(SysUser::getName, keyword)
                    .or().like(SysUser::getUsername, keyword)
                    .or().like(SysUser::getPhone, keyword));
        }
        query.orderByAsc(SysUser::getCampusId).orderByAsc(SysUser::getId);

        List<Map<String, Object>> items = userMapper.selectList(query).stream()
                .map(user -> view(user, campusNames))
                .toList();

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("items", items);
        result.put("campuses", campuses.stream().map(c -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", c.getId());
            item.put("name", c.getName());
            item.put("status", c.getStatus());
            return item;
        }).toList());
        result.put("currentCampusId", CampusContext.get());
        result.put("defaultCampusId", campusService.defaultCampusId(orgId));
        result.put("roles", roleOptions(orgId));
        result.put("summary", summary(orgId, campuses));
        return Result.ok(result);
    }

    /**
     * 新增员工：默认落到当前校区（校长在系统设置里就是自己的校区），平台管理员可指定校区
     */
    @RequireAction("staff.create")
    @PostMapping("/staff")
    public Result<Map<String, Object>> create(@RequestBody StaffRequest request) {
        requireManager();
        Long orgId = UserContext.orgId();
        String name = request.name() == null ? "" : request.name().trim();
        if (name.isEmpty()) {
            throw new BizException("请填写姓名");
        }
        String username = request.username() == null ? "" : request.username().trim();
        if (username.isEmpty()) {
            throw new BizException("请填写登录账号");
        }
        if (userMapper.selectCount(new LambdaQueryWrapper<SysUser>().eq(SysUser::getUsername, username)) > 0) {
            throw new BizException("账号已被占用：" + username);
        }
        String role = normalizeRole(orgId, request.role());
        Long locked = lockedCampusId(orgId);
        Long campusId = resolveCampus(orgId, locked != null ? locked : request.campusId(), null);

        SysUser user = new SysUser();
        user.setOrgId(orgId);
        user.setCampusId(campusId);
        user.setName(name);
        user.setUsername(username);
        user.setPassword(PasswordUtil.encode(
                request.password() == null || request.password().isBlank() ? "123456" : request.password(),
                username + "-salt"));
        user.setRole(role);
        user.setTitle(request.title() == null || request.title().isBlank() ? roleTitle(orgId, role) : request.title().trim());
        user.setPhone(request.phone());
        user.setWecomUserId(request.wecomUserId() == null ? "" : request.wecomUserId().trim());
        user.setWecomQrUrl(request.wecomQrUrl() == null ? "" : request.wecomQrUrl().trim());
        user.setDepartmentId(resolveDepartmentId(orgId, request.departmentId()));
        user.setStatus("ACTIVE");
        user.setCreatedAt(LocalDateTime.now());
        userMapper.insert(user);
        return Result.ok(view(user, campusNames(orgId)));
    }

    @RequireAction("staff.role")
    @PutMapping("/staff/{id}")
    public Result<Map<String, Object>> update(@PathVariable Long id, @RequestBody StaffRequest request) {
        requireManager();
        Long orgId = UserContext.orgId();
        SysUser user = requireStaff(orgId, id);
        checkSameCampus(orgId, user);
        boolean self = Objects.equals(user.getId(), UserContext.userId());

        if (request.name() != null && !request.name().isBlank()) {
            user.setName(request.name().trim());
        }
        if (request.role() != null && !request.role().isBlank()) {
            String role = normalizeRole(orgId, request.role());
            if (self && !role.equals(user.getRole())) {
                throw new BizException("不能修改自己的角色，请让其他校长或平台管理员操作");
            }
            user.setRole(role);
        }
        if (request.title() != null) {
            user.setTitle(request.title());
        }
        if (request.phone() != null) {
            user.setPhone(request.phone());
        }
        if (request.wecomUserId() != null) {
            String wecomUserId = request.wecomUserId().trim();
            if (wecomUserId.length() > 64) {
                throw new BizException("企业微信成员账号最多 64 个字符");
            }
            user.setWecomUserId(wecomUserId);
        }
        if (request.wecomQrUrl() != null) {
            String wecomQrUrl = request.wecomQrUrl().trim();
            if (wecomQrUrl.length() > 500) {
                throw new BizException("名片二维码地址最多 500 个字符");
            }
            user.setWecomQrUrl(wecomQrUrl);
        }
        if (request.status() != null && !request.status().isBlank()) {
            String status = "ACTIVE".equalsIgnoreCase(request.status()) ? "ACTIVE" : "DISABLED";
            if (self && "DISABLED".equals(status)) {
                throw new BizException("不能停用自己的账号");
            }
            if ("ACTIVE".equals(status) && user.getHandoverToId() != null) {
                throw new BizException("该账号已完成离职交接，不能直接重新启用；如需恢复请新建账号");
            }
            user.setStatus(status);
        }
        if (request.campusId() != null) {
            Long locked = lockedCampusId(orgId);
            if (locked != null && !Objects.equals(locked, request.campusId())) {
                throw new BizException(403, "只能维护本校区的员工");
            }
            user.setCampusId(resolveCampus(orgId, request.campusId(), user.getCampusId()));
        }
        if (request.departmentId() != null) {
            user.setDepartmentId(resolveDepartmentId(orgId, request.departmentId()));
        }
        if (request.password() != null && !request.password().isBlank()) {
            user.setPassword(PasswordUtil.encode(request.password(), user.getUsername() + "-salt"));
        }
        userMapper.updateById(user);
        // updateById 默认忽略 null，清空部门归属时需显式置空
        if (request.departmentId() != null && user.getDepartmentId() == null) {
            userMapper.update(null, new LambdaUpdateWrapper<SysUser>()
                    .eq(SysUser::getId, user.getId())
                    .set(SysUser::getDepartmentId, null));
        }
        return Result.ok(view(user, campusNames(orgId)));
    }

    @RequireAction("staff.role")
    @DeleteMapping("/staff/{id}")
    public Result<Map<String, Object>> delete(@PathVariable Long id) {
        requireManager();
        Long orgId = UserContext.orgId();
        SysUser user = requireStaff(orgId, id);
        if (Objects.equals(user.getId(), UserContext.userId())) {
            throw new BizException("不能删除当前登录账号");
        }
        checkSameCampus(orgId, user);
        if ("BOSS".equals(user.getRole())) {
            long bosses = userMapper.selectCount(new LambdaQueryWrapper<SysUser>()
                    .eq(SysUser::getOrgId, orgId)
                    .eq(SysUser::getRole, "BOSS"));
            if (bosses <= 1) {
                throw new BizException("至少保留一个校长账号");
            }
        }
        userMapper.deleteById(id);
        return Result.ok(Map.of("deleted", true));
    }

    /**
     * 离职交接预览：先看这个人名下有线索、学员、班级、试听与待办各多少
     */
    @GetMapping("/staff/{id}/handover-preview")
    public Result<Map<String, Object>> handoverPreview(@PathVariable Long id) {
        requireManager();
        Long orgId = UserContext.orgId();
        SysUser user = requireStaff(orgId, id);
        checkSameCampus(orgId, user);
        return Result.ok(handoverService.preview(orgId, id));
    }

    /**
     * 离职交接：选一个接收人，把勾选范围的数据整体转过去，并停用原账号
     */
    @PostMapping("/staff/{id}/handover")
    public Result<Map<String, Object>> handover(@PathVariable Long id,
                                                @RequestBody(required = false) Map<String, Object> body) {
        requireManager();
        Long orgId = UserContext.orgId();
        SysUser user = requireStaff(orgId, id);
        checkSameCampus(orgId, user);
        return Result.ok(handoverService.execute(orgId, UserContext.userId(), id, body));
    }

    @GetMapping("/staff/handovers")
    public Result<List<Map<String, Object>>> handovers() {
        requireManager();
        return Result.ok(handoverService.history(UserContext.orgId()));
    }

    private Map<String, Object> summary(Long orgId, List<Campus> campuses) {        List<SysUser> staff = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getOrgId, orgId)
                .ne(SysUser::getRole, "PARENT")
                .ne(SysUser::getRole, "PLATFORM_ADMIN"));
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("total", staff.size());
        for (String role : ROLES) {
            summary.put(role, staff.stream().filter(u -> role.equals(u.getRole())).count());
        }
        List<Map<String, Object>> campusCounts = new ArrayList<>();
        for (Campus campus : campuses) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("campusId", campus.getId());
            row.put("campusName", campus.getName());
            row.put("count", staff.stream().filter(u -> Objects.equals(u.getCampusId(), campus.getId())).count());
            campusCounts.add(row);
        }
        summary.put("campusCounts", campusCounts);
        return summary;
    }

    private List<Map<String, Object>> roleOptions(Long orgId) {
        List<Map<String, Object>> roles = new ArrayList<>();
        roles.add(roleOption("BOSS", "校长", "查看全机构与各校区数据、分配线索、维护校区与员工"));
        roles.add(roleOption("SALES", "招生顾问", "线索公海认领跟进、渠道活码、营销数据与转化"));
        roles.add(roleOption("TEACHER", "老师", "只看自己带的班级与学员，备课、打卡、课后反馈"));
        // 财务：报表与月结只读，赠课撤销 / 合同变更按后端白名单参与审批
        roles.add(roleOption("FINANCE", "财务", "查看报表与月结快照、参与赠课撤销与合同变更审批"));
        for (Map<String, Object> custom : permissionService.customRoles(orgId)) {
            String code = String.valueOf(custom.get("code"));
            String name = String.valueOf(custom.getOrDefault("name", code));
            Object count = custom.get("menuCount");
            roles.add(roleOption(code, name, "自定义角色 · 可见 " + (count == null ? 0 : count) + " 个菜单（在「系统设置 · 角色与权限」维护）"));
        }
        return roles;
    }

    private Map<String, Object> roleOption(String code, String name, String desc) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("code", code);
        item.put("name", name);
        item.put("desc", desc);
        return item;
    }

    private Map<String, Object> view(SysUser user, Map<Long, String> campusNames) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", user.getId());
        view.put("name", user.getName());
        view.put("username", user.getUsername());
        view.put("role", user.getRole());
        view.put("roleName", permissionService.labelFor(user.getOrgId(), user.getRole()));
        view.put("title", user.getTitle());
        view.put("phone", user.getPhone());
        view.put("wecomUserId", user.getWecomUserId() == null ? "" : user.getWecomUserId());
        view.put("wecomQrUrl", user.getWecomQrUrl() == null ? "" : user.getWecomQrUrl());
        view.put("status", user.getStatus() == null ? "ACTIVE" : user.getStatus());
        view.put("campusId", user.getCampusId());
        view.put("campusName", user.getCampusId() == null ? "总部"
                : campusNames.getOrDefault(user.getCampusId(), "总部"));
        view.put("departmentId", user.getDepartmentId());
        SysDepartment dept = user.getDepartmentId() == null ? null : departmentMapper.selectById(user.getDepartmentId());
        view.put("departmentName", dept == null ? "" : dept.getName());
        view.put("lastLoginAt", user.getLastLoginAt());
        view.put("handoverToId", user.getHandoverToId());
        view.put("handoverAt", user.getHandoverAt());
        view.put("createdAt", user.getCreatedAt());
        return view;
    }

    private Long resolveDepartmentId(Long orgId, Long departmentId) {
        if (departmentId == null || departmentId <= 0) {
            return null;
        }
        SysDepartment dept = departmentMapper.selectOne(new LambdaQueryWrapper<SysDepartment>()
                .eq(SysDepartment::getOrgId, orgId)
                .eq(SysDepartment::getId, departmentId)
                .last("limit 1"));
        if (dept == null) {
            throw new BizException("部门不存在或不属于当前机构");
        }
        return dept.getId();
    }

    private Map<Long, String> campusNames(Long orgId) {
        return campusService.list(orgId).stream()
                .collect(Collectors.toMap(Campus::getId, Campus::getName, (a, b) -> a));
    }

    private SysUser requireStaff(Long orgId, Long id) {
        SysUser user = userMapper.selectById(id);
        if (user == null || !Objects.equals(user.getOrgId(), orgId)) {
            throw new BizException("员工不存在");
        }
        if ("PARENT".equals(user.getRole())) {
            throw new BizException("家长账号不在员工管理里维护");
        }
        // 平台管理员账号由平台侧维护，机构里不允许编辑、停用、交接或删除
        if ("PLATFORM_ADMIN".equals(user.getRole())) {
            throw new BizException(403, "平台管理员账号不在机构员工里维护");
        }
        return user;
    }

    /**
     * 人员必须归属校区：优先请求里的校区，其次当前切换的校区，最后落到默认校区（总部）
     */
    private Long resolveCampus(Long orgId, Long requestCampus, Long fallback) {
        Long campusId = requestCampus != null ? requestCampus : fallback;
        if (campusId == null) {
            Long selected = CampusContext.get();
            if (selected != null && campusService.belongs(orgId, selected)) {
                campusId = selected;
            }
        }
        if (campusId == null) {
            campusId = campusService.ensureHeadquarters(orgId);
        }
        if (campusId == null || campusId <= 0 || !campusService.belongs(orgId, campusId)) {
            throw new BizException("请选择员工所属校区");
        }
        return campusId;
    }

    private String normalizeRole(Long orgId, String role) {
        String value = role == null ? "" : role.trim().toUpperCase();
        if (value.isEmpty() || !permissionService.roleExists(orgId, value)) {
            throw new BizException("角色不合法，可选：校长、招生顾问、老师、财务或已创建的自定义角色");
        }
        return value;
    }

    private String roleTitle(Long orgId, String role) {
        String label = permissionService.labelFor(orgId, role);
        return label == null || label.isBlank() ? "员工" : label;
    }

    /**
     * 校区校长只能维护本校区的人；总部校长与平台管理员不限
     */
    private void checkSameCampus(Long orgId, SysUser target) {
        Long locked = lockedCampusId(orgId);
        if (locked != null && target.getCampusId() != null && !Objects.equals(locked, target.getCampusId())) {
            throw new BizException(403, "只能维护本校区的员工");
        }
    }

    /**
     * 非总部校长锁定自己的校区，返回 null 表示不限
     */
    private Long lockedCampusId(Long orgId) {
        if (scopeService.isPlatformAdmin()) {
            return null;
        }
        SysUser self = userMapper.selectById(UserContext.userId());
        if (self == null || self.getCampusId() == null) {
            return null;
        }
        for (Campus campus : campusService.list(orgId)) {
            if (Objects.equals(campus.getId(), self.getCampusId())) {
                return "总部".equals(campus.getName()) ? null : self.getCampusId();
            }
        }
        return null;
    }

    private void requireManager() {
        if (actionPermissionService.passThroughLegacy()) {
            return;
        }
        if (!scopeService.isBoss() && !scopeService.isPlatformAdmin()
                && !scopeService.hasMenu("/pc/staff")) {
            throw actionPermissionService.legacyDenied("维护员工");
        }
    }
}
