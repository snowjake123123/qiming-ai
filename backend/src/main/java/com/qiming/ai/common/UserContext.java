package com.qiming.ai.common;

public final class UserContext {

    private static final ThreadLocal<LoginUser> HOLDER = new ThreadLocal<>();

    private UserContext() {
    }

    public static void set(LoginUser user) {
        HOLDER.set(user);
    }

    public static LoginUser get() {
        LoginUser user = HOLDER.get();
        if (user == null) {
            throw new BizException(401, "未登录或登录已过期");
        }
        return user;
    }

    public static Long orgId() {
        return get().orgId();
    }

    public static Long userId() {
        return get().id();
    }

    public static void clear() {
        HOLDER.remove();
    }
}
