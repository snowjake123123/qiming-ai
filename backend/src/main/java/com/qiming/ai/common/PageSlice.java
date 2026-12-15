package com.qiming.ai.common;

import java.util.List;

/**
 * 列表分页的统一校验与切片：page 缺省表示沿用旧行为返回全部，
 * 一旦显式传了 page，就必须按 size 切片，避免「传了分页参数却返回全量」。
 */
public final class PageSlice {

    private PageSlice() {
    }

    public static void validate(Integer page, Integer size, int maxSize) {
        if (page != null && page < 1) {
            throw new BizException(400, "页码从 1 开始");
        }
        if (size != null && (size < 1 || size > maxSize)) {
            throw new BizException(400, "每页数量需在 1~" + maxSize + " 之间");
        }
    }

    public static <T> List<T> slice(List<T> all, Integer page, Integer size) {
        if (page == null || all == null) {
            return all;
        }
        int pageSize = size == null ? 20 : size;
        int from = Math.min((page - 1) * pageSize, all.size());
        int to = Math.min(from + pageSize, all.size());
        return all.subList(from, to);
    }
}
