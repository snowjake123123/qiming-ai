package com.qiming.ai.auth;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.Org;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.mapper.OrgMapper;
import com.qiming.ai.mapper.SysUserMapper;
import jakarta.servlet.http.HttpServletRequest;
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
    private final LoginViewService loginViewService;
    private final LoginRateLimitService loginRateLimitService;

    /** 校验文案写中文，避免前端直接显示英文默认提示 */
    public record LoginRequest(@NotBlank(message = "请填写账号") String username,
                               @NotBlank(message = "请填写密码") String password) {
    }

    @PostMapping("/login")
    public Result<Map<String, Object>> login(@Valid @RequestBody LoginRequest request,
                                             HttpServletRequest httpRequest) {
        loginRateLimitService.check("login", LoginViewService.clientIp(httpRequest), 20, 300);
        SysUser user = userMapper.selectOne(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getUsername, request.username()).last("limit 1"));
        if (user == null || !PasswordUtil.matches(request.password(), user.getPassword())) {
            loginViewService.logLogin(user == null ? null : user.getOrgId(),
                    user == null ? null : user.getId(), request.username(),
                    "PASSWORD", false, "账号或密码不正确", httpRequest);
            throw new BizException(401, "账号或密码不正确");
        }
        if ("DISABLED".equalsIgnoreCase(user.getStatus())) {
            loginViewService.logLogin(user.getOrgId(), user.getId(), user.getUsername(),
                    "PASSWORD", false, "账号已停用", httpRequest);
            throw new BizException(403, "该账号已被停用，请联系企业管理员");
        }
        Org org = orgMapper.selectById(user.getOrgId());
        if (org != null && "DISABLED".equalsIgnoreCase(org.getStatus())) {
            loginViewService.logLogin(user.getOrgId(), user.getId(), user.getUsername(),
                    "PASSWORD", false, "所属企业已停用", httpRequest);
            throw new BizException(403, "所属企业已停用，请联系平台管理员");
        }
        user.setLastLoginAt(LocalDateTime.now());
        userMapper.updateById(user);
        loginViewService.logLogin(user.getOrgId(), user.getId(), user.getUsername(),
                "PASSWORD", true, "账号密码登录", httpRequest);
        return Result.ok(loginViewService.loginResult(user));
    }

    @GetMapping("/me")
    public Result<Map<String, Object>> me() {
        SysUser user = userMapper.selectById(UserContext.userId());
        return Result.ok(loginViewService.userView(user, UserContext.orgId()));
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
        // 改密后旧 JWT 立即失效，同时返回新令牌保证当前会话不掉线
        loginViewService.bumpTokenVersion(user);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("updated", true);
        result.put("token", loginViewService.issueToken(user));
        return Result.ok(result);
    }
}
