package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.mapper.SysUserMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * P1-9 角色与权限：角色菜单、导出开关、敏感字段与自定义角色。
 *
 * 配置存在 org_setting.setting_key = permission_matrix，值为：
 * {"roles":{"SALES":{"label":"招生顾问","menus":["/pc/leads"],"export":false,
 * "fields":{"studentPhone":false}},"CAMPUS_MANAGER":{"label":"CAMPUS_MANAGER","menus":["/pc/dashboard"]}}}
 * - 校长 / 平台管理员始终全量，不读配置也不可编辑；
 * - 非全量角色的 menus 是唯一菜单 allowlist：勾选哪些就只看到并进入哪些（勾选为空只可见工作台），
 *   不再叠加前端角色默认过滤；内置角色未配置时取 PRESET_MENUS（与当前实际可见菜单一致）；
 * - 自定义角色可分配给员工（登录账号 role 即自定义角色标识），数据范围按校区级员工处理。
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
    /** 账号角色枚举里可以配置权限的角色（内置角色：招生顾问、老师、财务） */
    private static final Map<String, String> SYSTEM_ROLE_LABELS = new LinkedHashMap<>();
    /** 可由前端勾选的 PC 菜单目录：path → 名称 */
    private static final Map<String, String> MENU_CATALOG = new LinkedHashMap<>();
    /** 内置角色的默认可见菜单：与当前系统实际能看到的菜单保持一致，勾选哪些就能看到哪些 */
    private static final Map<String, List<String>> PRESET_MENUS = new LinkedHashMap<>();
    /** 单个矩阵 JSON 的长度上限，与 org_setting.setting_value 迁移后的列宽一致 */
    private static final int MAX_MATRIX_LENGTH = 16000;
    /** 预置菜单版本：v3 起老师默认开放微信客服会话（客服默认坐席可选老师） */
    private static final String PRESET_VERSION = "v3";

    static {
        SYSTEM_ROLE_LABELS.put("SALES", "招生顾问");
        SYSTEM_ROLE_LABELS.put("TEACHER", "老师");
        SYSTEM_ROLE_LABELS.put("FINANCE", "财务");

        MENU_CATALOG.put("/pc/dashboard", "工作台");
        MENU_CATALOG.put("/pc/reports", "教务报表");
        MENU_CATALOG.put("/pc/month-close", "月结锁定");
        MENU_CATALOG.put("/pc/pay-reconcile", "支付对账");
        MENU_CATALOG.put("/pc/tv", "数据大屏");
        MENU_CATALOG.put("/pc/todos", "待办中心");
        MENU_CATALOG.put("/pc/message-center", "消息中心");
        MENU_CATALOG.put("/pc/leads", "线索公海");
        MENU_CATALOG.put("/pc/trials", "试听转化");
        MENU_CATALOG.put("/pc/channels", "渠道活码");
        MENU_CATALOG.put("/pc/intake", "线索接入");
        MENU_CATALOG.put("/pc/dormant", "沉睡客户");
        MENU_CATALOG.put("/pc/outreach", "主动触达");
        MENU_CATALOG.put("/pc/wecom", "微信客服会话");
        MENU_CATALOG.put("/pc/wecom-ai-bot", "企微 AI 助理");
        MENU_CATALOG.put("/pc/wecom-accounts", "客服账号");
        MENU_CATALOG.put("/pc/wecom-access", "企业微信接入");
        MENU_CATALOG.put("/pc/quality", "企微质检");
        MENU_CATALOG.put("/pc/scripts", "销售话术库");
        MENU_CATALOG.put("/pc/referrals", "转介绍奖励");
        MENU_CATALOG.put("/pc/assets", "礼品与体验课");
        MENU_CATALOG.put("/pc/marketing", "内容工厂");
        MENU_CATALOG.put("/pc/marketing-data", "营销数据");
        MENU_CATALOG.put("/pc/courses", "课程与教材");
        MENU_CATALOG.put("/pc/materials", "教材 · 图文课 · 测验");
        MENU_CATALOG.put("/pc/coursewares", "课件库");
        MENU_CATALOG.put("/pc/lessons", "AI 助教备课");
        MENU_CATALOG.put("/pc/courseware-review", "教研审核");
        MENU_CATALOG.put("/pc/courseware-logs", "课件访问日志");
        MENU_CATALOG.put("/pc/classes", "班级与排课");
        MENU_CATALOG.put("/pc/schedule-board", "智能排课");
        MENU_CATALOG.put("/pc/one-on-one", "1对1 排课");
        MENU_CATALOG.put("/pc/students", "学员档案");
        MENU_CATALOG.put("/pc/leave", "请假审批");
        MENU_CATALOG.put("/pc/notices", "上课提醒");
        MENU_CATALOG.put("/pc/makeups", "补课管理");
        MENU_CATALOG.put("/pc/student-changes", "学员异动");
        MENU_CATALOG.put("/pc/checkin", "打卡纠音");
        MENU_CATALOG.put("/pc/feedback", "课后反馈");
        MENU_CATALOG.put("/pc/homework", "作业批改");
        MENU_CATALOG.put("/pc/album", "课堂相册");
        MENU_CATALOG.put("/pc/assessments", "课后测验成绩");
        MENU_CATALOG.put("/pc/assessment", "新生潜能测评");
        MENU_CATALOG.put("/pc/growth", "成长档案");
        MENU_CATALOG.put("/pc/survey", "满意度调查");
        MENU_CATALOG.put("/pc/parent-meetings", "家长会记录");
        MENU_CATALOG.put("/pc/orders", "收费与课时");
        MENU_CATALOG.put("/pc/renewals", "续费管理");
        MENU_CATALOG.put("/pc/promotions", "优惠方案");
        MENU_CATALOG.put("/pc/shop", "报名商城");
        MENU_CATALOG.put("/pc/payroll", "教师课酬");
        MENU_CATALOG.put("/pc/inventory", "教具库存");
        MENU_CATALOG.put("/pc/purchase", "采购单");
        MENU_CATALOG.put("/pc/campuses", "校区管理");
        MENU_CATALOG.put("/pc/departments", "部门管理");
        MENU_CATALOG.put("/pc/staff", "角色与员工");
        MENU_CATALOG.put("/pc/wechat-mp", "家校触达");
        MENU_CATALOG.put("/pc/knowledge", "机构知识库");
        MENU_CATALOG.put("/pc/import", "数据导入");
        MENU_CATALOG.put("/pc/credits", "AI 积分与套餐");
        MENU_CATALOG.put("/pc/settings", "系统设置");
        MENU_CATALOG.put("/pc/platform", "平台管理");

        PRESET_MENUS.put("SALES", List.of(
                "/pc/dashboard", "/pc/todos", "/pc/message-center",
                "/pc/leads", "/pc/trials", "/pc/channels", "/pc/dormant", "/pc/outreach", "/pc/wecom",
                "/pc/wecom-ai-bot",
                "/pc/quality", "/pc/scripts", "/pc/referrals", "/pc/assets", "/pc/marketing",
                "/pc/marketing-data", "/pc/students", "/pc/assessments", "/pc/orders",
                "/pc/student-changes", "/pc/renewals"));
        PRESET_MENUS.put("TEACHER", List.of(
                "/pc/dashboard", "/pc/todos", "/pc/message-center", "/pc/trials",
                "/pc/wecom", "/pc/wecom-ai-bot",
                "/pc/courses", "/pc/materials", "/pc/coursewares", "/pc/lessons", "/pc/classes",
                "/pc/schedule-board", "/pc/one-on-one", "/pc/students", "/pc/leave", "/pc/notices",
                "/pc/makeups", "/pc/student-changes", "/pc/checkin", "/pc/feedback", "/pc/homework",
                "/pc/album", "/pc/assessments", "/pc/assessment", "/pc/growth", "/pc/survey",
                "/pc/parent-meetings", "/pc/inventory"));
        PRESET_MENUS.put("FINANCE", List.of(
                "/pc/dashboard", "/pc/todos", "/pc/message-center", "/pc/reports",
                "/pc/month-close", "/pc/pay-reconcile", "/pc/orders", "/pc/wecom-ai-bot"));
    }

    private final SettingService settingService;
    private final ObjectMapper objectMapper;
    private final SysUserMapper userMapper;

    /** 角色配置短缓存：课件列表等循环里会高频判断 hasMenu，避免每条记录都读一次 org_setting */
    private final Map<Long, CachedRoles> roleCache = new ConcurrentHashMap<>();
    private static final long CACHE_TTL_MILLIS = 3000L;

    private record CachedRoles(long loadedAt, Map<String, Map<String, Object>> roles) {
    }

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
     * 当前账号自己的权限：menus 为勾选结果（无配置时按角色取预置/空），导出 / 敏感字段未配置时默认允许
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
        config.put("menus", stringList(body.get("menus"), "/pc/", 80));
        config.put("actions", stringList(body.get("actions"), null, 50));
        config.put("export", bool(body.get("export"), true));
        config.put("menusPreset", PRESET_VERSION);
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
     * 删除角色配置：校长 / 平台管理员不可删；角色下还有员工时先要求调整员工角色，避免出现无权限账号
     */
    public boolean deleteRole(Long orgId, String role) {
        String key = normalizeRole(role);
        if (key.isEmpty() || FULL_ROLES.contains(key)) {
            throw new BizException("校长与平台管理员始终拥有全部权限，不可删除");
        }
        if (!SYSTEM_ROLE_LABELS.containsKey(key)) {
            Long users = userMapper.selectCount(new LambdaQueryWrapper<SysUser>()
                    .eq(SysUser::getOrgId, orgId)
                    .eq(SysUser::getRole, key));
            if (users != null && users > 0) {
                throw new BizException("该角色下还有 " + users + " 个员工，请先在「角色与员工」里调整员工角色后再删除");
            }
        }
        Map<String, Map<String, Object>> stored = storedRoles(orgId);
        if (stored.remove(key) == null) {
            return false;
        }
        write(orgId, stored);
        return true;
    }

    /** 当前角色最终生效的菜单：校长/平台管理员全量，内置角色无配置时取预置菜单，自定义角色按勾选结果 */
    public List<String> menusFor(Long orgId, String role) {
        String key = normalizeRole(role);
        if (key.isEmpty()) {
            return List.of();
        }
        if (FULL_ROLES.contains(key)) {
            return new ArrayList<>(MENU_CATALOG.keySet());
        }
        Map<String, Object> view = roleView(key, storedRoles(orgId).get(key));
        Object menus = view.get("menus");
        if (menus instanceof List<?> list) {
            List<String> result = new ArrayList<>();
            for (Object item : list) {
                result.add(String.valueOf(item));
            }
            return result;
        }
        return List.of();
    }

    /** 菜单是否对该角色开放：菜单可见性只认勾选结果，不再叠加角色默认过滤 */
    public boolean hasMenu(Long orgId, String role, String path) {
        return path != null && menusFor(orgId, role).contains(path);
    }

    /** 角色展示名：内置角色取中文名，自定义角色取创建时填写的 label */
    public String labelFor(Long orgId, String role) {
        String key = normalizeRole(role);
        if (key.isEmpty()) {
            return "";
        }
        if ("BOSS".equals(key)) {
            return "校长";
        }
        if ("PLATFORM_ADMIN".equals(key)) {
            return "平台管理员";
        }
        if ("PARENT".equals(key)) {
            return "家长";
        }
        if (SYSTEM_ROLE_LABELS.containsKey(key)) {
            return SYSTEM_ROLE_LABELS.get(key);
        }
        Map<String, Object> stored = storedRoles(orgId).get(key);
        return stored == null ? key : labelOf(key, stored.get("label"));
    }

    /** 角色是否可用于分配员工：内置四角色或已创建的自定义角色 */
    public boolean roleExists(Long orgId, String role) {
        String key = normalizeRole(role);
        if (key.isEmpty() || "PARENT".equals(key) || "PLATFORM_ADMIN".equals(key)) {
            return false;
        }
        if (FULL_ROLES.contains(key) || SYSTEM_ROLE_LABELS.containsKey(key)) {
            return true;
        }
        return storedRoles(orgId).containsKey(key);
    }

    /** 自建角色列表，供「角色与员工」/平台成员管理的角色下拉使用 */
    public List<Map<String, Object>> customRoles(Long orgId) {
        List<Map<String, Object>> result = new ArrayList<>();
        Map<String, Map<String, Object>> stored = storedRoles(orgId);
        for (Map.Entry<String, Map<String, Object>> entry : stored.entrySet()) {
            String key = entry.getKey();
            if (FULL_ROLES.contains(key) || SYSTEM_ROLE_LABELS.containsKey(key)) {
                continue;
            }
            Map<String, Object> config = entry.getValue();
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("code", key);
            item.put("name", labelOf(key, config == null ? null : config.get("label")));
            Object menus = config == null ? null : config.get("menus");
            item.put("menuCount", menus instanceof List<?> list ? list.size() : 0);
            result.add(item);
        }
        return result;
    }

    /**
     * 角色展示结构：menus 为显式 allowlist；builtin 为 true 的角色不可编辑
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
            if (builtin) {
                view.put("menus", new ArrayList<>(MENU_CATALOG.keySet()));
            } else {
                view.put("menus", new ArrayList<>(PRESET_MENUS.getOrDefault(key, List.of())));
            }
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
        long now = System.currentTimeMillis();
        CachedRoles cached = roleCache.get(orgId);
        if (cached != null && now - cached.loadedAt() < CACHE_TTL_MILLIS) {
            return copyRoles(cached.roles());
        }
        Map<String, Map<String, Object>> roles = loadStoredRoles(orgId);
        roleCache.put(orgId, new CachedRoles(now, copyRoles(roles)));
        return roles;
    }

    private Map<String, Map<String, Object>> copyRoles(Map<String, Map<String, Object>> source) {
        Map<String, Map<String, Object>> copy = new LinkedHashMap<>();
        source.forEach((key, config) -> copy.put(key, config == null ? null : new LinkedHashMap<>(config)));
        return copy;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Map<String, Object>> loadStoredRoles(Long orgId) {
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
            // 旧版本内置角色默认“全部菜单（不限制）”或空菜单；按当前实际可见菜单回填一次，并打上 v2 标记
            for (String role : PRESET_MENUS.keySet()) {
                Map<String, Object> config = roles.get(role);
                if (config == null || "v2".equals(text(config.get("menusPreset")))
                        || PRESET_VERSION.equals(text(config.get("menusPreset")))) {
                    continue;
                }
                List<String> current = new ArrayList<>();
                Object rawMenus = config.get("menus");
                if (rawMenus instanceof List<?> list) {
                    for (Object item : list) {
                        current.add(text(item));
                    }
                }
                if (current.isEmpty() || current.size() >= 45) {
                    config.put("menus", new ArrayList<>(PRESET_MENUS.get(role)));
                }
                config.put("menusPreset", PRESET_VERSION);
                healed = true;
            }
            // v3 升级：客服默认坐席下拉包含老师，老师必须能打开「微信客服会话」；
            // 旧版 v2 预置矩阵补上该菜单并升到 v3，之后校长在角色与权限里手动取消不会再被自动加回
            Map<String, Object> teacherRole = roles.get("TEACHER");
            if (teacherRole != null && !PRESET_VERSION.equals(text(teacherRole.get("menusPreset")))) {
                List<String> menus = new ArrayList<>();
                Object rawMenus = teacherRole.get("menus");
                if (rawMenus instanceof List<?> list) {
                    for (Object item : list) {
                        menus.add(text(item));
                    }
                }
                if (!menus.contains("/pc/wecom")) {
                    menus.add("/pc/wecom");
                }
                teacherRole.put("menus", menus);
                teacherRole.put("menusPreset", PRESET_VERSION);
                healed = true;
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
        roleCache.put(orgId, new CachedRoles(System.currentTimeMillis(), copyRoles(roles)));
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
