package com.qiming.ai.controller;

import com.qiming.ai.auth.OAuthLoginService;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.UserContext;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/**
 * 学员档案 → 家长微信绑定：老师生成一次性邀请（二维码/链接/6 位绑定码）、撤销、解绑
 */
@RestController
@RequestMapping("/api/students/{studentId}/wechat-bind")
@RequiredArgsConstructor
public class StudentWechatBindController {

    private final OAuthLoginService oauthLoginService;

    @GetMapping
    public Result<Map<String, Object>> status(@PathVariable Long studentId) {
        requireStaff();
        return Result.ok(oauthLoginService.inviteStatus(UserContext.orgId(), studentId));
    }

    @PostMapping("/invite")
    public Result<Map<String, Object>> createInvite(@PathVariable Long studentId) {
        requireStaff();
        return Result.ok(oauthLoginService.createInvite(UserContext.orgId(), studentId, UserContext.userId()));
    }

    @DeleteMapping("/invite")
    public Result<Map<String, Object>> revokeInvite(@PathVariable Long studentId) {
        requireStaff();
        return Result.ok(oauthLoginService.revokeInvite(UserContext.orgId(), studentId));
    }

    @DeleteMapping
    public Result<Map<String, Object>> unbind(@PathVariable Long studentId) {
        requireStaff();
        return Result.ok(oauthLoginService.unbindStudentWechat(UserContext.orgId(), studentId));
    }

    /** 模板消息 / 通知用的签名绑定链接（7 天有效，无状态签名） */
    @GetMapping("/signed-link")
    public Result<Map<String, Object>> signedLink(@PathVariable Long studentId) {
        requireStaff();
        String url = oauthLoginService.signedBindUrl(UserContext.orgId(), studentId, "/m/child/notices");
        return Result.ok(java.util.Map.of("url", url));
    }

    private void requireStaff() {
        String role = UserContext.get().role();
        if (!"BOSS".equals(role) && !"PLATFORM_ADMIN".equals(role)
                && !"TEACHER".equals(role) && !"SALES".equals(role)) {
            throw new BizException(403, "当前角色无权管理家长微信绑定");
        }
    }
}
