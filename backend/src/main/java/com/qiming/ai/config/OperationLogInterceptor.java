package com.qiming.ai.config;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * 审计日志计时：进入接口时记下开始时间，由 OperationLogAdvice 在响应写出前落库
 */
@Component
public class OperationLogInterceptor implements HandlerInterceptor {

    public static final String START_ATTR = "qm_audit_start";

    /** 业务接口可写入补充说明（如代登录事由），落审计时替换默认的「成功」 */
    public static final String AUDIT_DETAIL_ATTR = "qm_audit_detail";

    /** 平台管理员跨企业调整时，审计记录归属到目标企业（操作人信息仍取自当前登录人） */
    public static final String AUDIT_ORG_ATTR = "qm_audit_org";

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        request.setAttribute(START_ATTR, System.currentTimeMillis());
        return true;
    }
}
