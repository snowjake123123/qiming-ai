package com.qiming.ai.auth;

import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.UserContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class OAuthController {

    private final OAuthLoginService oauthLoginService;
    private final LoginRateLimitService loginRateLimitService;

    /** 登录页公开配置：开关默认关闭，关闭时前端隐藏对应入口 */
    @GetMapping("/login-config")
    public Result<Map<String, Object>> loginConfig(@RequestParam(required = false) String orgCode) {
        return Result.ok(oauthLoginService.publicConfig(orgCode));
    }

    @GetMapping("/oauth/wecom/authorize")
    public void wecomAuthorize(@RequestParam(required = false) String orgCode,
                               @RequestParam(required = false) String redirect,
                               @RequestParam(required = false) String scene,
                               @RequestParam(required = false) String inviteToken,
                               HttpServletRequest request,
                               HttpServletResponse response) throws IOException {
        try {
            loginRateLimitService.check("oauth_authorize", LoginViewService.clientIp(request), 30, 300);
            String url = oauthLoginService.wecomAuthorizeUrl(orgCode, redirect,
                    scene == null || scene.isBlank() ? OAuthLoginService.SCENE_LOGIN : scene,
                    null, inviteToken, request);
            response.sendRedirect(url);
        } catch (BizException e) {
            response.sendRedirect(oauthLoginService.errorRedirect(orgCode, e.getMessage()));
        }
    }

    @GetMapping("/oauth/wecom/callback")
    public void wecomCallback(@RequestParam(required = false) String code,
                              @RequestParam(required = false) String state,
                              HttpServletRequest request,
                              HttpServletResponse response) throws IOException {
        try {
            loginRateLimitService.check("oauth_callback", LoginViewService.clientIp(request), 60, 300);
            response.sendRedirect(oauthLoginService.handleWecomCallback(code, state, request));
        } catch (BizException e) {
            response.sendRedirect(oauthLoginService.errorRedirect(null, e.getMessage()));
        }
    }

    @GetMapping("/oauth/wechat/authorize")
    public void wechatAuthorize(@RequestParam(required = false) String orgCode,
                                @RequestParam(required = false) String redirect,
                                @RequestParam(required = false) String scene,
                                @RequestParam(required = false) String inviteCode,
                                @RequestParam(required = false) String inviteToken,
                                @RequestParam(required = false) String bindToken,
                                HttpServletRequest request,
                                HttpServletResponse response) throws IOException {
        try {
            loginRateLimitService.check("oauth_authorize", LoginViewService.clientIp(request), 30, 300);
            String url = oauthLoginService.wechatAuthorizeUrl(orgCode, redirect,
                    scene == null || scene.isBlank() ? OAuthLoginService.SCENE_LOGIN : scene,
                    null, inviteCode, inviteToken, bindToken, request);
            response.sendRedirect(url);
        } catch (BizException e) {
            response.sendRedirect(oauthLoginService.errorRedirect(orgCode, e.getMessage()));
        }
    }

    @GetMapping("/oauth/wechat/callback")
    public void wechatCallback(@RequestParam(required = false) String code,
                               @RequestParam(required = false) String state,
                               HttpServletRequest request,
                               HttpServletResponse response) throws IOException {
        try {
            loginRateLimitService.check("oauth_callback", LoginViewService.clientIp(request), 60, 300);
            response.sendRedirect(oauthLoginService.handleWechatCallback(code, state, request));
        } catch (BizException e) {
            response.sendRedirect(oauthLoginService.errorRedirect(null, e.getMessage()));
        }
    }

    /** 公开：家长邀请链接信息 */
    @GetMapping("/oauth/wechat/invite/{token}")
    public Result<Map<String, Object>> inviteInfo(@PathVariable String token) {
        return Result.ok(oauthLoginService.publicInviteInfo(token));
    }

    /** 公开：模板消息 / 通知里的签名绑定链接信息 */
    @GetMapping("/oauth/wechat/signed-bind/{token}")
    public Result<Map<String, Object>> signedBindInfo(@PathVariable String token) {
        return Result.ok(oauthLoginService.publicSignedBindInfo(token));
    }

    public record ExchangeRequest(String ticket) {
    }

    /** 一次性登录票据换正式 JWT */
    @PostMapping("/oauth/exchange")
    public Result<Map<String, Object>> exchange(@RequestBody ExchangeRequest request,
                                                HttpServletRequest httpRequest) {
        loginRateLimitService.check("oauth_exchange", LoginViewService.clientIp(httpRequest), 60, 300);
        return Result.ok(oauthLoginService.exchangeTicket(
                request == null ? null : request.ticket(), httpRequest));
    }

    /** 当前账号绑定状态 */
    @GetMapping("/oauth/bindings")
    public Result<Map<String, Object>> bindings() {
        return Result.ok(oauthLoginService.bindingView(UserContext.userId()));
    }

    public record BindStartRequest(String redirect) {
    }

    @PostMapping("/oauth/bind/wecom/start")
    public Result<Map<String, Object>> startBindWecom(@RequestBody(required = false) BindStartRequest request,
                                                      HttpServletRequest httpRequest) {
        String url = oauthLoginService.startBindWecom(UserContext.userId(),
                request == null ? null : request.redirect(), httpRequest);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("url", url);
        return Result.ok(result);
    }

    @PostMapping("/oauth/bind/wechat/start")
    public Result<Map<String, Object>> startBindWechat(@RequestBody(required = false) BindStartRequest request,
                                                       HttpServletRequest httpRequest) {
        String url = oauthLoginService.startBindWechat(UserContext.userId(),
                request == null ? null : request.redirect(), httpRequest);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("url", url);
        return Result.ok(result);
    }

    public record UnbindRequest(String provider) {
    }

    @PostMapping("/oauth/unbind")
    public Result<Map<String, Object>> unbind(@RequestBody UnbindRequest request) {
        return Result.ok(oauthLoginService.unbind(UserContext.userId(),
                request == null ? null : request.provider()));
    }
}
