package com.qiming.ai.wecom;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.entity.WecomConversationRead;
import com.qiming.ai.mapper.SysUserMapper;
import com.qiming.ai.mapper.WecomConversationReadMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 企微会话的个人级已读：未读 = 客户发来的 IN 消息里、位于本人已读水位之后的数量。
 * 水位按「机构 + 用户 + 客户」存，A 读过不影响 B；重复推送与乱序都不影响结果（只比消息 ID）。
 * 会话交接时新负责人的水位抬到「交接时最后一条我方 OUT」，交接前的历史不会一次性变成未读。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WecomReadService {

    /** 单会话未读上限：家长连续发很多消息时角标按 99 封顶 */
    public static final int MAX_UNREAD_PER_CUSTOMER = 99;

    /** 角标总数缓存：多个入口高频取数时少打几次库，写水位 / 负责人变更后立即失效 */
    private static final long CACHE_TTL_MILLIS = 4_000;

    private final WecomConversationReadMapper readMapper;
    private final JdbcTemplate jdbcTemplate;
    private final SysUserMapper userMapper;

    private final Map<String, CachedUnread> totalCache = new ConcurrentHashMap<>();

    private record CachedUnread(long value, long expireAt) {
    }

    /**
     * 会话维度未读：key = externalUserId|openKfId，同一家长咨询多个客服时各会话各自显示未读
     */
    public static String conversationKey(String externalUserId, String openKfId) {
        return (externalUserId == null ? "" : externalUserId) + "|" + (openKfId == null ? "" : openKfId);
    }

    public Map<String, Integer> unreadByConversation(Long orgId, Long userId, Collection<String> externalUserIds) {
        List<String> ids = externalUserIds == null ? List.of() : externalUserIds.stream()
                .filter(id -> id != null && !id.isBlank())
                .distinct()
                .toList();
        if (ids.isEmpty() || userId == null) {
            return Map.of();
        }
        String placeholders = String.join(",", Collections.nCopies(ids.size(), "?"));
        String sql = "SELECT m.external_user_id, COALESCE(m.open_kf_id, '') AS kf_id, COUNT(*) FROM wecom_message m "
                + "LEFT JOIN wecom_conversation_read r ON r.org_id = m.org_id AND r.user_id = ? "
                + "AND r.external_user_id = m.external_user_id "
                + "WHERE m.org_id = ? AND m.direction = 'IN' AND m.external_user_id IN (" + placeholders + ") "
                + "AND m.id > COALESCE(r.last_read_message_id, 0) "
                + "GROUP BY m.external_user_id, COALESCE(m.open_kf_id, '')";
        List<Object> args = new ArrayList<>();
        args.add(userId);
        args.add(orgId);
        args.addAll(ids);
        Map<String, Integer> result = new LinkedHashMap<>();
        RowCallbackHandler handler = rs -> result.put(conversationKey(rs.getString(1), rs.getString(2)),
                Math.min(rs.getInt(3), MAX_UNREAD_PER_CUSTOMER));
        jdbcTemplate.query(sql, handler, args.toArray());
        return result;
    }

    /**
     * 批量取个人未读数：key = externalUserId，value = 未读条数（没读过的客户按 0 水位算）
     */
    public Map<String, Integer> unreadByCustomer(Long orgId, Long userId, Collection<String> externalUserIds) {
        List<String> ids = externalUserIds == null ? List.of() : externalUserIds.stream()
                .filter(id -> id != null && !id.isBlank())
                .distinct()
                .toList();
        if (ids.isEmpty() || userId == null) {
            return Map.of();
        }
        String placeholders = String.join(",", Collections.nCopies(ids.size(), "?"));
        String sql = "SELECT m.external_user_id, COUNT(*) FROM wecom_message m "
                + "LEFT JOIN wecom_conversation_read r ON r.org_id = m.org_id AND r.user_id = ? "
                + "AND r.external_user_id = m.external_user_id "
                + "WHERE m.org_id = ? AND m.direction = 'IN' AND m.external_user_id IN (" + placeholders + ") "
                + "AND m.id > COALESCE(r.last_read_message_id, 0) "
                + "GROUP BY m.external_user_id";
        List<Object> args = new ArrayList<>();
        args.add(userId);
        args.add(orgId);
        args.addAll(ids);
        Map<String, Integer> result = new LinkedHashMap<>();
        RowCallbackHandler handler = rs -> result.put(rs.getString(1),
                Math.min(rs.getInt(2), MAX_UNREAD_PER_CUSTOMER));
        jdbcTemplate.query(sql, handler, args.toArray());
        return result;
    }

    public int unreadForCustomer(Long orgId, Long userId, String externalUserId) {
        if (externalUserId == null || externalUserId.isBlank()) {
            return 0;
        }
        return unreadByCustomer(orgId, userId, List.of(externalUserId)).getOrDefault(externalUserId, 0);
    }

    /**
     * 当前登录人的企微未读总数；visible 为 null 表示不限客户（校长 / 平台管理员）。
     * 每个会话按 {@link #MAX_UNREAD_PER_CUSTOMER} 封顶后求和，和列表里的单会话未读保持同一口径。
     */
    public long totalUnread(Long orgId, Long userId, Set<String> visible) {
        if (userId == null || (visible != null && visible.isEmpty())) {
            return 0;
        }
        String key = cacheKey(orgId, userId, visible);
        long now = System.currentTimeMillis();
        CachedUnread cached = totalCache.get(key);
        if (cached != null && cached.expireAt() > now) {
            return cached.value();
        }
        // 新账号 / 升级后才出现的客户没有历史水位：先按「最后一条我方 OUT」补一次基线，
        // 否则角标会把全部历史消息算成未读。已有水位、校长 / 平台管理员都不受影响
        if (visible != null) {
            ensureBaseline(orgId, userId, visible);
        }
        StringBuilder sql = new StringBuilder("SELECT m.external_user_id, COUNT(*) FROM wecom_message m "
                + "LEFT JOIN wecom_conversation_read r ON r.org_id = m.org_id AND r.user_id = ? "
                + "AND r.external_user_id = m.external_user_id "
                + "WHERE m.org_id = ? AND m.direction = 'IN' AND m.id > COALESCE(r.last_read_message_id, 0)");
        List<Object> args = new ArrayList<>();
        args.add(userId);
        args.add(orgId);
        if (visible != null) {
            sql.append(" AND m.external_user_id IN (")
                    .append(String.join(",", Collections.nCopies(visible.size(), "?")))
                    .append(")");
            args.addAll(visible);
        }
        sql.append(" GROUP BY m.external_user_id");
        long[] total = {0};
        RowCallbackHandler handler = rs -> total[0] += Math.min(rs.getLong(2), MAX_UNREAD_PER_CUSTOMER);
        jdbcTemplate.query(sql.toString(), handler, args.toArray());
        totalCache.put(key, new CachedUnread(total[0], now + CACHE_TTL_MILLIS));
        return total[0];
    }

    /**
     * 推进当前用户对某个客户的已读水位，返回推进后的权威未读数。
     * lastReadMessageId 为空表示「整个会话都看过了」；水位只增不减，且不会超过该客户现有最大消息 ID。
     */
    @Transactional
    public int markRead(Long orgId, Long userId, String externalUserId, Long lastReadMessageId) {
        if (userId == null || externalUserId == null || externalUserId.isBlank()) {
            return 0;
        }
        Long maxMessageId = jdbcTemplate.queryForObject(
                "SELECT MAX(id) FROM wecom_message WHERE org_id = ? AND external_user_id = ?",
                Long.class, orgId, externalUserId);
        if (maxMessageId == null) {
            return 0;
        }
        long target = lastReadMessageId == null || lastReadMessageId <= 0
                ? maxMessageId
                : Math.min(lastReadMessageId, maxMessageId);
        advance(orgId, userId, externalUserId, target);
        invalidateTotal(orgId, userId);
        return unreadForCustomer(orgId, userId, externalUserId);
    }

    /**
     * 当前用户全部已读：每个客户的水位推进到该客户最新一条消息，返回推进了多少个客户
     */
    @Transactional
    public int readAll(Long orgId, Long userId, Set<String> visible) {
        if (visible != null && visible.isEmpty()) {
            return 0;
        }
        StringBuilder sql = new StringBuilder("SELECT external_user_id, MAX(id) AS max_id FROM wecom_message "
                + "WHERE org_id = ? AND direction = 'IN'");
        List<Object> args = new ArrayList<>();
        args.add(orgId);
        if (visible != null) {
            sql.append(" AND external_user_id IN (")
                    .append(String.join(",", Collections.nCopies(visible.size(), "?")))
                    .append(")");
            args.addAll(visible);
        }
        sql.append(" GROUP BY external_user_id");
        List<Map<String, Object>> rows = jdbcTemplate.queryForList(sql.toString(), args.toArray());
        int cleared = 0;
        for (Map<String, Object> row : rows) {
            String externalUserId = String.valueOf(row.get("external_user_id"));
            Number maxId = (Number) row.get("max_id");
            if (maxId == null) {
                continue;
            }
            if (advance(orgId, userId, externalUserId, maxId.longValue())) {
                cleared++;
            }
        }
        invalidateTotal(orgId, userId);
        return cleared;
    }

    /**
     * 负责人变更（会话交接）：把新负责人的已读水位抬到「交接时最后一条我方 OUT」，只增不减。
     * 交接前的历史不算未读，交接后客户再发消息才会逐条计未读。
     * 校长 / 平台管理员不重置、不新增，直接跳过；异常只记日志，不影响已经完成的归属变更。
     *
     * @param at 交接时间，基线只取这个时间点之前的我方回复
     * @return 是否真的写了水位
     */
    public boolean onOwnerChanged(Long orgId, String externalUserId, Long newOwnerId, String source, LocalDateTime at) {
        if (orgId == null || newOwnerId == null || externalUserId == null || externalUserId.isBlank()) {
            return false;
        }
        try {
            if (privileged(newOwnerId)) {
                return false;
            }
            Long baseline = lastOutMessageIds(orgId, List.of(externalUserId),
                    at == null ? LocalDateTime.now() : at).get(externalUserId);
            if (baseline == null) {
                return false;
            }
            if (!advance(orgId, newOwnerId, externalUserId, baseline)) {
                return false;
            }
            invalidateTotal(orgId, newOwnerId);
            log.info("wecom handover baseline written org={} user={} external={} source={} messageId={}",
                    orgId, newOwnerId, externalUserId, source, baseline);
            return true;
        } catch (Exception e) {
            log.warn("wecom handover baseline failed org={} user={} external={} source={}: {}",
                    orgId, newOwnerId, externalUserId, source, e.getMessage());
            return false;
        }
    }

    /**
     * 批量交接：离职交接一次转几十上百个客户时按 externalUserId 去重、一次性算基线并 upsert，
     * 线索与学员同时指向同一个微信客户也只写一次
     */
    public int onOwnerChangedBatch(Long orgId, Collection<String> externalUserIds, Long newOwnerId,
                                   String source, LocalDateTime at) {
        List<String> ids = externalUserIds == null ? List.of() : externalUserIds.stream()
                .filter(id -> id != null && !id.isBlank())
                .distinct()
                .toList();
        if (orgId == null || newOwnerId == null || ids.isEmpty()) {
            return 0;
        }
        try {
            if (privileged(newOwnerId)) {
                return 0;
            }
            Map<String, Long> baselines = lastOutMessageIds(orgId, ids,
                    at == null ? LocalDateTime.now() : at);
            if (baselines.isEmpty()) {
                return 0;
            }
            Map<String, Long> current = existingWatermarks(orgId, newOwnerId, baselines.keySet());
            int written = 0;
            for (Map.Entry<String, Long> entry : baselines.entrySet()) {
                Long existing = current.get(entry.getKey());
                if (existing == null) {
                    // 新账号 / 新客户没有水位：直接插入，省掉一次回读（并发重复插入由唯一索引兜底）
                    if (insertWatermark(orgId, newOwnerId, entry.getKey(), entry.getValue())) {
                        written++;
                    }
                    continue;
                }
                if (entry.getValue() <= existing) {
                    continue;
                }
                if (advance(orgId, newOwnerId, entry.getKey(), entry.getValue())) {
                    written++;
                }
            }
            if (written > 0) {
                invalidateTotal(orgId, newOwnerId);
                log.info("wecom handover baseline batch org={} user={} source={} written={}/{}",
                        orgId, newOwnerId, source, written, ids.size());
            }
            return written;
        } catch (Exception e) {
            log.warn("wecom handover baseline batch failed org={} user={} source={}: {}",
                    orgId, newOwnerId, source, e.getMessage());
            return 0;
        }
    }

    /**
     * 列表 / 角标兜底：负责人变更时基线没写成功，或账号是升级之后才建的（升级播种只覆盖当时已存在的账号），
     * 首次访问时按当前最后一条我方 OUT 补一次，避免新账号看到全量历史未读。
     * 已有水位的客户一律不动；校长 / 平台管理员不补。
     */
    public void ensureBaseline(Long orgId, Long userId, Collection<String> externalUserIds) {
        if (orgId == null || userId == null || externalUserIds == null || externalUserIds.isEmpty()) {
            return;
        }
        try {
            List<String> ids = externalUserIds.stream()
                    .filter(id -> id != null && !id.isBlank())
                    .distinct()
                    .toList();
            if (ids.isEmpty()) {
                return;
            }
            // 绝大多数请求都已有水位：先查水位，只有确实缺的客户才去算基线，避免每次打开列表都多打几次库
            Set<String> existing = existingWatermarks(orgId, userId, ids).keySet();
            List<String> missing = ids.stream().filter(id -> !existing.contains(id)).toList();
            if (missing.isEmpty() || privileged(userId)) {
                return;
            }
            onOwnerChangedBatch(orgId, missing, userId, "LIST_FALLBACK", LocalDateTime.now());
        } catch (Exception e) {
            log.warn("wecom handover baseline fallback failed org={} user={}: {}", orgId, userId, e.getMessage());
        }
    }

    /**
     * 交接基线：每个客户在交接时间点之前「最后一条我方 OUT」，按 (send_time, id) 比较取最大
     */
    private Map<String, Long> lastOutMessageIds(Long orgId, Collection<String> externalUserIds, LocalDateTime at) {
        List<String> ids = new ArrayList<>(externalUserIds);
        if (ids.isEmpty()) {
            return Map.of();
        }
        String placeholders = String.join(",", Collections.nCopies(ids.size(), "?"));
        String sql = "SELECT external_user_id, id FROM ("
                + "SELECT external_user_id, id, ROW_NUMBER() OVER (PARTITION BY external_user_id "
                + "ORDER BY COALESCE(send_time, created_at) DESC, id DESC) AS rn "
                + "FROM wecom_message WHERE org_id = ? AND direction = 'OUT' AND (send_time IS NULL OR send_time <= ?) "
                + "AND external_user_id IN (" + placeholders + ")) t WHERE rn = 1";
        List<Object> args = new ArrayList<>();
        args.add(orgId);
        args.add(at);
        args.addAll(ids);
        Map<String, Long> result = new LinkedHashMap<>();
        RowCallbackHandler handler = rs -> result.put(rs.getString(1), rs.getLong(2));
        jdbcTemplate.query(sql, handler, args.toArray());
        return result;
    }

    /**
     * 当前用户对这批客户已有的水位
     */
    private Map<String, Long> existingWatermarks(Long orgId, Long userId, Collection<String> externalUserIds) {
        List<String> ids = new ArrayList<>(externalUserIds);
        if (ids.isEmpty()) {
            return Map.of();
        }
        String placeholders = String.join(",", Collections.nCopies(ids.size(), "?"));
        List<Object> args = new ArrayList<>();
        args.add(orgId);
        args.add(userId);
        args.addAll(ids);
        Map<String, Long> result = new LinkedHashMap<>();
        RowCallbackHandler handler = rs -> result.put(rs.getString(1),
                rs.getLong(2));
        jdbcTemplate.query("SELECT external_user_id, last_read_message_id FROM wecom_conversation_read "
                + "WHERE org_id = ? AND user_id = ? AND external_user_id IN (" + placeholders + ")",
                handler, args.toArray());
        return result;
    }

    /**
     * 校长 / 平台管理员不参与会话交接：不重置、不新增、不清零
     */
    private boolean privileged(Long userId) {
        SysUser user = userMapper.selectById(userId);
        return user != null && ("BOSS".equals(user.getRole()) || "PLATFORM_ADMIN".equals(user.getRole()));
    }

    private String cacheKey(Long orgId, Long userId, Set<String> visible) {
        int scope = visible == null ? 0 : new TreeSet<>(visible).hashCode();
        return orgId + ":" + userId + ":" + (visible == null ? "ALL" : scope + "/" + visible.size());
    }

    private void invalidateTotal(Long orgId, Long userId) {
        if (orgId == null || userId == null) {
            return;
        }
        String prefix = orgId + ":" + userId + ":";
        totalCache.keySet().removeIf(key -> key.startsWith(prefix));
    }

    /**
     * 写入一条新水位；并发下已被别的请求插入时退回「只增不减」的更新
     */
    private boolean insertWatermark(Long orgId, Long userId, String externalUserId, long messageId) {
        LocalDateTime now = LocalDateTime.now();
        WecomConversationRead row = new WecomConversationRead();
        row.setOrgId(orgId);
        row.setUserId(userId);
        row.setExternalUserId(externalUserId);
        row.setLastReadMessageId(messageId);
        row.setLastReadAt(now);
        row.setCreatedAt(now);
        row.setUpdatedAt(now);
        try {
            readMapper.insert(row);
            return true;
        } catch (DuplicateKeyException e) {
            return advance(orgId, userId, externalUserId, messageId);
        }
    }

    /**
     * 水位前进；返回是否真的写入（用于统计「全部已读」清掉了几个会话）
     */
    private boolean advance(Long orgId, Long userId, String externalUserId, long messageId) {
        LocalDateTime now = LocalDateTime.now();
        WecomConversationRead row = find(orgId, userId, externalUserId);
        if (row == null) {
            row = new WecomConversationRead();
            row.setOrgId(orgId);
            row.setUserId(userId);
            row.setExternalUserId(externalUserId);
            row.setLastReadMessageId(messageId);
            row.setLastReadAt(now);
            row.setCreatedAt(now);
            row.setUpdatedAt(now);
            try {
                readMapper.insert(row);
                return true;
            } catch (DuplicateKeyException e) {
                // 并发下另一请求已插入：回读后按「只增不减」再更新一次
                row = find(orgId, userId, externalUserId);
                if (row == null) {
                    return false;
                }
            }
        }
        long current = row.getLastReadMessageId() == null ? 0 : row.getLastReadMessageId();
        if (messageId <= current) {
            return false;
        }
        row.setLastReadMessageId(messageId);
        row.setLastReadAt(now);
        row.setUpdatedAt(now);
        readMapper.updateById(row);
        return true;
    }

    private WecomConversationRead find(Long orgId, Long userId, String externalUserId) {
        return readMapper.selectOne(new LambdaQueryWrapper<WecomConversationRead>()
                .eq(WecomConversationRead::getOrgId, orgId)
                .eq(WecomConversationRead::getUserId, userId)
                .eq(WecomConversationRead::getExternalUserId, externalUserId)
                .last("limit 1"));
    }
}
