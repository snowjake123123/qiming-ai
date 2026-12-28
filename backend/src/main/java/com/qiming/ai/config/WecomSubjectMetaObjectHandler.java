package com.qiming.ai.config;

import com.baomidou.mybatisplus.core.handlers.MetaObjectHandler;
import lombok.RequiredArgsConstructor;
import org.apache.ibatis.reflection.MetaObject;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * 企微会话/消息/客服账号写入时自动补齐企业主体 corp_id / access_mode，
 * 避免各业务入口漏写导致换主体后新旧会话串在一起。
 */
@Component
@RequiredArgsConstructor
public class WecomSubjectMetaObjectHandler implements MetaObjectHandler {

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void insertFill(MetaObject metaObject) {
        if (!metaObject.hasSetter("corpId") || !metaObject.hasGetter("orgId")) {
            return;
        }
        Object existing = metaObject.hasGetter("corpId") ? getFieldValByName("corpId", metaObject) : null;
        if (existing != null && !String.valueOf(existing).isBlank()) {
            return;
        }
        Object orgValue = getFieldValByName("orgId", metaObject);
        if (!(orgValue instanceof Number)) {
            return;
        }
        long orgId = ((Number) orgValue).longValue();
        String openKfId = "";
        if (metaObject.hasGetter("openKfId")) {
            Object kfValue = getFieldValByName("openKfId", metaObject);
            openKfId = kfValue == null ? "" : String.valueOf(kfValue).trim();
        }
        String[] subject = resolve(orgId, openKfId);
        setFieldValByName("corpId", subject[0], metaObject);
        if (metaObject.hasSetter("accessMode")) {
            setFieldValByName("accessMode", subject[1], metaObject);
        }
    }

    @Override
    public void updateFill(MetaObject metaObject) {
        // 更新不覆盖已有主体
    }

    private String[] resolve(long orgId, String openKfId) {
        try {
            if (!openKfId.isBlank()) {
                List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                        "SELECT corp_id, access_mode FROM wecom_kf WHERE org_id = ? AND open_kf_id = ? LIMIT 1",
                        orgId, openKfId);
                if (!rows.isEmpty()) {
                    String corp = text(rows.get(0).get("corp_id"));
                    String mode = text(rows.get(0).get("access_mode"));
                    if (!corp.isBlank()) {
                        return new String[]{corp, mode.isBlank() ? "SELF" : mode};
                    }
                }
            }
            List<Map<String, Object>> configs = jdbcTemplate.queryForList(
                    "SELECT corp_id, COALESCE(NULLIF(access_mode, ''), 'SELF') AS access_mode "
                            + "FROM wecom_access_config WHERE org_id = ? ORDER BY id DESC LIMIT 1", orgId);
            if (configs.isEmpty()) {
                configs = jdbcTemplate.queryForList(
                        "SELECT corp_id, COALESCE(NULLIF(access_mode, ''), 'SELF') AS access_mode "
                                + "FROM wecom_config WHERE org_id = ? ORDER BY id DESC LIMIT 1", orgId);
            }
            if (!configs.isEmpty()) {
                String corp = text(configs.get(0).get("corp_id"));
                String mode = text(configs.get(0).get("access_mode"));
                if (!corp.isBlank()) {
                    return new String[]{corp, mode.isBlank() ? "SELF" : mode};
                }
            }
        } catch (Exception ignored) {
            // 回填失败不阻断业务写入
        }
        return new String[]{"LEGACY", "LEGACY"};
    }

    private String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }
}
