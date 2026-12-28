package com.qiming.ai.auth;

import com.qiming.ai.common.LoginUser;
import com.qiming.ai.entity.LoginLog;
import com.qiming.ai.entity.Org;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.mapper.LoginLogMapper;
import com.qiming.ai.mapper.OrgMapper;
import com.qiming.ai.mapper.StudentMapper;
import com.qiming.ai.mapper.SysUserMapper;
import com.qiming.ai.service.ActionPermissionService;
import com.qiming.ai.service.PermissionService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 登录结果组装、令牌签发与登录日志：密码登录与 OAuth 登录共用同一套返回结构
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LoginViewService {

    private final OrgMapper orgMapper;
    private final StudentMapper studentMapper;
    private final SysUserMapper userMapper;
    private final JwtUtil jwtUtil;
    private final ActionPermissionService actionPermissionService;
    private final PermissionService permissionService;
    private final LoginLogMapper loginLogMapper;

    public Map<String, Object> userView(SysUser user, Long orgId) {
        Org org = orgMapper.selectById(orgId);
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", user.getId());
        view.put("name", user.getName());
        view.put("username", user.getUsername());
        view.put("role", user.getRole());
        view.put("roleLabel", permissionService.labelFor(orgId, user.getRole()));
        view.put("menus", permissionService.menusFor(orgId, user.getRole()));
        view.put("title", user.getTitle());
        view.put("phone", user.getPhone());
        view.put("orgId", orgId);
        view.put("ownOrgId", user.getOrgId());
        view.put("orgName", org == null ? "" : org.getName());
        view.put("platformAdmin", "PLATFORM_ADMIN".equals(user.getRole()));
        view.put("studentId", user.getStudentId());
        view.put("campusId", user.getCampusId());
        view.put("actions", actionPermissionService.actionsFor(orgId, user.getRole()));
        if (user.getStudentId() != null) {
            var student = studentMapper.selectById(user.getStudentId());
            view.put("studentName", student == null ? "" : student.getName());
        }
        return view;
    }

    public String issueToken(SysUser user) {
        int version = user.getTokenVersion() == null ? 0 : user.getTokenVersion();
        LoginUser loginUser = new LoginUser(user.getId(), user.getOrgId(), user.getName(), user.getRole());
        return jwtUtil.generate(loginUser, version);
    }

    public Map<String, Object> loginResult(SysUser user) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("token", issueToken(user));
        result.put("user", userView(user, user.getOrgId()));
        return result;
    }

    /** 递增令牌版本，使该用户此前签发的 JWT 全部失效 */
    public void bumpTokenVersion(SysUser user) {
        if (user == null || user.getId() == null) {
            return;
        }
        int next = (user.getTokenVersion() == null ? 0 : user.getTokenVersion()) + 1;
        SysUser patch = new SysUser();
        patch.setId(user.getId());
        patch.setTokenVersion(next);
        userMapper.updateById(patch);
        user.setTokenVersion(next);
    }

    public void logLogin(Long orgId, Long userId, String username, String provider,
                         boolean success, String message, HttpServletRequest request) {
        try {
            LoginLog record = new LoginLog();
            record.setOrgId(orgId);
            record.setUserId(userId);
            record.setUsername(clip(username, 64));
            record.setProvider(provider == null ? "PASSWORD" : provider);
            record.setSuccess(success ? 1 : 0);
            record.setMessage(clip(message, 300));
            record.setIp(clip(clientIp(request), 64));
            record.setUserAgent(clip(request == null ? "" : request.getHeader("User-Agent"), 300));
            record.setCreatedAt(LocalDateTime.now());
            loginLogMapper.insert(record);
        } catch (Exception e) {
            log.warn("write login log failed: {}", e.getMessage());
        }
    }

    public static String clientIp(HttpServletRequest request) {
        if (request == null) {
            return "";
        }
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        String real = request.getHeader("X-Real-IP");
        if (real != null && !real.isBlank()) {
            return real.trim();
        }
        return request.getRemoteAddr() == null ? "" : request.getRemoteAddr();
    }

    private String clip(String value, int max) {
        String text = value == null ? "" : value;
        return text.length() <= max ? text : text.substring(0, max);
    }
}
