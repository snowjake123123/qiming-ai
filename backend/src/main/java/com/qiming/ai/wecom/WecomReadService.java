package com.qiming.ai.wecom;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.entity.WecomConversationRead;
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

/**
 * 企微会话的个人级已读：未读 = 客户发来的 IN 消息里、位于本人已读水位之后的数量。
 * 水位按「机构 + 用户 + 客户」存，A 读过不影响 B；重复推送与乱序都不影响结果（只比消息 ID）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class WecomReadService {

    private final WecomConversationReadMapper readMapper;
    private final JdbcTemplate jdbcTemplate;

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
        RowCallbackHandler handler = rs -> result.put(rs.getString(1), rs.getInt(2));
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
     * 当前登录人的企微未读总数；visible 为 null 表示不限客户（校长 / 平台管理员）
     */
    public long totalUnread(Long orgId, Long userId, Set<String> visible) {
        if (visible != null && visible.isEmpty()) {
            return 0;
        }
        StringBuilder sql = new StringBuilder("SELECT COUNT(*) FROM wecom_message m "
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
        Long count = jdbcTemplate.queryForObject(sql.toString(), Long.class, args.toArray());
        return count == null ? 0 : count;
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
        return cleared;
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
