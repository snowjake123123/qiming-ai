package com.qiming.ai.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qiming.ai.common.BizException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * P1-9 自定义角色与字段级权限（最小版）。
 *
 * 配置存在 org_setting.setting_key = permission_matrix，值为：
 * {"roles":{"SALES":{"label":"招生顾问","menus":["/pc/leads"],"actions":["lead.release"],
 * "export":false,"fields":{"studentPhone":false}}}}
 * - 校长 / 平台管理员始终全量，不读配置也不可编辑；
 * - menus 为空表示不限制（按该角色默认菜单展示），避免升级后老机构菜单被清空；
 * - 自定义角色只用于配置（菜单、导出、敏感字段），不改变登录账号的角色枚举。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PermissionService {

    /** 权限矩阵在 org_setting 里的 key */
    public static final String KEY_PERMISSION_MATRIX = "permission_matrix";
    /** 敏感字段：家长手机号 */
    public static final String FIELD_STUDENT_PHONE = "studentPhone";
    /** 始终全量、不可编辑的内置角色 */
    public static final List<String> FULL_ROLES = List.of("BOSS", "PLATFORM_ADMIN");
    /** 账号角色枚举里可以配置权限的角色（不是自定义角色） */
    private static final Map<String, String> SYSTEM_ROLE_LABELS = new LinkedHashMap<>();
    /** 可由前端勾选的 PC 菜单目录：path → 名称 */
    private static final Map<String, String> MENU_CATALOG = new LinkedHashMap<>();
    /** 单个矩阵 JSON 的长度上限，与 org_setting.setting_value 迁移后的列宽一致 */
    private static final int MAX_MATRIX_LENGTH = 4000;

    static {
        SYSTEM_ROLE_LABELS.put("SALES", "招生顾问");
        SYSTEM_ROLE_LABELS.put("TEACHER", "老师");

        MENU_CATALOG.put("/pc/dashboard", "经营工作台");
        MENU_CATALOG.put("/pc/todos", "待办中心");
        MENU_CATALOG.put("/pc/channels", "渠道活码");
        MENU_CATALOG.put("/pc/intake", "线索接入");
        MENU_CATALOG.put("/pc/leads", "线索公海");
        MENU_CATALOG.put("/pc/dormant", "沉睡客户");
        MENU_CATALOG.put("/pc/wecom", "企微会话");
        MENU_CATALOG.put("/pc/quality", "企微质检");
        MENU_CATALOG.put("/pc/scripts", "销售话术库");
        MENU_CATALOG.put("/pc/trials", "试听转化");
        MENU_CATALOG.put("/pc/referrals", "转介绍奖励");
        MENU_CATALOG.put("/pc/assets", "礼品与体验课");
        MENU_CATALOG.put("/pc/marketing", "内容工厂");
        MENU_CATALOG.put("/pc/marketing-data", "营销数据");
        MENU_CATALOG.put("/pc/courses", "课程与教材");
        MENU_CATALOG.put("/pc/coursewares", "课件库");
        MENU_CATALOG.put("/pc/lessons", "AI 助教备课");
        MENU_CATALOG.put("/pc/courseware-review", "教研审核");
        MENU_CATALOG.put("/pc/courseware-logs", "课件访问日志");
        MENU_CATALOG.put("/pc/campuses", "校区管理");
        MENU_CATALOG.put("/pc/classes", "班级与排课");
        MENU_CATALOG.put("/pc/schedule-board", "智能排课");
        MENU_CATALOG.put("/pc/one-on-one", "1对1 排课");
        MENU_CATALOG.put("/pc/students", "学员档案");
        MENU_CATALOG.put("/pc/leave", "请假审批");
        MENU_CATALOG.put("/pc/makeups", "补课管理");
        MENU_CATALOG.put("/pc/student-changes", "学员异动");
        MENU_CATALOG.put("/pc/todos", "待办");
        MENU_CATALOG.put("/pc/message-center", "消息");
        MENU_CATALOG.put("/pc/checkin", "打卡纠音");
        MENU_CATALOG.put("/pc/feedback", "课后反馈");
        MENU_CATALOG.put("/pc/homework", "作业批改");
        MENU_CATALOG.put("/pc/album", "课堂相册");
        MENU_CATALOG.put("/pc/assessments", "课后测评");
        MENU_CATALOG.put("/pc/assessment", "潜能测评");
        MENU_CATALOG.put("/pc/growth", "成长档案");
        MENU_CATALOG.put("/pc/survey", "满意度调查");
        MENU_CATALOG.put("/pc/parent-meetings", "家长会记录");
        MENU_CATALOG.put("/pc/orders", "收费与课时");
        MENU_CATALOG.put("/pc/renewals", "续费管理");
        MENU_CATALOG.put("/pc/inventory", "教具库存");
        MENU_CATALOG.put("/pc/purchase", "采购单");
        MENU_CATALOG.put("/pc/notices", "上课提醒");
        MENU_CATALOG.put("/pc/reports", "教务报表");
        MENU_CATALOG.put("/pc/payroll", "教师课酬");
        MENU_CATALOG.put("/pc/staff", "员工与岗位");
        MENU_CATALOG.put("/pc/wecom-accounts", "客服账号");
        MENU_CATALOG.put("/pc/wechat-mp", "微信触达");
        MENU_CATALOG.put("/pc/knowledge", "机构知识库");
        MENU_CATALOG.put("/pc/import", "数据导入");
        MENU_CATALOG.put("/pc/credits", "积分与套餐");
        MENU_CATALOG.put("/pc/settings", "系统设置");
        MENU_CATALOG.put("/pc/platform", "平台管理");
    }

    private final SettingService settingService;
    private final ObjectMapper objectMapper;

    /**
     * 校长 / 平台管理员不受权限矩阵限制
     */
    public boolean isFullRole(String role) {
        return role != null && FULL_ROLES.contains(role);
    }

    /**
     * 完整权限矩阵：角色配置 + 可勾选菜单目录 + 可脱敏字段，供「系统设置 · 角色与权限」使用
     */
    public Map<String, Object> matrix(Long orgId) {
        Map<String, Map<String, Object>> stored = storedRoles(orgId);
        Map<String, Object> roles = new LinkedHashMap<>();
        for (String role : FULL_ROLES) {
            roles.put(role, roleView(role, null));
        }
        for (String role : SYSTEM_ROLE_LABELS.keySet()) {
            roles.put(role, roleView(role, stored.get(role)));
        }
        for (Map.Entry<String, Map<String, Object>> entry : stored.entrySet()) {
            if (!roles.containsKey(entry.getKey())) {
                roles.put(entry.getKey(), roleView(entry.getKey(), entry.getValue()));
            }
        }
        List<Map<String, Object>> menus = new ArrayList<>();
        MENU_CATALOG.forEach((path, label) -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("path", path);
            item.put("label", label);
            menus.add(item);
        });
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("roles", roles);
        result.put("menus", menus);
        result.put("fields", fieldsCatalog());
        return result;
    }

    /**
     * 当前账号自己的权限：菜单为空表示不限制，导出 / 敏感字段未配置时默认允许
     */
    public Map<String, Object> selfView(Long orgId, String role) {
        return roleView(role, storedRoles(orgId).get(normalizeRole(role)));
    }

    public boolean canExport(Long orgId, String role) {
        if (isFullRole(role)) {
            return true;
        }
        Map<String, Object> config = storedRoles(orgId).get(normalizeRole(role));
        return config == null || bool(config.get("export"), true);
    }

    /**
     * 导出前校验：矩阵里 export=false 时返回 403 中文提示
     */
    public void requireExport(Long orgId, String role, String scene) {
        if (!canExport(orgId, role)) {
            throw new BizException(403, "当前角色未开通" + scene + "导出权限，请联系校长在「系统设置 · 角色与权限」中开启");
        }
    }

    public boolean canSeeField(Long orgId, String role, String field) {
        if (isFullRole(role)) {
            return true;
        }
        Map<String, Object> config = storedRoles(orgId).get(normalizeRole(role));
        if (config == null) {
            return true;
        }
        Object fields = config.get("fields");
        if (!(fields instanceof Map<?, ?> map)) {
            return true;
        }
        Object value = map.get(field);
        return value == null || bool(value, true);
    }

    /**
     * 家长手机号脱敏：138****0001；未配置或有权查看时原样返回
     */
    public String studentPhone(Long orgId, String role, String phone) {
        if (phone == null || phone.isBlank() || canSeeField(orgId, role, FIELD_STUDENT_PHONE)) {
            return phone;
        }
        return maskPhone(phone);
    }

    /**
     * 脱敏规则：保留前 3 位与后 4 位，中间 4 个星号；过短的号码整体打码
     */
    public static String maskPhone(String phone) {
        if (phone == null) {
            return null;
        }
        String text = phone.trim();
        if (text.length() >= 7) {
            return text.substring(0, 3) + "****" + text.substring(text.length() - 4);
        }
        return "****";
    }

    /**
     * 单个角色详情：内置、系统角色与自建角色都能按角色标识直接读取
     */
    public Map<String, Object> roleDetail(Long orgId, String role) {
        String key = normalizeRole(role);
        if (key.isEmpty()) {
            throw new BizException("请提供角色标识");
        }
        Map<String, Map<String, Object>> stored = storedRoles(orgId);
        if (!FULL_ROLES.contains(key) && !SYSTEM_ROLE_LABELS.containsKey(key) && !stored.containsKey(key)) {
            throw new BizException(404, "角色不存在");
        }
        return roleView(key, stored.get(key));
    }

    /**
     * 保存单个角色的权限配置（不含校长 / 平台管理员），返回最新矩阵
     */
    public Map<String, Object> saveRole(Long orgId, Map<String, Object> body) {
        String role = normalizeRole(text(body.get("role")));
        if (role.isEmpty()) {
            throw new BizException("请选择要配置的角色");
        }
        if (FULL_ROLES.contains(role)) {
            throw new BizException("校长与平台管理员始终拥有全部权限，不可编辑");
        }
        if (!role.matches("[A-Z][A-Z0-9_]{0,19}")) {
            throw new BizException("角色标识只能是字母、数字与下划线，且以字母开头（最多 20 位）");
        }
        Map<String, Map<String, Object>> stored = storedRoles(orgId);
        String label = text(body.get("label"));
        if (label.isEmpty()) {
            label = SYSTEM_ROLE_LABELS.getOrDefault(role, role);
        }
        // 历史脏数据里出现过「??????」这种乱码 label，保存时直接回落到系统角色名称
        if (!usableLabel(label)) {
            label = SYSTEM_ROLE_LABELS.getOrDefault(role, role);
        }
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("label", label.length() > 20 ? label.substring(0, 20) : label);
        config.put("menus", stringList(body.get("menus"), "/pc/", 60));
        config.put("actions", stringList(body.get("actions"), null, 50));
        config.put("export", bool(body.get("export"), true));
        Map<String, Boolean> fields = new LinkedHashMap<>();
        if (body.get("fields") instanceof Map<?, ?> rawFields) {
            fields.put(FIELD_STUDENT_PHONE, bool(rawFields.get(FIELD_STUDENT_PHONE), true));
        } else {
            fields.put(FIELD_STUDENT_PHONE, true);
        }
        config.put("fields", fields);
        stored.put(role, config);
        write(orgId, stored);
        return matrix(orgId);
    }

    /**
     * 删除角色配置：校长 / 平台管理员不可删；账号角色删除后回落为默认（不限制）
     */
    public boolean deleteRole(Long orgId, String role) {
        String key = normalizeRole(role);
        if (key.isEmpty() || FULL_ROLES.contains(key)) {
            throw new BizException("校长与平台管理员始终拥有全部权限，不可删除");
        }
        Map<String, Map<String, Object>> stored = storedRoles(orgId);
        if (stored.remove(key) == null) {
            return false;
        }
        write(orgId, stored);
        return true;
    }

    /**
     * 角色展示结构：menus 为空表示不限制；builtin 为 true 的角色不可编辑
     */
    private Map<String, Object> roleView(String role, Map<String, Object> stored) {
        String key = normalizeRole(role);
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("role", key);
        boolean builtin = FULL_ROLES.contains(key);
        view.put("builtin", builtin);
        view.put("custom", !builtin && !SYSTEM_ROLE_LABELS.containsKey(key));
        if (stored == null) {
            view.put("label", builtin ? (key.equals("BOSS") ? "校长" : "平台管理员")
                    : SYSTEM_ROLE_LABELS.getOrDefault(key, key));
            view.put("menus", new ArrayList<String>());
            view.put("actions", new ArrayList<String>());
            view.put("export", true);
            view.put("fields", defaultFields());
            return view;
        }
        view.put("label", labelOf(key, stored.get("label")));
        view.put("menus", stored.get("menus") instanceof List<?> list ? new ArrayList<>(list) : new ArrayList<>());
        view.put("actions", stored.get("actions") instanceof List<?> list ? new ArrayList<>(list) : new ArrayList<>());
        view.put("export", bool(stored.get("export"), true));
        Map<String, Object> fields = defaultFields();
        if (stored.get("fields") instanceof Map<?, ?> raw) {
            raw.forEach((k, v) -> fields.put(String.valueOf(k), bool(v, true)));
        }
        view.put("fields", fields);
        return view;
    }

    /**
     * 角色展示名：乱码（?????? / 替换符）或空值时回落到系统角色名称，避免下拉框出现问号
     */
    private String labelOf(String role, Object rawLabel) {
        String label = rawLabel == null ? null : text(rawLabel).trim();
        if (!usableLabel(label)) {
            label = SYSTEM_ROLE_LABELS.getOrDefault(role, role);
        }
        return label;
    }

    private boolean usableLabel(String label) {
        return label != null && !label.isBlank()
                && label.indexOf('?') < 0 && label.indexOf('\uFFFD') < 0;
    }

    private Map<String, Object> defaultFields() {        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put(FIELD_STUDENT_PHONE, true);
        return fields;
    }

    private List<Map<String, Object>> fieldsCatalog() {
        List<Map<String, Object>> list = new ArrayList<>();
        Map<String, Object> phone = new LinkedHashMap<>();
        phone.put("key", FIELD_STUDENT_PHONE);
        phone.put("label", "家长手机号");
        list.add(phone);
        return list;
    }

    /**
     * 读取已保存的矩阵；配置损坏时按空矩阵处理，避免一处脏数据让权限接口整体 500
     */
    @SuppressWarnings("unchecked")
    private Map<String, Map<String, Object>> storedRoles(Long orgId) {
        Map<String, Map<String, Object>> roles = new LinkedHashMap<>();
        String raw = settingService.get(orgId, KEY_PERMISSION_MATRIX);
        if (raw == null || raw.isBlank()) {
            return roles;
        }
        try {
            Map<String, Object> root = objectMapper.readValue(raw, new TypeReference<Map<String, Object>>() {
            });
            Object node = root.get("roles");
            if (!(node instanceof Map<?, ?> rawRoles)) {
                return roles;
            }
            rawRoles.forEach((key, value) -> {
                if (value instanceof Map<?, ?> config) {
                    roles.put(normalizeRole(String.valueOf(key)), (Map<String, Object>) config);
                }
            });
            // 读取时顺手修复历史乱码 label，写回配置，后续保存不再把问号带上
            boolean healed = false;
            for (Map.Entry<String, Map<String, Object>> entry : roles.entrySet()) {
                Map<String, Object> config = entry.getValue();
                Object rawLabel = config.get("label");
                if (!usableLabel(rawLabel == null ? null : text(rawLabel))) {
                    config.put("label", SYSTEM_ROLE_LABELS.getOrDefault(entry.getKey(), entry.getKey()));
                    healed = true;
                }
            }
            if (healed) {
                write(orgId, roles);
            }
        } catch (Exception e) {
            log.warn("permission matrix parse failed: {}", e.getMessage());
        }
        return roles;
    }

    private void write(Long orgId, Map<String, Map<String, Object>> roles) {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("roles", roles);
        String json;
        try {
            json = objectMapper.writeValueAsString(root);
        } catch (Exception e) {
            throw new BizException("权限配置保存失败：" + e.getMessage());
        }
        if (json.length() > MAX_MATRIX_LENGTH) {
            throw new BizException("权限配置过大（" + json.length() + " 字符），请减少勾选的菜单");
        }
        settingService.saveValue(orgId, KEY_PERMISSION_MATRIX, json);
    }

    /**
     * 字符串数组清洗：去空、去重、限制条数与长度；prefix 不为空时只保留该前缀的路径
     */
    private List<String> stringList(Object raw, String prefix, int max) {
        Set<String> values = new LinkedHashSet<>();
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                String text = text(item).trim();
                if (text.isEmpty() || text.length() > 80) {
                    continue;
                }
                if (prefix != null && !text.startsWith(prefix)) {
                    continue;
                }
                if (!text.matches("[A-Za-z0-9_./\\-]+")) {
                    continue;
                }
                if (values.size() >= max) {
                    break;
                }
                values.add(text);
            }
        }
        return new ArrayList<>(values);
    }

    private boolean bool(Object raw, boolean fallback) {
        if (raw instanceof Boolean value) {
            return value;
        }
        if (raw == null) {
            return fallback;
        }
        String text = String.valueOf(raw).trim();
        if ("1".equals(text) || "true".equalsIgnoreCase(text) || "on".equalsIgnoreCase(text)) {
            return true;
        }
        if ("0".equals(text) || "false".equalsIgnoreCase(text) || "off".equalsIgnoreCase(text)) {
            return false;
        }
        return fallback;
    }

    private String normalizeRole(String role) {
        return role == null ? "" : role.trim().toUpperCase();
    }

    private String text(Object value) {
        return value == null ? "" : String.valueOf(value);
    }
}
