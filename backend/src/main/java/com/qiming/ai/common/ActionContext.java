package com.qiming.ai.common;

/**
 * 当前请求命中的动作编码（由 {@code ActionInterceptor} 写入）。
 *
 * <p>旧的角色判断（requireManager 等）在 DENY 模式下需要知道“这次请求的动作是否已被动作矩阵放行”，
 * 以便让动作矩阵成为唯一事实来源；LOG 模式下本上下文存在但不会被用来放宽权限。</p>
 */
public final class ActionContext {

    private static final ThreadLocal<String> HOLDER = new ThreadLocal<>();

    private ActionContext() {
    }

    public static void set(String code) {
        HOLDER.set(code);
    }

    public static String get() {
        return HOLDER.get();
    }

    public static void clear() {
        HOLDER.remove();
    }
}
