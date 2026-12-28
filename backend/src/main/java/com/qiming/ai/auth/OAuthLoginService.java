package com.qiming.ai.auth;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.entity.OAuthBindInvite;
import com.qiming.ai.entity.OAuthBinding;
import com.qiming.ai.entity.OAuthLoginTicket;
import com.qiming.ai.entity.OAuthState;
import com.qiming.ai.entity.Org;
import com.qiming.ai.entity.Student;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.entity.SysWechatMpConfig;
import com.qiming.ai.entity.WecomConfig;
import com.qiming.ai.mapper.OAuthBindInviteMapper;
import com.qiming.ai.mapper.OAuthBindingMapper;
import com.qiming.ai.mapper.OAuthLoginTicketMapper;
import com.qiming.ai.mapper.OAuthStateMapper;
import com.qiming.ai.mapper.OrgMapper;
import com.qiming.ai.mapper.StudentMapper;
import com.qiming.ai.mapper.SysUserMapper;
import com.qiming.ai.service.MessageService;
import com.qiming.ai.service.ParentAccountService;
import com.qiming.ai.service.QrCodeService;
import com.qiming.ai.service.SettingService;
import com.qiming.ai.service.WechatMpService;
import com.qiming.ai.wecom.WecomProviderTokenService;
import com.qiming.ai.wecom.WecomService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 企业微信登录 + 微信登录（公众号 H5 网页授权）。
 * 关键约束：不依赖短信；家长绑定必须由老师一次性邀请或家长登录后自助绑定；OAuth 回调只带一次性 ticket 换 JWT。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OAuthLoginService {

    public static final String PROVIDER_WECOM = "WECOM";
    public static final String PROVIDER_WECHAT = "WECHAT";

    public static final String SCENE_LOGIN = "LOGIN";
    public static final String SCENE_BIND_WECOM = "BIND_WECOM";
    public static final String SCENE_BIND_WECHAT = "BIND_WECHAT";
    public static final String SCENE_BIND_INVITE = "BIND_INVITE";

    /** 微信授权渠道：MP 公众号网页授权 / OPEN_QR 开放平台网站应用扫码 */
    private static final String CHANNEL_MP = "MP";
    private static final String CHANNEL_OPEN_QR = "OPEN_QR";

    private static final SecureRandom RANDOM = new SecureRandom();

    private final OrgMapper orgMapper;
    private final SysUserMapper userMapper;
    private final StudentMapper studentMapper;
    private final ParentAccountService parentAccountService;
    private final SettingService settingService;
    private final WecomService wecomService;
    private final WecomProviderTokenService providerTokenService;
    private final WechatMpService wechatMpService;
    private final LoginLinkSigner loginLinkSigner;
    private final QrCodeService qrCodeService;
    private final OAuthBindingMapper bindingMapper;
    private final OAuthStateMapper stateMapper;
    private final OAuthLoginTicketMapper ticketMapper;
    private final OAuthBindInviteMapper inviteMapper;
    private final LoginViewService loginViewService;
    private final MessageService messageService;
    private final ObjectMapper objectMapper;

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(8))
            .build();

    // ===== 机构与开关配置 =====

    public Org resolveOrg(String orgCode) {
        String text = orgCode == null ? "" : orgCode.trim();
        Org org = null;
        if (text.isBlank()) {
            org = orgMapper.selectOne(new LambdaQueryWrapper<Org>()
                    .orderByAsc(Org::getId).last("limit 1"));
        } else {
            try {
                org = orgMapper.selectById(Long.valueOf(text));
            } catch (NumberFormatException ignored) {
                // 按机构编码匹配
            }
            if (org == null) {
                List<Org> all = orgMapper.selectList(null);
                for (Org item : all) {
                    if (item.getCode() != null && item.getCode().trim().equalsIgnoreCase(text)) {
                        org = item;
                        break;
                    }
                }
            }
        }
        if (org == null) {
            throw new BizException("机构不存在或机构编码不正确");
        }
        if ("DISABLED".equalsIgnoreCase(org.getStatus())) {
            throw new BizException("该机构已停用，请联系平台管理员");
        }
        return org;
    }

    public String orgCode(Org org) {
        if (org == null) {
            return "";
        }
        String code = org.getCode() == null ? "" : org.getCode().trim();
        return code.isBlank() ? String.valueOf(org.getId()) : code;
    }

    /** 登录页公开配置：只返回开关与可用性，不暴露任何密钥 */
    public Map<String, Object> publicConfig(String orgCode) {
        Org org = resolveOrg(orgCode);
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("orgId", org.getId());
        view.put("orgCode", orgCode(org));
        view.put("orgName", org.getName());
        boolean wecomEnabled = settingService.wecomLoginEnabled(org.getId());
        boolean wechatEnabled = settingService.wechatLoginEnabled(org.getId());
        view.put("wecomLoginEnabled", wecomEnabled);
        view.put("wechatLoginEnabled", wechatEnabled);
        view.put("wecomConfigured", wecomConfigured(org.getId()));
        view.put("wechatConfigured", wechatConfigured(org.getId()));
        view.put("wechatPcQrEnabled", wechatEnabled && openPlatformConfigured(org.getId()));
        return view;
    }

    /** 系统设置页读取：开关 + 依赖配置是否就绪 */
    public Map<String, Object> adminConfig(Long orgId) {
        Org org = orgMapper.selectById(orgId);
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("orgId", orgId);
        view.put("orgCode", orgCode(org));
        view.put("orgName", org == null ? "" : org.getName());
        view.put("wecomLoginEnabled", settingService.wecomLoginEnabled(orgId));
        view.put("wechatLoginEnabled", settingService.wechatLoginEnabled(orgId));
        view.put("wecomConfigured", wecomConfigured(orgId));
        view.put("wechatConfigured", wechatConfigured(orgId));
        view.put("wechatOpenAppId", settingService.wechatOpenAppId(orgId));
        String openSecret = settingService.wechatOpenAppSecret(orgId);
        view.put("wechatOpenAppSecretMasked", openSecret.length() <= 4
                ? (openSecret.isEmpty() ? "" : "****") : "****" + openSecret.substring(openSecret.length() - 4));
        view.put("wechatPcQrConfigured", openPlatformConfigured(orgId));
        view.put("wechatPcQrEnabled", settingService.wechatLoginEnabled(orgId) && openPlatformConfigured(orgId));
        boolean provider = providerMode(orgId);
        view.put("wecomLoginMode", provider ? "PROVIDER" : "SELF");
        view.put("wecomProviderAuthorized", provider && providerTokenService.hasActiveAuth(orgId));
        view.put("wecomSuiteReady", provider && providerTokenService.suiteTicketReady());
        view.put("wecomSuiteTokenReady", provider && providerTokenService.suiteTokenReady());
        return view;
    }

    public Map<String, Object> saveAdminConfig(Long orgId, boolean wecomEnabled, boolean wechatEnabled,
                                               String wechatOpenAppId, String wechatOpenAppSecret) {
        settingService.saveLoginConfig(orgId, wecomEnabled, wechatEnabled);
        settingService.saveWechatOpenConfig(orgId, wechatOpenAppId, wechatOpenAppSecret);
        return adminConfig(orgId);
    }

    private boolean openPlatformConfigured(Long orgId) {
        return notBlank(settingService.wechatOpenAppId(orgId))
                && notBlank(settingService.wechatOpenAppSecret(orgId));
    }

    private boolean isPcBrowser(HttpServletRequest request) {
        String ua = request == null ? "" : String.valueOf(request.getHeader("User-Agent")).toLowerCase();
        if (ua.isBlank()) {
            return false;
        }
        if (ua.contains("micromessenger") || ua.contains("wxwork") || ua.contains("mobile")
                || ua.contains("android") || ua.contains("iphone") || ua.contains("ipad")) {
            return false;
        }
        return true;
    }

    private boolean wecomConfigured(Long orgId) {
        try {
            if (providerMode(orgId)) {
                return notBlank(wecomService.loginCorpId(orgId))
                        && providerTokenService.hasActiveAuth(orgId)
                        && providerTokenService.loginConfigured();
            }
            WecomConfig config = wecomService.config(orgId);
            return config != null && notBlank(wecomService.loginCorpId(orgId))
                    && notBlank(wecomService.loginAgentId(orgId));
        } catch (Exception e) {
            return false;
        }
    }

    /** 当前机构是否处于服务商代管模式 */
    private boolean providerMode(Long orgId) {
        return "PROVIDER".equalsIgnoreCase(wecomService.currentAccessMode(orgId));
    }

    private boolean wechatConfigured(Long orgId) {
        SysWechatMpConfig mp = wechatMpService.config(orgId);
        return mp != null && notBlank(mp.getAppId()) && notBlank(mp.getAppSecret());
    }

    // ===== 授权发起 =====

    public String wecomAuthorizeUrl(String orgCode, String redirect, String scene, Long userId,
                                    String inviteToken, HttpServletRequest request) {
        Org org = resolveOrg(orgCode);
        if (!settingService.wecomLoginEnabled(org.getId())) {
            throw new BizException("该机构未开启企业微信登录，请联系管理员在「系统设置」中开启");
        }
        String corpId = wecomService.loginCorpId(org.getId());
        boolean provider = providerMode(org.getId());
        String agentId = wecomService.loginAgentId(org.getId());
        String suiteId = provider ? providerTokenService.suiteId() : "";
        if (provider) {
            if (!providerTokenService.hasActiveAuth(org.getId())) {
                throw new BizException("服务商尚未完成企业授权，请先在「企业微信接入」完成服务商授权");
            }
            if (!providerTokenService.loginConfigured() || !notBlank(suiteId)) {
                throw new BizException("服务商应用未配置完整（suite_id / secret），请先在「企业微信接入」检查服务商配置");
            }
        } else {
            if (!notBlank(corpId)) {
                throw new BizException("企业微信尚未接入，请先在「企业微信接入」完成配置");
            }
            if (!notBlank(agentId)) {
                throw new BizException("企业微信自建应用 AgentId 未配置，请先在「企业微信接入」补充");
            }
        }
        String state = createState(org.getId(), PROVIDER_WECOM, scene, userId, inviteToken,
                sanitizeRedirect(redirect));
        String callback = wechatMpService.baseUrl() + "/api/auth/oauth/wecom/callback";
        String ua = request == null ? "" : String.valueOf(request.getHeader("User-Agent")).toLowerCase();
        if (provider) {
            // 服务商代开发/第三方应用：appid 用服务商 suite_id，回调后用 getuserinfo3rd 换成员身份
            if (ua.contains("wxwork")) {
                return "https://open.weixin.qq.com/connect/oauth2/authorize?appid=" + enc(suiteId)
                        + "&redirect_uri=" + enc(callback)
                        + "&response_type=code&scope=snsapi_base&state=" + enc(state)
                        + "#wechat_redirect";
            }
            return "https://open.work.weixin.qq.com/wwlogin/sso/login?login_type=ServiceApp"
                    + "&appid=" + enc(suiteId)
                    + "&redirect_uri=" + enc(callback)
                    + "&state=" + enc(state);
        }
        if (ua.contains("wxwork")) {
            // 企业微信工作台内打开：静默网页授权免登
            return "https://open.weixin.qq.com/connect/oauth2/authorize?appid=" + enc(corpId)
                    + "&redirect_uri=" + enc(callback)
                    + "&response_type=code&scope=snsapi_base&state=" + enc(state)
                    + "&agentid=" + enc(agentId) + "#wechat_redirect";
        }
        // PC 浏览器：企业微信扫码登录
        return "https://open.work.weixin.qq.com/wwlogin/sso/login?login_type=CorpApp"
                + "&appid=" + enc(corpId)
                + "&agentid=" + enc(agentId)
                + "&redirect_uri=" + enc(callback)
                + "&state=" + enc(state);
    }

    public String wechatAuthorizeUrl(String orgCode, String redirect, String scene, Long userId,
                                     String inviteCode, String inviteToken, String bindToken,
                                     HttpServletRequest request) {
        Org org = resolveOrg(orgCode);
        if (!settingService.wechatLoginEnabled(org.getId())) {
            throw new BizException("该机构未开启微信登录，请联系管理员在「系统设置」中开启");
        }
        SysWechatMpConfig mp = wechatMpService.config(org.getId());
        boolean pcQr = isPcBrowser(request) && openPlatformConfigured(org.getId());
        if (!pcQr && (mp == null || !notBlank(mp.getAppId()) || !notBlank(mp.getAppSecret()))) {
            throw new BizException("该机构尚未配置微信公众号，请联系管理员在「家校触达」配置 appId 与 appSecret");
        }
        String resolvedInvite = "";
        if (SCENE_BIND_INVITE.equals(scene)) {
            String tokenOrCode = notBlank(inviteToken) ? inviteToken : bindToken;
            OAuthBindInvite invite = resolveInvite(org.getId(), tokenOrCode, inviteCode);
            resolvedInvite = invite.getToken();
        }
        String channel = pcQr ? CHANNEL_OPEN_QR : CHANNEL_MP;
        String state = createState(org.getId(), PROVIDER_WECHAT, scene, userId, resolvedInvite,
                sanitizeRedirect(redirect), channel);
        String callback = wechatMpService.baseUrl() + "/api/auth/oauth/wechat/callback";
        if (pcQr) {
            // PC 浏览器：微信开放平台网站应用扫码登录
            return "https://open.weixin.qq.com/connect/qrconnect?appid="
                    + enc(settingService.wechatOpenAppId(org.getId()))
                    + "&redirect_uri=" + enc(callback)
                    + "&response_type=code&scope=snsapi_login&state=" + enc(state)
                    + "#wechat_redirect";
        }
        return "https://open.weixin.qq.com/connect/oauth2/authorize?appid=" + enc(mp.getAppId())
                + "&redirect_uri=" + enc(callback)
                + "&response_type=code&scope=snsapi_base&state=" + enc(state)
                + "#wechat_redirect";
    }

    // ===== 回调处理 =====

    public String handleWecomCallback(String code, String state, HttpServletRequest request) {
        OAuthState st;
        try {
            st = consumeState(state);
        } catch (BizException e) {
            return loginError(null, e.getMessage());
        }
        Org org = orgMapper.selectById(st.getOrgId());
        try {
            if (org == null) {
                throw new BizException("机构不存在");
            }
            if (!settingService.wecomLoginEnabled(org.getId())) {
                throw new BizException("该机构未开启企业微信登录");
            }
            if (!notBlank(code)) {
                throw new BizException("企业微信授权未返回 code，请重新发起");
            }
            String corpId = wecomService.loginCorpId(org.getId());
            String userid;
            if (providerMode(org.getId())) {
                // 服务商代管：用 suite_access_token 调 getuserinfo3rd 获取成员与所属企业
                JsonNode data = providerTokenService.userInfo3rd(code);
                userid = data.path("userid").asText("");
                String authCorp = data.path("corp_info").path("corpid").asText("");
                if (userid.isBlank()) {
                    throw new BizException("该企业微信账号不是本企业成员，无法登录");
                }
                if (!notBlank(authCorp) || !authCorp.equals(corpId)) {
                    throw new BizException("授权企业主体与当前机构不一致，请确认使用本机构企业微信登录");
                }
            } else {
                String token = wecomService.loginAccessToken(org.getId());
                JsonNode data = getJson("https://qyapi.weixin.qq.com/cgi-bin/auth/getuserinfo?access_token="
                        + enc(token) + "&code=" + enc(code));
                int errcode = data.path("errcode").asInt(0);
                if (errcode != 0) {
                    throw new BizException("企业微信授权失败：" + data.path("errmsg").asText("errcode=" + errcode));
                }
                userid = data.path("userid").asText("");
                if (userid.isBlank()) {
                    throw new BizException("该企业微信账号不是本企业成员，无法登录");
                }
            }
            if (SCENE_BIND_WECOM.equals(st.getScene())) {
                SysUser target = requireActiveUser(st.getUserId(), org.getId());
                bindWecom(org.getId(), target, corpId, userid);
                return wechatMpService.baseUrl() + "/account/bind?bound=wecom";
            }
            OAuthBinding binding = findBinding(org.getId(), PROVIDER_WECOM, corpId, userid);
            if (binding == null) {
                // 兼容历史：员工档案里已维护企微账号且主体一致，首次登录时自动建立绑定
                SysUser legacy = findLegacyWecomUser(org.getId(), corpId, userid);
                if (legacy != null) {
                    binding = bindWecom(org.getId(), legacy, corpId, userid);
                }
            }
            if (binding == null) {
                throw new BizException("该企业微信尚未绑定启明账号，请先用账号密码登录，在「账号绑定」中完成企业微信绑定");
            }
            SysUser user = requireActiveUser(binding.getUserId(), org.getId());
            String ticket = createTicket(org.getId(), user.getId(), PROVIDER_WECOM);
            loginViewService.logLogin(org.getId(), user.getId(), user.getUsername(),
                    PROVIDER_WECOM, true, "企业微信登录", request);
            return loginSuccess(org, ticket, st.getRedirectUrl());
        } catch (BizException e) {
            loginViewService.logLogin(org == null ? null : org.getId(), null, "",
                    PROVIDER_WECOM, false, e.getMessage(), request);
            return loginError(org, e.getMessage());
        }
    }

    public String handleWechatCallback(String code, String state, HttpServletRequest request) {
        OAuthState st;
        try {
            st = consumeState(state);
        } catch (BizException e) {
            return loginError(null, e.getMessage());
        }
        Org org = orgMapper.selectById(st.getOrgId());
        try {
            if (org == null) {
                throw new BizException("机构不存在");
            }
            if (!settingService.wechatLoginEnabled(org.getId())) {
                throw new BizException("该机构未开启微信登录");
            }
            if (!notBlank(code)) {
                throw new BizException("微信授权未返回 code，请重新发起");
            }
            boolean openQr = CHANNEL_OPEN_QR.equalsIgnoreCase(st.getNonce());
            String channel = openQr ? CHANNEL_OPEN_QR : CHANNEL_MP;
            WechatMpService.OAuthIdentity identity;
            if (openQr) {
                String openAppId = settingService.wechatOpenAppId(org.getId());
                String openAppSecret = settingService.wechatOpenAppSecret(org.getId());
                if (!notBlank(openAppId) || !notBlank(openAppSecret)) {
                    throw new BizException("PC 微信扫码登录未配置开放平台网站应用，请联系管理员");
                }
                identity = wechatMpService.oauthIdentity(openAppId, openAppSecret, code);
            } else {
                SysWechatMpConfig mp = wechatMpService.config(org.getId());
                if (mp == null || !notBlank(mp.getAppId()) || !notBlank(mp.getAppSecret())) {
                    throw new BizException("该机构尚未配置微信公众号，请联系管理员在「家校触达」配置");
                }
                identity = wechatMpService.oauthIdentity(mp.getAppId(), mp.getAppSecret(), code);
            }
            String openid = identity.openId();
            if (SCENE_BIND_WECHAT.equals(st.getScene())) {
                SysUser target = requireActiveUser(st.getUserId(), org.getId());
                bindWechat(org, target, openid, identity.unionId(), channel);
                notifyBindSuccess(org, target, target.getStudentId());
                return wechatMpService.baseUrl() + "/account/bind?bound=wechat";
            }
            if (SCENE_BIND_INVITE.equals(st.getScene())) {
                OAuthBindInvite invite = findInviteByToken(st.getInviteToken());
                Long studentId;
                if (invite != null) {
                    if (!Objects.equals(invite.getOrgId(), org.getId())
                            || invite.getRevokedAt() != null || invite.getUsedAt() != null
                            || invite.getExpiresAt() == null || invite.getExpiresAt().isBefore(LocalDateTime.now())) {
                        throw new BizException("绑定邀请已失效，请联系老师重新生成");
                    }
                    studentId = invite.getStudentId();
                } else {
                    // 模板消息 / 通知里的签名绑定链接：无状态校验
                    LoginLinkSigner.BindPayload payload = loginLinkSigner.verifyBindToken(st.getInviteToken());
                    if (!Objects.equals(payload.orgId(), org.getId())) {
                        throw new BizException("绑定链接不属于当前机构");
                    }
                    studentId = payload.studentId();
                }
                Student student = studentMapper.selectById(studentId);
                if (student == null || !Objects.equals(student.getOrgId(), org.getId())) {
                    throw new BizException("学员不存在或不属于当前机构");
                }
                SysUser parent = resolveParentAccount(org, student);
                bindWechat(org, parent, openid, identity.unionId(), channel);
                notifyBindSuccess(org, parent, student.getId());
                if (invite != null) {
                    invite.setUsedAt(LocalDateTime.now());
                    inviteMapper.updateById(invite);
                }
                String ticket = createTicket(org.getId(), parent.getId(), PROVIDER_WECHAT);
                loginViewService.logLogin(org.getId(), parent.getId(), parent.getUsername(),
                        PROVIDER_WECHAT, true, "家长微信邀请绑定并登录", request);
                String target = notBlank(st.getRedirectUrl()) ? st.getRedirectUrl() : "/m/child";
                return loginSuccess(org, ticket, target);
            }
            OAuthBinding binding = findWechatBinding(org.getId(), identity);
            if (binding == null) {
                String hint = openQr
                        ? "该微信尚未绑定启明账号；如已通过公众号绑定，请确认公众号与网站应用已绑定同一微信开放平台账号，或使用绑定码/邀请链接完成绑定"
                        : "该微信尚未绑定家长账号，请使用老师提供的绑定码/邀请链接绑定，或先用账号密码登录后在「账号绑定」中绑定微信";
                throw new BizException(hint);
            }
            if (notBlank(identity.unionId()) && !identity.unionId().equals(binding.getUnionId())) {
                binding.setUnionId(identity.unionId());
                binding.setUpdatedAt(LocalDateTime.now());
                bindingMapper.updateById(binding);
            }
            if (CHANNEL_MP.equals(channel)) {
                syncParentOpenid(binding.getUserId(), org.getId(), openid);
            }
            SysUser user = requireActiveUser(binding.getUserId(), org.getId());
            String ticket = createTicket(org.getId(), user.getId(), PROVIDER_WECHAT);
            loginViewService.logLogin(org.getId(), user.getId(), user.getUsername(),
                    PROVIDER_WECHAT, true, openQr ? "微信扫码登录" : "微信登录", request);
            return loginSuccess(org, ticket, st.getRedirectUrl());
        } catch (BizException e) {
            loginViewService.logLogin(org == null ? null : org.getId(), null, "",
                    PROVIDER_WECHAT, false, e.getMessage(), request);
            return loginError(org, e.getMessage());
        }
    }

    // ===== 一次性票据 =====

    public String createTicket(Long orgId, Long userId, String provider) {
        OAuthLoginTicket ticket = new OAuthLoginTicket();
        ticket.setTicket(randomToken(24));
        ticket.setOrgId(orgId);
        ticket.setUserId(userId);
        ticket.setProvider(provider);
        ticket.setExpiresAt(LocalDateTime.now().plusSeconds(60));
        ticket.setCreatedAt(LocalDateTime.now());
        ticketMapper.insert(ticket);
        return ticket.getTicket();
    }

    public Map<String, Object> exchangeTicket(String ticketValue, HttpServletRequest request) {
        String text = ticketValue == null ? "" : ticketValue.trim();
        if (text.isBlank()) {
            throw new BizException(401, "登录票据不能为空");
        }
        OAuthLoginTicket ticket = ticketMapper.selectOne(new LambdaQueryWrapper<OAuthLoginTicket>()
                .eq(OAuthLoginTicket::getTicket, text).last("limit 1"));
        if (ticket == null || ticket.getUsedAt() != null
                || ticket.getExpiresAt() == null || ticket.getExpiresAt().isBefore(LocalDateTime.now())) {
            throw new BizException(401, "登录票据已失效，请重新登录");
        }
        int updated = ticketMapper.update(null, new LambdaUpdateWrapper<OAuthLoginTicket>()
                .eq(OAuthLoginTicket::getId, ticket.getId())
                .isNull(OAuthLoginTicket::getUsedAt)
                .set(OAuthLoginTicket::getUsedAt, LocalDateTime.now()));
        if (updated == 0) {
            throw new BizException(401, "登录票据已使用，请重新登录");
        }
        SysUser user = requireActiveUser(ticket.getUserId(), ticket.getOrgId());
        Org org = orgMapper.selectById(user.getOrgId());
        if (org != null && "DISABLED".equalsIgnoreCase(org.getStatus())) {
            throw new BizException(403, "所属企业已停用，请联系平台管理员");
        }
        user.setLastLoginAt(LocalDateTime.now());
        userMapper.updateById(user);
        return loginViewService.loginResult(user);
    }

    // ===== 当前用户绑定管理 =====

    public Map<String, Object> bindingView(Long userId) {
        SysUser user = requireUser(userId);
        Org org = orgMapper.selectById(user.getOrgId());
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("orgId", user.getOrgId());
        view.put("orgCode", orgCode(org));
        view.put("orgName", org == null ? "" : org.getName());
        view.put("role", user.getRole());
        view.put("wecomLoginEnabled", settingService.wecomLoginEnabled(user.getOrgId()));
        view.put("wechatLoginEnabled", settingService.wechatLoginEnabled(user.getOrgId()));
        view.put("wecomConfigured", wecomConfigured(user.getOrgId()));
        view.put("wechatConfigured", wechatConfigured(user.getOrgId()));
        OAuthBinding wecom = findUserBinding(user.getOrgId(), userId, PROVIDER_WECOM);
        OAuthBinding wechat = findUserBinding(user.getOrgId(), userId, PROVIDER_WECHAT);
        view.put("wecom", bindingItem(wecom, true));
        view.put("wechat", bindingItem(wechat, false));
        return view;
    }

    private Map<String, Object> bindingItem(OAuthBinding binding, boolean wecom) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("bound", binding != null);
        if (binding == null) {
            item.put("account", "");
            item.put("boundAt", null);
            return item;
        }
        if (wecom) {
            item.put("account", binding.getOpenId());
            item.put("corpId", binding.getCorpId());
        } else {
            String openId = binding.getOpenId() == null ? "" : binding.getOpenId();
            item.put("account", openId.length() <= 6 ? openId : "***" + openId.substring(openId.length() - 6));
        }
        item.put("boundAt", binding.getBoundAt());
        return item;
    }

    public String startBindWecom(Long userId, String redirect, HttpServletRequest request) {
        SysUser user = requireUser(userId);
        Org org = orgMapper.selectById(user.getOrgId());
        return wecomAuthorizeUrl(orgCode(org), redirect, SCENE_BIND_WECOM, userId, null, request);
    }

    public String startBindWechat(Long userId, String redirect, HttpServletRequest request) {
        SysUser user = requireUser(userId);
        Org org = orgMapper.selectById(user.getOrgId());
        return wechatAuthorizeUrl(orgCode(org), redirect, SCENE_BIND_WECHAT, userId, null, null, null, request);
    }

    /** 模板消息 / 通知里的签名绑定链接（7 天有效），点击后微信授权自动绑定并登录 */
    public String signedBindUrl(Long orgId, Long studentId, String redirect) {
        requireStudent(orgId, studentId);
        Org org = orgMapper.selectById(orgId);
        String token = loginLinkSigner.signBindToken(orgId, studentId, 7L * 24 * 3600);
        StringBuilder sb = new StringBuilder(wechatMpService.baseUrl()).append("/login?bind=").append(enc(token));
        if (org != null) {
            sb.append("&org=").append(enc(orgCode(org)));
        }
        String target = sanitizeRedirect(redirect);
        if (notBlank(target)) {
            sb.append("&redirect=").append(enc(target));
        }
        return sb.toString();
    }

    /** 公开：签名绑定链接信息 */
    public Map<String, Object> publicSignedBindInfo(String token) {
        LoginLinkSigner.BindPayload payload = loginLinkSigner.verifyBindToken(token);
        Org org = orgMapper.selectById(payload.orgId());
        Student student = studentMapper.selectById(payload.studentId());
        if (org == null || student == null || !Objects.equals(student.getOrgId(), org.getId())) {
            throw new BizException("绑定链接无效，请联系老师重新获取");
        }
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("orgId", org.getId());
        view.put("orgCode", orgCode(org));
        view.put("orgName", org.getName());
        view.put("studentName", student.getName());
        view.put("expiresAt", LocalDateTime.ofInstant(Instant.ofEpochSecond(payload.expiresAt()),
                ZoneId.systemDefault()));
        view.put("wechatLoginEnabled", settingService.wechatLoginEnabled(org.getId()));
        view.put("wechatConfigured", wechatConfigured(org.getId()));
        String url = wechatMpService.baseUrl() + "/login?bind=" + enc(token) + "&org=" + enc(orgCode(org))
                + "&redirect=" + enc("/m/child/notices");
        view.put("url", url);
        view.put("qrDataUrl", qrDataUrl(url));
        return view;
    }

    /** 当前用户解绑：解绑后旧 JWT 失效，返回新 token 保持当前会话 */
    public Map<String, Object> unbind(Long userId, String provider) {
        SysUser user = requireUser(userId);
        String normalized = normalizeProvider(provider);
        List<OAuthBinding> bindings = bindingMapper.selectList(new LambdaQueryWrapper<OAuthBinding>()
                .eq(OAuthBinding::getOrgId, user.getOrgId())
                .eq(OAuthBinding::getUserId, userId)
                .eq(OAuthBinding::getProvider, normalized)
                .eq(OAuthBinding::getStatus, "ACTIVE"));
        for (OAuthBinding binding : bindings) {
            deactivate(binding);
        }
        if (PROVIDER_WECOM.equals(normalized)) {
            userMapper.update(null, new LambdaUpdateWrapper<SysUser>()
                    .eq(SysUser::getId, user.getId())
                    .set(SysUser::getWecomUserId, null)
                    .set(SysUser::getWecomCorpId, null));
        } else if ("PARENT".equals(user.getRole()) && user.getStudentId() != null) {
            clearStudentOpenidIfMatches(user, bindings);
        }
        loginViewService.bumpTokenVersion(user);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("token", loginViewService.issueToken(user));
        result.put("bindings", bindingView(userId));
        return result;
    }

    // ===== 管理员：员工绑定管理 =====

    public Map<String, Object> staffBindings(Long orgId, String keyword) {
        String kw = keyword == null ? "" : keyword.trim().toLowerCase();
        List<SysUser> users = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getOrgId, orgId)
                .ne(SysUser::getRole, "PARENT")
                .orderByAsc(SysUser::getId));
        Map<Long, List<OAuthBinding>> bindingMap = new LinkedHashMap<>();
        List<OAuthBinding> bindings = bindingMapper.selectList(new LambdaQueryWrapper<OAuthBinding>()
                .eq(OAuthBinding::getOrgId, orgId)
                .in(OAuthBinding::getProvider, List.of(PROVIDER_WECOM, PROVIDER_WECHAT))
                .eq(OAuthBinding::getStatus, "ACTIVE"));
        for (OAuthBinding binding : bindings) {
            bindingMap.computeIfAbsent(binding.getUserId(), key -> new ArrayList<>()).add(binding);
        }
        List<Map<String, Object>> items = new ArrayList<>();
        for (SysUser user : users) {
            if (!kw.isBlank()) {
                String text = ((user.getName() == null ? "" : user.getName()) + " "
                        + (user.getUsername() == null ? "" : user.getUsername()) + " "
                        + (user.getPhone() == null ? "" : user.getPhone())).toLowerCase();
                if (!text.contains(kw)) {
                    continue;
                }
            }
            List<OAuthBinding> own = bindingMap.getOrDefault(user.getId(), List.of());
            OAuthBinding wecom = own.stream()
                    .filter(b -> PROVIDER_WECOM.equals(b.getProvider())).findFirst().orElse(null);
            OAuthBinding wechat = own.stream()
                    .filter(b -> PROVIDER_WECHAT.equals(b.getProvider())).findFirst().orElse(null);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("userId", user.getId());
            item.put("name", user.getName());
            item.put("username", user.getUsername());
            item.put("role", user.getRole());
            item.put("phone", user.getPhone());
            item.put("status", user.getStatus());
            item.put("wecom", bindingItem(wecom, true));
            item.put("wechat", bindingItem(wechat, false));
            items.add(item);
        }
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("items", items);
        view.put("total", items.size());
        return view;
    }

    /** 管理员强制解绑员工第三方登录绑定，并使该员工旧 JWT 失效 */
    public Map<String, Object> adminUnbind(Long orgId, Long targetUserId, String provider) {
        SysUser target = targetUserId == null ? null : userMapper.selectById(targetUserId);
        if (target == null || !Objects.equals(target.getOrgId(), orgId)) {
            throw new BizException("员工不存在或不属于当前机构");
        }
        if ("PARENT".equals(target.getRole())) {
            throw new BizException("仅支持管理员工绑定，家长绑定请在学员档案中处理");
        }
        String normalized = normalizeProvider(provider);
        List<OAuthBinding> bindings = bindingMapper.selectList(new LambdaQueryWrapper<OAuthBinding>()
                .eq(OAuthBinding::getOrgId, orgId)
                .eq(OAuthBinding::getUserId, targetUserId)
                .eq(OAuthBinding::getProvider, normalized)
                .eq(OAuthBinding::getStatus, "ACTIVE"));
        for (OAuthBinding binding : bindings) {
            deactivate(binding);
        }
        if (PROVIDER_WECOM.equals(normalized)) {
            userMapper.update(null, new LambdaUpdateWrapper<SysUser>()
                    .eq(SysUser::getId, target.getId())
                    .set(SysUser::getWecomUserId, null)
                    .set(SysUser::getWecomCorpId, null));
        }
        loginViewService.bumpTokenVersion(target);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ok", true);
        result.put("bindings", bindingView(targetUserId));
        return result;
    }

    // ===== 家长绑定邀请（老师端） =====

    public Map<String, Object> inviteStatus(Long orgId, Long studentId) {
        Student student = requireStudent(orgId, studentId);
        SysUser parent = parentAccountService.find(orgId, studentId);
        OAuthBinding binding = parent == null ? null : findUserBinding(orgId, parent.getId(), PROVIDER_WECHAT);
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("studentId", student.getId());
        view.put("studentName", student.getName());
        view.put("parentPhone", student.getParentPhone());
        view.put("parentAccount", parent == null ? null : parent.getUsername());
        view.put("bound", binding != null);
        view.put("openIdMasked", binding == null || binding.getOpenId() == null ? ""
                : (binding.getOpenId().length() <= 6 ? binding.getOpenId()
                : "***" + binding.getOpenId().substring(binding.getOpenId().length() - 6)));
        view.put("boundAt", binding == null ? null : binding.getBoundAt());
        view.put("wechatLoginEnabled", settingService.wechatLoginEnabled(orgId));
        view.put("wechatConfigured", wechatConfigured(orgId));
        OAuthBindInvite invite = activeInvite(orgId, studentId);
        view.put("invite", invite == null ? null : inviteView(invite, orgId));
        return view;
    }

    public Map<String, Object> createInvite(Long orgId, Long studentId, Long createdBy) {
        Student student = requireStudent(orgId, studentId);
        if (!notBlank(student.getParentPhone())) {
            throw new BizException("请先填写学员家长手机号，再生成微信绑定邀请");
        }
        // 同一学员只保留一个有效邀请，重新生成时撤销旧邀请
        revokeActiveInvites(orgId, studentId);
        OAuthBindInvite invite = new OAuthBindInvite();
        invite.setOrgId(orgId);
        invite.setStudentId(studentId);
        invite.setToken(randomToken(24));
        invite.setCode(nextInviteCode(orgId));
        invite.setCreatedBy(createdBy);
        invite.setExpiresAt(LocalDateTime.now().plusDays(7));
        invite.setCreatedAt(LocalDateTime.now());
        inviteMapper.insert(invite);
        return inviteView(invite, orgId);
    }

    public Map<String, Object> revokeInvite(Long orgId, Long studentId) {
        requireStudent(orgId, studentId);
        revokeActiveInvites(orgId, studentId);
        return inviteStatus(orgId, studentId);
    }

    /** 老师/管理员解绑家长微信：同时使家长旧 JWT 失效 */
    public Map<String, Object> unbindStudentWechat(Long orgId, Long studentId) {
        Student student = requireStudent(orgId, studentId);
        SysUser parent = parentAccountService.find(orgId, studentId);
        if (parent != null) {
            List<OAuthBinding> bindings = bindingMapper.selectList(new LambdaQueryWrapper<OAuthBinding>()
                    .eq(OAuthBinding::getOrgId, orgId)
                    .eq(OAuthBinding::getUserId, parent.getId())
                    .eq(OAuthBinding::getProvider, PROVIDER_WECHAT)
                    .eq(OAuthBinding::getStatus, "ACTIVE"));
            for (OAuthBinding binding : bindings) {
                deactivate(binding);
            }
            // 同一家长多个孩子时一并清理所有孩子的服务号 openid
            clearStudentOpenidIfMatches(parent, bindings);
            loginViewService.bumpTokenVersion(parent);
        } else if (student.getWechatOpenid() != null && !student.getWechatOpenid().isBlank()) {
            studentMapper.update(null, new LambdaUpdateWrapper<Student>()
                    .eq(Student::getId, student.getId())
                    .set(Student::getWechatOpenid, null));
        }
        return inviteStatus(orgId, studentId);
    }

    /** 家长打开邀请链接时的公开信息 */
    public Map<String, Object> publicInviteInfo(String token) {
        OAuthBindInvite invite = findInviteByToken(token);
        if (invite == null) {
            throw new BizException("邀请链接无效或已失效，请联系老师重新生成");
        }
        if (invite.getRevokedAt() != null || invite.getUsedAt() != null
                || invite.getExpiresAt() == null || invite.getExpiresAt().isBefore(LocalDateTime.now())) {
            throw new BizException("邀请链接已过期或已使用，请联系老师重新生成");
        }
        Org org = orgMapper.selectById(invite.getOrgId());
        Student student = studentMapper.selectById(invite.getStudentId());
        if (org == null || student == null) {
            throw new BizException("邀请信息已失效，请联系老师重新生成");
        }
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("orgId", org.getId());
        view.put("orgCode", orgCode(org));
        view.put("orgName", org.getName());
        view.put("studentName", student.getName());
        view.put("expiresAt", invite.getExpiresAt());
        view.put("wechatLoginEnabled", settingService.wechatLoginEnabled(org.getId()));
        view.put("wechatConfigured", wechatConfigured(org.getId()));
        String url = wechatMpService.baseUrl() + "/login?invite=" + enc(invite.getToken())
                + "&org=" + enc(orgCode(org));
        view.put("url", url);
        view.put("qrDataUrl", qrDataUrl(url));
        return view;
    }

    // ===== 内部工具 =====

    private String createState(Long orgId, String provider, String scene, Long userId,
                               String inviteToken, String redirect) {
        return createState(orgId, provider, scene, userId, inviteToken, redirect, null);
    }

    private String createState(Long orgId, String provider, String scene, Long userId,
                               String inviteToken, String redirect, String channel) {
        OAuthState state = new OAuthState();
        state.setState(randomToken(24));
        state.setOrgId(orgId);
        state.setProvider(provider);
        state.setScene(scene == null ? SCENE_LOGIN : scene);
        state.setUserId(userId);
        state.setInviteToken(inviteToken == null ? "" : inviteToken);
        state.setRedirectUrl(redirect == null ? "" : redirect);
        // nonce 记录授权渠道（MP / OPEN_QR），回调时据此选择公众号或网站应用凭据换 openid
        state.setNonce(notBlank(channel) ? channel : randomToken(8));
        state.setExpiresAt(LocalDateTime.now().plusMinutes(10));
        state.setCreatedAt(LocalDateTime.now());
        stateMapper.insert(state);
        return state.getState();
    }

    private OAuthState consumeState(String stateValue) {
        String text = stateValue == null ? "" : stateValue.trim();
        if (text.isBlank()) {
            throw new BizException("授权状态无效，请重新发起");
        }
        OAuthState state = stateMapper.selectOne(new LambdaQueryWrapper<OAuthState>()
                .eq(OAuthState::getState, text).last("limit 1"));
        if (state == null || state.getUsedAt() != null
                || state.getExpiresAt() == null || state.getExpiresAt().isBefore(LocalDateTime.now())) {
            throw new BizException("授权已过期或已使用，请重新发起");
        }
        int updated = stateMapper.update(null, new LambdaUpdateWrapper<OAuthState>()
                .eq(OAuthState::getId, state.getId())
                .isNull(OAuthState::getUsedAt)
                .set(OAuthState::getUsedAt, LocalDateTime.now()));
        if (updated == 0) {
            throw new BizException("授权已使用，请重新发起");
        }
        return state;
    }

    private String loginSuccess(Org org, String ticket, String redirect) {
        StringBuilder sb = new StringBuilder(wechatMpService.baseUrl()).append("/login?ticket=")
                .append(enc(ticket));
        if (notBlank(redirect)) {
            sb.append("&redirect=").append(enc(redirect));
        }
        sb.append("&org=").append(enc(orgCode(org)));
        return sb.toString();
    }

    /** 授权发起失败时回到登录页展示原因 */
    public String errorRedirect(String orgCode, String message) {
        try {
            return loginError(resolveOrg(orgCode), message);
        } catch (Exception e) {
            return loginError(null, message);
        }
    }

    private String loginError(Org org, String message) {
        StringBuilder sb = new StringBuilder(wechatMpService.baseUrl()).append("/login?oauthError=")
                .append(enc(message == null ? "登录失败" : message));
        if (org != null) {
            sb.append("&org=").append(enc(orgCode(org)));
        }
        return sb.toString();
    }

    private String sanitizeRedirect(String raw) {
        String text = raw == null ? "" : raw.trim();
        if (text.isEmpty() || !text.startsWith("/") || text.startsWith("//")
                || text.contains("\\") || text.startsWith("/login") || text.length() > 480) {
            return "";
        }
        return text;
    }

    private OAuthBinding findBinding(Long orgId, String provider, String corpId, String openId) {
        OAuthBinding binding = bindingMapper.selectOne(new LambdaQueryWrapper<OAuthBinding>()
                .eq(OAuthBinding::getOrgId, orgId)
                .eq(OAuthBinding::getProvider, provider)
                .eq(OAuthBinding::getCorpId, corpId == null ? "" : corpId)
                .eq(OAuthBinding::getOpenId, openId)
                .last("limit 1"));
        if (binding == null || !"ACTIVE".equalsIgnoreCase(binding.getStatus())) {
            return null;
        }
        return binding;
    }

    private OAuthBinding findUserBinding(Long orgId, Long userId, String provider) {
        return bindingMapper.selectOne(new LambdaQueryWrapper<OAuthBinding>()
                .eq(OAuthBinding::getOrgId, orgId)
                .eq(OAuthBinding::getUserId, userId)
                .eq(OAuthBinding::getProvider, provider)
                .eq(OAuthBinding::getStatus, "ACTIVE")
                .orderByDesc(OAuthBinding::getBoundAt)
                .last("limit 1"));
    }

    private SysUser findLegacyWecomUser(Long orgId, String corpId, String userid) {
        SysUser user = userMapper.selectOne(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getOrgId, orgId)
                .eq(SysUser::getWecomUserId, userid)
                .last("limit 1"));
        if (user == null) {
            return null;
        }
        if (notBlank(user.getWecomCorpId()) && !user.getWecomCorpId().trim().equals(corpId)) {
            return null;
        }
        return user;
    }

    private OAuthBinding bindWecom(Long orgId, SysUser user, String corpId, String userid) {
        OAuthBinding existing = bindingMapper.selectOne(new LambdaQueryWrapper<OAuthBinding>()
                .eq(OAuthBinding::getOrgId, orgId)
                .eq(OAuthBinding::getProvider, PROVIDER_WECOM)
                .eq(OAuthBinding::getCorpId, corpId)
                .eq(OAuthBinding::getOpenId, userid)
                .last("limit 1"));
        if (existing != null && "ACTIVE".equalsIgnoreCase(existing.getStatus())
                && !Objects.equals(existing.getUserId(), user.getId())) {
            throw new BizException("该企业微信已绑定其他启明账号，请联系管理员处理");
        }
        deactivateOtherUserBindings(orgId, user.getId(), PROVIDER_WECOM, existing == null ? null : existing.getId());
        OAuthBinding binding = existing;
        LocalDateTime now = LocalDateTime.now();
        if (binding == null) {
            binding = new OAuthBinding();
            binding.setOrgId(orgId);
            binding.setProvider(PROVIDER_WECOM);
            binding.setCorpId(corpId == null ? "" : corpId);
            binding.setOpenId(userid);
            binding.setCreatedAt(now);
        }
        binding.setUserId(user.getId());
        binding.setStatus("ACTIVE");
        binding.setBoundAt(now);
        binding.setUnboundAt(null);
        binding.setUpdatedAt(now);
        if (binding.getId() == null) {
            bindingMapper.insert(binding);
        } else {
            bindingMapper.updateById(binding);
        }
        user.setWecomUserId(userid);
        user.setWecomCorpId(corpId);
        userMapper.updateById(user);
        return binding;
    }

    private OAuthBinding bindWechat(Org org, SysUser user, String openid, String unionId, String channel) {
        OAuthBinding existing = bindingMapper.selectOne(new LambdaQueryWrapper<OAuthBinding>()
                .eq(OAuthBinding::getOrgId, org.getId())
                .eq(OAuthBinding::getProvider, PROVIDER_WECHAT)
                .eq(OAuthBinding::getCorpId, "")
                .eq(OAuthBinding::getOpenId, openid)
                .last("limit 1"));
        if (existing == null && notBlank(unionId)) {
            existing = bindingMapper.selectOne(new LambdaQueryWrapper<OAuthBinding>()
                    .eq(OAuthBinding::getOrgId, org.getId())
                    .eq(OAuthBinding::getProvider, PROVIDER_WECHAT)
                    .eq(OAuthBinding::getUnionId, unionId)
                    .eq(OAuthBinding::getStatus, "ACTIVE")
                    .orderByDesc(OAuthBinding::getBoundAt)
                    .last("limit 1"));
        }
        if (existing != null && "ACTIVE".equalsIgnoreCase(existing.getStatus())
                && !Objects.equals(existing.getUserId(), user.getId())) {
            throw new BizException("该微信已绑定其他启明账号，请联系管理员处理");
        }
        deactivateOtherUserBindings(org.getId(), user.getId(), PROVIDER_WECHAT, existing == null ? null : existing.getId());
        OAuthBinding binding = existing;
        LocalDateTime now = LocalDateTime.now();
        if (binding == null) {
            binding = new OAuthBinding();
            binding.setOrgId(org.getId());
            binding.setProvider(PROVIDER_WECHAT);
            binding.setCorpId("");
            binding.setOpenId(openid);
            binding.setUnionId(notBlank(unionId) ? unionId : "");
            binding.setCreatedAt(now);
        } else if (notBlank(unionId) && !unionId.equals(binding.getUnionId())) {
            binding.setUnionId(unionId);
        }
        binding.setUserId(user.getId());
        binding.setStatus("ACTIVE");
        binding.setBoundAt(now);
        binding.setUnboundAt(null);
        binding.setUpdatedAt(now);
        if (binding.getId() == null) {
            bindingMapper.insert(binding);
        } else {
            bindingMapper.updateById(binding);
        }
        // 公众号渠道才同步学员档案里的服务号 openid（网站应用 openid 不能用于模板消息）
        if (CHANNEL_MP.equals(channel)) {
            syncStudentOpenid(user, openid);
        }
        return binding;
    }

    private OAuthBinding findWechatBinding(Long orgId, WechatMpService.OAuthIdentity identity) {
        if (notBlank(identity.unionId())) {
            OAuthBinding byUnion = bindingMapper.selectOne(new LambdaQueryWrapper<OAuthBinding>()
                    .eq(OAuthBinding::getOrgId, orgId)
                    .eq(OAuthBinding::getProvider, PROVIDER_WECHAT)
                    .eq(OAuthBinding::getUnionId, identity.unionId())
                    .eq(OAuthBinding::getStatus, "ACTIVE")
                    .orderByDesc(OAuthBinding::getBoundAt)
                    .last("limit 1"));
            if (byUnion != null) {
                return byUnion;
            }
        }
        return findBinding(orgId, PROVIDER_WECHAT, "", identity.openId());
    }

    /** 家长绑定成功后推送一条站内信提示（无登录态场景，显式传机构） */
    private void notifyBindSuccess(Org org, SysUser user, Long studentId) {
        try {
            Long sid = studentId != null ? studentId : (user == null ? null : user.getStudentId());
            if (org == null || sid == null) {
                return;
            }
            Student student = studentMapper.selectById(sid);
            if (student == null || !Objects.equals(student.getOrgId(), org.getId())) {
                return;
            }
            messageService.sendInboxToStudent(org.getId(), "WECHAT_BIND_SUCCESS", sid,
                    "WECHAT_BIND", sid,
                    Map.of("studentName", student.getName() == null ? "" : student.getName()));
        } catch (Exception e) {
            log.warn("notify bind success failed: {}", e.getMessage());
        }
    }

    private void syncParentOpenid(Long userId, Long orgId, String openid) {
        SysUser user = userId == null ? null : userMapper.selectById(userId);
        if (user == null || !Objects.equals(user.getOrgId(), orgId)) {
            return;
        }
        syncStudentOpenid(user, openid);
    }

    private void syncStudentOpenid(SysUser user, String openid) {
        if (user == null || !"PARENT".equals(user.getRole()) || openid == null || openid.isBlank()) {
            return;
        }
        // 同一家长手机号名下的所有孩子都同步服务号 openid，保证每个孩子都能收到模板消息
        for (Student student : parentStudents(user)) {
            if (student != null && !openid.equals(student.getWechatOpenid())) {
                student.setWechatOpenid(openid);
                studentMapper.updateById(student);
            }
        }
    }

    private String parentPhoneOf(SysUser user) {
        if (user == null) {
            return "";
        }
        String phone = user.getPhone();
        if (phone == null || phone.isBlank()) {
            phone = user.getUsername();
        }
        return phone == null ? "" : phone.trim();
    }

    private List<Student> parentStudents(SysUser user) {
        List<Student> list = new ArrayList<>();
        if (user == null) {
            return list;
        }
        String phone = parentPhoneOf(user);
        if (!phone.isBlank()) {
            list.addAll(studentMapper.selectList(new LambdaQueryWrapper<Student>()
                    .eq(Student::getOrgId, user.getOrgId())
                    .eq(Student::getParentPhone, phone)));
        }
        if (user.getStudentId() != null) {
            boolean exists = list.stream().anyMatch(item -> Objects.equals(item.getId(), user.getStudentId()));
            if (!exists) {
                Student student = studentMapper.selectById(user.getStudentId());
                if (student != null) {
                    list.add(student);
                }
            }
        }
        return list;
    }

    private void deactivateOtherUserBindings(Long orgId, Long userId, String provider, Long keepId) {
        List<OAuthBinding> others = bindingMapper.selectList(new LambdaQueryWrapper<OAuthBinding>()
                .eq(OAuthBinding::getOrgId, orgId)
                .eq(OAuthBinding::getUserId, userId)
                .eq(OAuthBinding::getProvider, provider)
                .eq(OAuthBinding::getStatus, "ACTIVE"));
        for (OAuthBinding other : others) {
            if (keepId != null && Objects.equals(other.getId(), keepId)) {
                continue;
            }
            deactivate(other);
        }
    }

    private void deactivate(OAuthBinding binding) {
        binding.setStatus("UNBOUND");
        binding.setUnboundAt(LocalDateTime.now());
        binding.setUpdatedAt(LocalDateTime.now());
        bindingMapper.updateById(binding);
    }

    private void clearStudentOpenidIfMatches(SysUser user, List<OAuthBinding> bindings) {
        if (user == null) {
            return;
        }
        List<String> openIds = new ArrayList<>();
        if (bindings != null) {
            for (OAuthBinding binding : bindings) {
                if (notBlank(binding.getOpenId())) {
                    openIds.add(binding.getOpenId());
                }
            }
        }
        for (Student student : parentStudents(user)) {
            if (student == null || student.getWechatOpenid() == null) {
                continue;
            }
            boolean match = openIds.isEmpty() || openIds.contains(student.getWechatOpenid());
            if (match) {
                studentMapper.update(null, new LambdaUpdateWrapper<Student>()
                        .eq(Student::getId, student.getId())
                        .set(Student::getWechatOpenid, null));
            }
        }
    }

    private OAuthBindInvite activeInvite(Long orgId, Long studentId) {
        return inviteMapper.selectOne(new LambdaQueryWrapper<OAuthBindInvite>()
                .eq(OAuthBindInvite::getOrgId, orgId)
                .eq(OAuthBindInvite::getStudentId, studentId)
                .isNull(OAuthBindInvite::getRevokedAt)
                .isNull(OAuthBindInvite::getUsedAt)
                .gt(OAuthBindInvite::getExpiresAt, LocalDateTime.now())
                .orderByDesc(OAuthBindInvite::getId)
                .last("limit 1"));
    }

    private void revokeActiveInvites(Long orgId, Long studentId) {
        List<OAuthBindInvite> list = inviteMapper.selectList(new LambdaQueryWrapper<OAuthBindInvite>()
                .eq(OAuthBindInvite::getOrgId, orgId)
                .eq(OAuthBindInvite::getStudentId, studentId)
                .isNull(OAuthBindInvite::getRevokedAt)
                .isNull(OAuthBindInvite::getUsedAt)
                .gt(OAuthBindInvite::getExpiresAt, LocalDateTime.now()));
        for (OAuthBindInvite invite : list) {
            invite.setRevokedAt(LocalDateTime.now());
            inviteMapper.updateById(invite);
        }
    }

    private OAuthBindInvite resolveInvite(Long orgId, String token, String code) {
        OAuthBindInvite invite = null;
        if (notBlank(token)) {
            String text = token.trim();
            invite = findInviteByToken(text);
            if (invite == null) {
                // 模板消息 / 通知里的签名绑定链接（无状态）
                LoginLinkSigner.BindPayload payload = loginLinkSigner.verifyBindToken(text);
                if (!Objects.equals(payload.orgId(), orgId)) {
                    throw new BizException("绑定链接不属于当前机构");
                }
                Student student = studentMapper.selectById(payload.studentId());
                if (student == null || !Objects.equals(student.getOrgId(), orgId)) {
                    throw new BizException("绑定链接对应的学员不存在，请联系老师重新获取");
                }
                OAuthBindInvite synthetic = new OAuthBindInvite();
                synthetic.setOrgId(orgId);
                synthetic.setStudentId(payload.studentId());
                synthetic.setToken(text);
                synthetic.setExpiresAt(LocalDateTime.ofInstant(Instant.ofEpochSecond(payload.expiresAt()),
                        ZoneId.systemDefault()));
                return synthetic;
            }
        } else if (notBlank(code)) {
            invite = inviteMapper.selectOne(new LambdaQueryWrapper<OAuthBindInvite>()
                    .eq(OAuthBindInvite::getOrgId, orgId)
                    .eq(OAuthBindInvite::getCode, code.trim())
                    .isNull(OAuthBindInvite::getRevokedAt)
                    .isNull(OAuthBindInvite::getUsedAt)
                    .gt(OAuthBindInvite::getExpiresAt, LocalDateTime.now())
                    .orderByDesc(OAuthBindInvite::getId)
                    .last("limit 1"));
        }
        if (invite == null || !Objects.equals(invite.getOrgId(), orgId)
                || invite.getRevokedAt() != null || invite.getUsedAt() != null
                || invite.getExpiresAt() == null || invite.getExpiresAt().isBefore(LocalDateTime.now())) {
            throw new BizException("绑定码无效或已过期，请联系老师重新生成");
        }
        return invite;
    }

    /** 家长账号：优先按学员查，其次按家长手机号复用已有账号（同一家长多个孩子） */
    private SysUser resolveParentAccount(Org org, Student student) {
        SysUser parent = parentAccountService.find(org.getId(), student.getId());
        if (parent == null) {
            parentAccountService.ensure(student);
            parent = parentAccountService.find(org.getId(), student.getId());
            if (parent == null && notBlank(student.getParentPhone())) {
                parent = parentAccountService.findByPhone(org.getId(), student.getParentPhone());
            }
        }
        if (parent == null) {
            throw new BizException("该学员尚未填写家长手机号，请先联系老师完善学员档案");
        }
        return requireActiveUser(parent.getId(), org.getId());
    }

    private OAuthBindInvite findInviteByToken(String token) {
        if (!notBlank(token)) {
            return null;
        }
        return inviteMapper.selectOne(new LambdaQueryWrapper<OAuthBindInvite>()
                .eq(OAuthBindInvite::getToken, token.trim()).last("limit 1"));
    }

    private String nextInviteCode(Long orgId) {
        for (int i = 0; i < 20; i++) {
            String code = String.format("%06d", RANDOM.nextInt(1_000_000));
            OAuthBindInvite exists = inviteMapper.selectOne(new LambdaQueryWrapper<OAuthBindInvite>()
                    .eq(OAuthBindInvite::getOrgId, orgId)
                    .eq(OAuthBindInvite::getCode, code)
                    .isNull(OAuthBindInvite::getRevokedAt)
                    .isNull(OAuthBindInvite::getUsedAt)
                    .gt(OAuthBindInvite::getExpiresAt, LocalDateTime.now())
                    .last("limit 1"));
            if (exists == null) {
                return code;
            }
        }
        throw new BizException("生成绑定码失败，请重试");
    }

    private Map<String, Object> inviteView(OAuthBindInvite invite, Long orgId) {
        Org org = orgMapper.selectById(orgId);
        String url = wechatMpService.baseUrl() + "/login?invite=" + enc(invite.getToken())
                + "&org=" + enc(orgCode(org));
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("code", invite.getCode());
        view.put("token", invite.getToken());
        view.put("expiresAt", invite.getExpiresAt());
        view.put("url", url);
        view.put("qrDataUrl", qrDataUrl(url));
        return view;
    }

    private String qrDataUrl(String url) {
        try {
            byte[] png = qrCodeService.png(url, 320);
            return "data:image/png;base64," + Base64.getEncoder().encodeToString(png);
        } catch (Exception e) {
            return "";
        }
    }

    private Student requireStudent(Long orgId, Long studentId) {
        Student student = studentId == null ? null : studentMapper.selectById(studentId);
        if (student == null || !Objects.equals(student.getOrgId(), orgId)) {
            throw new BizException("学员不存在或不属于当前机构");
        }
        return student;
    }

    private SysUser requireUser(Long userId) {
        SysUser user = userId == null ? null : userMapper.selectById(userId);
        if (user == null) {
            throw new BizException(401, "账号不存在");
        }
        return user;
    }

    private SysUser requireActiveUser(Long userId, Long orgId) {
        SysUser user = userId == null ? null : userMapper.selectById(userId);
        if (user == null || (orgId != null && !Objects.equals(user.getOrgId(), orgId))) {
            throw new BizException(403, "绑定账号不存在或不属于当前机构");
        }
        if ("DISABLED".equalsIgnoreCase(user.getStatus())) {
            throw new BizException(403, "该账号已被停用，请联系企业管理员");
        }
        return user;
    }

    private String normalizeProvider(String provider) {
        String text = provider == null ? "" : provider.trim().toUpperCase();
        if (!PROVIDER_WECOM.equals(text) && !PROVIDER_WECHAT.equals(text)) {
            throw new BizException("不支持的绑定类型");
        }
        return text;
    }

    private JsonNode getJson(String url) {
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url)).timeout(Duration.ofSeconds(10)).GET().build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            return objectMapper.readTree(response.body());
        } catch (Exception e) {
            throw new BizException("连接企业微信服务器失败：" + e.getMessage());
        }
    }

    private String randomToken(int bytes) {
        byte[] buffer = new byte[bytes];
        RANDOM.nextBytes(buffer);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(buffer);
    }

    private static String enc(String raw) {
        return URLEncoder.encode(raw == null ? "" : raw, StandardCharsets.UTF_8);
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }
}
