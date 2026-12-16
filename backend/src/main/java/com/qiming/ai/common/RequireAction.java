package com.qiming.ai.common;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 标记需要动作权限的接口。拦截逻辑统一在 {@code ActionInterceptor}，
 * 各 Controller 不再自己写 {@code if (role == ...)} 判断（旧方法保留签名、内部委托）。
 */
@Target({ElementType.METHOD, ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
public @interface RequireAction {

    /** 动作编码，如 refund.approve；字典见 {@link ActionCatalog} */
    String value();
}
