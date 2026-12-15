package com.qiming.ai.common;

/**
 * 当前请求生效的校区：校长 / 平台管理员可用请求头 X-Campus-Id 切换，其他角色锁定自己的校区。
 * null 表示不限校区（看全企业）。
 */
public final class CampusContext {

    private static final ThreadLocal<Long> HOLDER = new ThreadLocal<>();

    private CampusContext() {
    }

    public static void set(Long campusId) {
        HOLDER.set(campusId);
    }

    public static Long get() {
        return HOLDER.get();
    }

    public static void clear() {
        HOLDER.remove();
    }
}
