package com.qiming.ai.auth;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.LoginUser;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.Org;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.mapper.OrgMapper;
import com.qiming.ai.mapper.StudentMapper;
import com.qiming.ai.mapper.SysUserMapper;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController {

    private final SysUserMapper userMapper;
    private final OrgMapper orgMapper;
    private final StudentMapper studentMapper;
    private final JwtUtil jwtUtil;
    private final com.qiming.ai.service.ActionPermissionService actionPermissionService;
    private final com.qiming.ai.service.PermissionService permissionService;

    /** 校验文案写中文，避免前端直接显示英文默认提示 */
    public record LoginRequest(@NotBlank(message = "请填写账号") String username,
                               @NotBlank(message = "请填写密码") String password) {
    }

    @PostMapping("/login")
    public Result<Map<String, Object>> login(@Valid @RequestBody LoginRequest request) {
        SysUser user = userMapper.selectOne(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getUsername, request.username()).last("limit 1"));
        if (user == null || !PasswordUtil.matches(request.password(), user.getPassword())) {
            throw new BizException(401, "账号或密码不正确");
        }
        if ("DISABLED".equalsIgnoreCase(user.getStatus())) {
            throw new BizException(403, "该账号已被停用，请联系企业管理员");
        }
        Org org = orgMapper.selectById(user.getOrgId());
        if (org != null && "DISABLED".equalsIgnoreCase(org.getStatus())) {
            throw new BizException(403, "所属企业已停用，请联系平台管理员");
        }
        user.setLastLoginAt(LocalDateTime.now());
        userMapper.updateById(user);

        LoginUser loginUser = new LoginUser(user.getId(), user.getOrgId(), user.getName(), user.getRole());
        String token = jwtUtil.generate(loginUser);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("token", token);
        result.put("user", toUserView(user));
        return Result.ok(result);
    }

    @GetMapping("/me")
    public Result<Map<String, Object>> me() {
        SysUser user = userMapper.selectById(UserContext.userId());
        return Result.ok(toUserView(user, UserContext.orgId()));
    }

    public record PasswordRequest(String oldPassword, String newPassword) {
    }

    @PostMapping("/password")
    public Result<Map<String, Object>> changePassword(@RequestBody PasswordRequest request) {
        if (request.newPassword() == null || request.newPassword().length() < 6) {
            throw new BizException("新密码至少 6 位");
        }
        SysUser user = userMapper.selectById(UserContext.userId());
        if (user == null) {
            throw new BizException(401, "账号不存在");
        }
        if (!PasswordUtil.matches(request.oldPassword(), user.getPassword())) {
            throw new BizException("原密码不正确");
        }
        user.setPassword(PasswordUtil.encode(request.newPassword(), user.getUsername() + "-salt"));
        userMapper.updateById(user);
        return Result.ok(Map.of("updated", true));
    }

    private Map<String, Object> toUserView(SysUser user) {
        return toUserView(user, user.getOrgId());
    }

    private Map<String, Object> toUserView(SysUser user, Long orgId) {
        Org org = orgMapper.selectById(orgId);
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", user.getId());
        view.put("name", user.getName());
        view.put("username", user.getUsername());
        view.put("role", user.getRole());
        view.put("roleLabel", permissionService.labelFor(orgId, user.getRole()));
        // 菜单可见性唯一来源：角色与权限里勾选的菜单（校长/平台管理员全量）
        view.put("menus", permissionService.menusFor(orgId, user.getRole()));
        view.put("title", user.getTitle());
        view.put("phone", user.getPhone());
        view.put("orgId", orgId);
        view.put("ownOrgId", user.getOrgId());
        view.put("orgName", org == null ? "" : org.getName());
        view.put("platformAdmin", "PLATFORM_ADMIN".equals(user.getRole()));
        view.put("studentId", user.getStudentId());
        // 员工所属校区：无「跨校区看数」时前端校区下拉默认锁定在这里，不提供「全部校区」
        view.put("campusId", user.getCampusId());
        // 操作级权限：前端按钮显隐只做展示，后端 @RequireAction 才是唯一事实源
        view.put("actions", actionPermissionService.actionsFor(orgId, user.getRole()));
        if (user.getStudentId() != null) {
            var student = studentMapper.selectById(user.getStudentId());
            view.put("studentName", student == null ? "" : student.getName());
        }
        return view;
    }
}
