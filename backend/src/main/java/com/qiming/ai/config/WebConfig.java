package com.qiming.ai.config;

import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
@RequiredArgsConstructor
public class WebConfig implements WebMvcConfigurer {

    private final AuthInterceptor authInterceptor;
    private final com.qiming.ai.config.WecomAccessInterceptor wecomAccessInterceptor;
    private final com.qiming.ai.config.ParentAccessInterceptor parentAccessInterceptor;
    private final com.qiming.ai.config.OperationLogInterceptor operationLogInterceptor;
    private final ActionInterceptor actionInterceptor;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        // 企微 AI 助理内部接口由网关发起，没有登录态，靠 HMAC 签名 + 来源限制保证安全
        registry.addInterceptor(authInterceptor)
                .addPathPatterns("/api/**")
                .excludePathPatterns("/api/auth/login", "/api/auth/login-config",
                        "/api/auth/oauth/wecom/authorize", "/api/auth/oauth/wecom/callback",
                        "/api/auth/oauth/wechat/authorize", "/api/auth/oauth/wechat/callback",
                        "/api/auth/oauth/wechat/invite/**", "/api/auth/oauth/wechat/signed-bind/**",
                        "/api/auth/oauth/exchange",
                        "/api/health", "/api/public/**",
                        "/api/internal/**",
                        "/api/wecom/callback", "/api/wecom/callback/**",
                        "/api/wecom/customer-callback", "/api/wecom/customer-callback/**",
                        "/api/wecom/provider/command-callback", "/api/wecom/provider/data-callback",
                        // 支付回调由第三方发起，没有登录态，靠验签保证安全
                        "/api/payments/notify/**", "/api/pay/notify/**", "/api/pay/alipay/redirect/**", "/api/msg/receipt/sms");
        // 动作权限在认证之后执行，只拦截带 @RequireAction 的接口
        registry.addInterceptor(actionInterceptor)
                .addPathPatterns("/api/**")
                .excludePathPatterns("/api/auth/login", "/api/auth/login-config",
                        "/api/auth/oauth/wecom/authorize", "/api/auth/oauth/wecom/callback",
                        "/api/auth/oauth/wechat/authorize", "/api/auth/oauth/wechat/callback",
                        "/api/auth/oauth/wechat/invite/**", "/api/auth/oauth/wechat/signed-bind/**",
                        "/api/auth/oauth/exchange",
                        "/api/health", "/api/public/**",
                        "/api/internal/**",
                        "/api/wecom/callback", "/api/wecom/callback/**",
                        "/api/wecom/customer-callback", "/api/wecom/customer-callback/**",
                        "/api/wecom/provider/command-callback", "/api/wecom/provider/data-callback",
                        "/api/payments/notify/**", "/api/pay/notify/**", "/api/pay/alipay/redirect/**", "/api/msg/receipt/sms");
        registry.addInterceptor(parentAccessInterceptor)
                .addPathPatterns("/api/**")
                .excludePathPatterns("/api/auth/login", "/api/auth/login-config",
                        "/api/auth/oauth/wecom/authorize", "/api/auth/oauth/wecom/callback",
                        "/api/auth/oauth/wechat/authorize", "/api/auth/oauth/wechat/callback",
                        "/api/auth/oauth/wechat/invite/**", "/api/auth/oauth/wechat/signed-bind/**",
                        "/api/auth/oauth/exchange",
                        "/api/health", "/api/public/**",
                        "/api/internal/**",
                        "/api/wecom/callback", "/api/wecom/callback/**",
                        "/api/wecom/customer-callback", "/api/wecom/customer-callback/**",
                        "/api/wecom/provider/command-callback", "/api/wecom/provider/data-callback",
                        "/api/payments/notify/**", "/api/pay/notify/**", "/api/pay/alipay/redirect/**", "/api/msg/receipt/sms");
        registry.addInterceptor(wecomAccessInterceptor)
                .addPathPatterns("/api/wecom/**")
                .excludePathPatterns("/api/wecom/callback", "/api/wecom/callback/**",
                        "/api/wecom/customer-callback", "/api/wecom/customer-callback/**",
                        "/api/wecom/provider/command-callback", "/api/wecom/provider/data-callback");
        // 操作审计只负责计时，落库在 OperationLogAdvice 里做
        registry.addInterceptor(operationLogInterceptor)
                .addPathPatterns("/api/**");
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/api/**")
                .allowedOriginPatterns("*")
                .allowedMethods("GET", "POST", "PUT", "DELETE", "OPTIONS")
                .allowedHeaders("*")
                .maxAge(3600);
    }
}
