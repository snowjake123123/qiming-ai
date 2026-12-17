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

    /**
     * 只读当前登录人，未登录时返回 null。
     * 定时任务、支付回调等无登录态场景需要记录「谁触发的」，不能用会抛 401 的 get()
     */
    public static LoginUser current() {
        return HOLDER.get();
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
