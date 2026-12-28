package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.CampusContext;
import com.qiming.ai.common.LoginUser;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.Course;
import com.qiming.ai.entity.EduClass;
import com.qiming.ai.entity.EduOrder;
import com.qiming.ai.entity.EduPayment;
import com.qiming.ai.entity.PayOrder;
import com.qiming.ai.entity.EduShopSession;
import com.qiming.ai.entity.HourPackage;
import com.qiming.ai.entity.Lead;
import com.qiming.ai.entity.Org;import com.qiming.ai.entity.OrgSetting;
import com.qiming.ai.entity.Student;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.mapper.CourseMapper;
import com.qiming.ai.mapper.EduClassMapper;
import com.qiming.ai.mapper.EduOrderMapper;
import com.qiming.ai.mapper.EduPaymentMapper;
import com.qiming.ai.mapper.EduShopSessionMapper;
import com.qiming.ai.mapper.LeadMapper;
import com.qiming.ai.mapper.OrgMapper;
import com.qiming.ai.mapper.OrgSettingMapper;
import com.qiming.ai.mapper.StudentMapper;
import com.qiming.ai.mapper.SysUserMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * P0-6 网报 / 在线商城：公开课程目录 + 自助选班报名 + 在线支付。
 * <p>
 * 公开侧只暴露课程、班级余位与展示文案，家长手机号等档案信息不出现在列表里；
 * 下单复用报名收费闭环（EnrollmentService），优惠复用优惠方案（PromotionService），
 * 支付复用家长端在线支付（PaymentService），本服务只做机构识别、白名单校验与串联。
 * <p>
 * 机构识别顺序：机构 id → 机构编码 → org_setting 的 shop_code；找不到一律 404 中文提示，
 * 避免通过枚举编码读到其它机构的数据。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ShopService {

    /** 上架配置：课程 / 班级白名单与展示文案，值为 JSON */
    public static final String KEY_SHOP_COURSES = "shop_courses";
    /** 商城编码：默认与机构 id 一致，校方可自定义成好记的短码 */
    public static final String KEY_SHOP_CODE = "shop_code";

    /** 线索来源标记：网报订单进来的线索统一打这个来源，顾问一眼能认出来 */
    public static final String SOURCE_SHOP = "网报商城";

    private static final String DEFAULT_NOTICE =
            "在线提交报名后，校区老师会在 1 个工作日内与您电话确认上课时间与分班，请保持手机畅通。";
    private static final Pattern PHONE = Pattern.compile("^1\\d{10}$");
    private static final Pattern SHOP_CODE = Pattern.compile("^[A-Za-z0-9_-]{1,32}$");
    /** 班级未设置容量时的默认满班人数，与班级列表口径一致 */
    private static final int DEFAULT_CAPACITY = 12;
    /** 同一手机号 + 同一班级的重复提交窗口 */
    private static final int DEDUP_MINUTES = 5;

    private final OrgMapper orgMapper;
    private final OrgSettingMapper settingMapper;
    private final CourseMapper courseMapper;
    private final EduClassMapper classMapper;
    private final StudentMapper studentMapper;
    private final LeadMapper leadMapper;
    private final EduOrderMapper orderMapper;
    private final EduPaymentMapper paymentMapper;
    private final EduShopSessionMapper sessionMapper;
    private final com.qiming.ai.mapper.EduShopSeatMapper seatMapper;
    private final com.qiming.ai.mapper.HourPackageMapper packageMapper;
    private final SysUserMapper userMapper;
    private final com.qiming.ai.mapper.CampusMapper campusMapper;
    private final SettingService settingService;
    private final PromotionService promotionService;
    private final EnrollmentService enrollmentService;
    private final com.qiming.ai.service.ZeroOrderService zeroOrderService;
    private final PaymentService paymentService;
    private final PayConfigService payConfigService;
    private final PayOrderService payOrderService;
    private final AlipayConfigService alipayConfigService;
    private final ShopSeatService shopSeatService;
    private final ParentAccountService parentAccountService;
    private final ObjectMapper objectMapper;
    private final PlatformTransactionManager transactionManager;

    @Value("${qiming.public-base-url:https://www.doudouteng.com/qiming}")
    private String publicBaseUrl;

    /** 上架的单个课程：价格、展示课时与班级白名单都为可选，空表示按课程档案与全部班级展示 */
    public record CourseItem(Long courseId, String title, String subtitle, BigDecimal price,
                             Integer lessons, List<Long> classIds) {
    }

    /** 上架配置：notice 展示文案、enrollEnabled 是否开放自助报名 */
    public record ShopConfig(String notice, boolean enrollEnabled, List<CourseItem> courses) {
    }

    /** 自助报名入参：studentId / promotionId / channel 都可空；openid 由公众号授权后带上（JSAPI 用） */
    public record EnrollRequest(Long classId, String childName, String parentName, String phone,
                                Long studentId, Long promotionId, String channel, String clientType,
                                String openid) {
    }

    /**
     * 选座报名入参：sessionId 必填；seatNos 在选座模式必填（不选座 / 关闭选座时由后端自动占座）。
     */
    public record SeatEnrollRequest(Long sessionId, List<String> seatNos, String childName, String parentName,
                                    String phone, Long studentId, Long promotionId, String channel,
                                    String clientType, String openid) {
    }

    /** 订单事务提交后的结果；支付在事务外继续使用 orderId / payable */
    private record CreatedEnrollment(EduOrder order, BigDecimal payable, boolean duplicate) {
    }

    // ==================== 机构识别 ====================

    /**
     * 按商城编码找机构：只认机构编码与机构自定义的 shop_code，
     * 不再接受自增机构 id，避免按 1、2、3 顺序枚举其他机构的商城页。
     */
    public Org resolveOrg(String orgCode) {
        String text = orgCode == null ? "" : orgCode.trim();
        if (text.isEmpty()) {
            throw new BizException(400, "商城入口无效，请使用校方提供的报名链接");
        }
        Org org = orgMapper.selectOne(new LambdaQueryWrapper<Org>()
                .eq(Org::getCode, text).orderByAsc(Org::getId).last("limit 1"));
        if (org == null) {
            OrgSetting setting = settingMapper.selectOne(new LambdaQueryWrapper<OrgSetting>()
                    .eq(OrgSetting::getSettingKey, KEY_SHOP_CODE)
                    .eq(OrgSetting::getSettingValue, text)
                    .orderByAsc(OrgSetting::getId).last("limit 1"));
            if (setting != null) {
                org = orgMapper.selectById(setting.getOrgId());
            }
        }
        if (org == null && text.matches("\\d+")) {
            // 旧物料上的 /shop/1 是主机构自增 id：只为机构 1 保留兼容别名，
            // 其它数字仍然 404，避免按 2、3、4 枚举全部租户
            Long legacyId = Long.valueOf(text);
            if (legacyId == 1L) {
                org = orgMapper.selectById(legacyId);
            }
        }
        if (org == null) {
            throw new BizException(404, "商城不存在或已下线，请核对报名链接");
        }
        if (org.getStatus() != null && !"ACTIVE".equalsIgnoreCase(org.getStatus())) {
            throw new BizException(404, "该机构商城已停用，请联系校区老师");
        }
        return org;
    }

    /**
     * 对外展示用的商城编码：未配置时生成 8 位随机短码并落库，
     * 不再回落到自增机构 id，杜绝按数字顺序遍历其他租户商城。
     */
    public String shopCode(Long orgId) {
        String raw = settingService.get(orgId, KEY_SHOP_CODE);
        if (raw != null && !raw.isBlank()) {
            return raw.trim();
        }
        for (int attempt = 0; attempt < 5; attempt++) {
            String candidate = randomShopCode();
            OrgSetting exists = settingMapper.selectOne(new LambdaQueryWrapper<OrgSetting>()
                    .eq(OrgSetting::getSettingKey, KEY_SHOP_CODE)
                    .eq(OrgSetting::getSettingValue, candidate)
                    .last("limit 1"));
            if (exists != null) {
                continue;
            }
            settingService.saveValue(orgId, KEY_SHOP_CODE, candidate);
            return candidate;
        }
        throw new BizException(500, "商城编码生成失败，请稍后重试");
    }

    private String randomShopCode() {
        String alphabet = "abcdefghijkmnpqrstuvwxyz23456789";
        java.security.SecureRandom random = new java.security.SecureRandom();
        StringBuilder builder = new StringBuilder("s");
        for (int i = 0; i < 7; i++) {
            builder.append(alphabet.charAt(random.nextInt(alphabet.length())));
        }
        return builder.toString();
    }

    /** 分享链接：前端按同一规则拼路由 /shop/{shopCode} */
    public String shopUrl(Long orgId) {
        String base = publicBaseUrl == null || publicBaseUrl.isBlank()
                ? "https://www.doudouteng.com/qiming" : publicBaseUrl.trim();
        if (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base + "/shop/" + shopCode(orgId);
    }

    // ==================== 上架配置 ====================

    /**
     * 读取上架配置：没配过或 JSON 异常时回落到「全部在售课程 + 未满班级」，保证老机构升级即可用
     */
    public ShopConfig config(Long orgId) {
        String raw = settingService.get(orgId, KEY_SHOP_COURSES);
        if (raw == null || raw.isBlank()) {
            return new ShopConfig(DEFAULT_NOTICE, true, List.of());
        }
        try {
            JsonNode root = objectMapper.readTree(raw);
            String notice = root.path("notice").asText("");
            boolean enabled = !root.has("enrollEnabled") || root.path("enrollEnabled").asBoolean(true);
            List<CourseItem> items = new ArrayList<>();
            JsonNode courses = root.path("courses");
            if (courses.isArray()) {
                for (JsonNode node : courses) {
                    Long courseId = node.path("courseId").asLong(0);
                    if (courseId <= 0) {
                        continue;
                    }
                    List<Long> classIds = new ArrayList<>();
                    JsonNode classNodes = node.path("classIds");
                    if (classNodes.isArray()) {
                        for (JsonNode classNode : classNodes) {
                            long classId = classNode.asLong(0);
                            if (classId > 0) {
                                classIds.add(classId);
                            }
                        }
                    }
                    int lessons = node.path("lessons").asInt(0);
                    items.add(new CourseItem(courseId,
                            clip(text(node, "title"), 64),
                            clip(text(node, "subtitle"), 200),
                            decimal(node.path("price").asText("")),
                            lessons > 0 ? lessons : null,
                            classIds));
                }
            }
            return new ShopConfig(notice == null || notice.isBlank() ? DEFAULT_NOTICE : notice, enabled, items);
        } catch (Exception e) {
            log.warn("shop config parse failed org={} reason={}", orgId, e.getMessage());
            return new ShopConfig(DEFAULT_NOTICE, true, List.of());
        }
    }

    // ==================== 公开课程目录 ====================

    /**
     * 课程目录：课程 + 可报班级（班级名 / 老师 / 上课时间 / 余位 / 已满）+ 可用优惠提示。
     * 未配置白名单时展示全部在售课程与未满班级；配置后只展示白名单内的课程与班级。
     */
    public Map<String, Object> catalog(Org org) {
        Long orgId = org.getId();
        ShopConfig config = config(orgId);
        boolean whitelist = !config.courses().isEmpty();
        Map<Long, SeatStat> seatStats = seatStatsByClass(orgId);

        List<Course> courses = courseMapper.selectList(new LambdaQueryWrapper<Course>()
                .eq(Course::getOrgId, orgId)
                .eq(Course::getStatus, "ACTIVE")
                .orderByAsc(Course::getId));
        Map<Long, Course> courseMap = courses.stream()
                .collect(Collectors.toMap(Course::getId, course -> course, (a, b) -> a));

        List<EduClass> allClasses = classMapper.selectList(new LambdaQueryWrapper<EduClass>()
                .eq(EduClass::getOrgId, orgId)
                .orderByAsc(EduClass::getId));
        Map<Long, EduClass> classMap = allClasses.stream()
                .collect(Collectors.toMap(EduClass::getId, clazz -> clazz, (a, b) -> a));
        // 名称带「测试 / 演示」的班级默认不面向家长展示；但管理员在商城白名单里明确勾选，
        // 或已经为该班级配置了在售班期的，必须展示，否则选座/班期配置在分享页会静默消失
        List<EduClass> classes = allClasses.stream()
                .filter(clazz -> publicVisibleClass(clazz) || seatStats.containsKey(clazz.getId()))
                .toList();
        Map<Long, Long> enrolledMap = activeEnrolled(orgId);
        Map<Long, SysUser> teachers = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getOrgId, orgId))
                .stream().collect(Collectors.toMap(SysUser::getId, user -> user, (a, b) -> a));
        Map<Long, String> campusNames = campusMapper.selectList(new LambdaQueryWrapper<com.qiming.ai.entity.Campus>()
                        .eq(com.qiming.ai.entity.Campus::getOrgId, orgId))
                .stream().collect(Collectors.toMap(com.qiming.ai.entity.Campus::getId,
                        campus -> campus.getName() == null ? "" : campus.getName(), (a, b) -> a));

        List<Map<String, Object>> items = new ArrayList<>();
        if (whitelist) {
            for (CourseItem item : config.courses()) {
                Course course = courseMap.get(item.courseId());
                if (course == null) {
                    // 课程已下架：白名单里的历史配置直接跳过，不让家长点进空课程
                    continue;
                }
                List<EduClass> picked = item.classIds() == null || item.classIds().isEmpty()
                        ? classes.stream().filter(c -> Objects.equals(c.getCourseId(), course.getId())).toList()
                        : item.classIds().stream().map(classMap::get).filter(Objects::nonNull)
                        .filter(c -> Objects.equals(c.getCourseId(), course.getId())).toList();
                if (picked.isEmpty()) {
                    continue;
                }
                items.add(courseView(orgId, course, item, picked, enrolledMap, teachers, seatStats, campusNames));
            }
        } else {
            for (Course course : courses) {
                List<EduClass> picked = classes.stream()
                        .filter(c -> Objects.equals(c.getCourseId(), course.getId()))
                        .filter(c -> !fullOf(c, enrolledMap, seatStats.get(c.getId())))
                        .toList();
                if (picked.isEmpty()) {
                    continue;
                }
                items.add(courseView(orgId, course, null, picked, enrolledMap, teachers, seatStats, campusNames));
            }
        }

        Map<String, Object> view = new LinkedHashMap<>();
        view.put("orgId", orgId);
        view.put("orgName", org.getName() == null ? "豆豆藤少儿英语" : org.getName());
        view.put("orgCode", shopCode(orgId));
        view.put("notice", config.notice());
        view.put("enrollEnabled", config.enrollEnabled());
        ShopSeatService.SeatConfig seatConfig = shopSeatService.config(orgId);
        view.put("seatEnabled", seatConfig.seatEnabled());
        view.put("lockMinutes", seatConfig.lockMinutes());
        view.put("maxPerOrder", seatConfig.maxPerOrder());
        view.put("courses", items);
        view.put("payChannels", payConfigService.channels(orgId));
        return view;
    }

    /**
     * 单个课程卡片：价格、课时、班级余位与可用优惠（价格未配置时不展示优惠，避免算错应付）
     */
    private Map<String, Object> courseView(Long orgId, Course course, CourseItem item,
                                          List<EduClass> classes, Map<Long, Long> enrolledMap,
                                          Map<Long, SysUser> teachers, Map<Long, SeatStat> seatStats,
                                          Map<Long, String> campusNames) {
        BigDecimal price = item == null ? null : item.price();
        Integer lessons = item != null && item.lessons() != null ? item.lessons() : course.getTotalLessons();
        String title = item == null || item.title() == null || item.title().isBlank()
                ? course.getName() : item.title();
        String intro = item != null && item.subtitle() != null && !item.subtitle().isBlank()
                ? item.subtitle() : course.getDescription();

        List<Map<String, Object>> classViews = new ArrayList<>();
        boolean hasFull = false;
        for (EduClass clazz : classes) {
            Map<String, Object> classView = classView(clazz, enrolledMap, teachers,
                    seatStats.get(clazz.getId()), campusNames);
            hasFull = hasFull || Boolean.TRUE.equals(classView.get("full"));
            classViews.add(classView);
        }

        Map<String, Object> view = new LinkedHashMap<>();
        view.put("courseId", course.getId());
        view.put("name", title);
        view.put("courseName", course.getName());
        view.put("description", intro == null ? "" : intro);
        view.put("lessons", lessons == null ? 0 : lessons);
        // 适龄与级别供 AI 按年龄命中课程；只输出课程档案字段，不含任何学员数据
        view.put("ageRange", course.getAgeRange() == null ? "" : course.getAgeRange());
        view.put("level", course.getLevel() == null ? "" : course.getLevel());
        view.put("category", course.getCategory() == null ? "" : course.getCategory());
        view.put("price", price);
        view.put("priceText", price == null || price.compareTo(BigDecimal.ZERO) <= 0
                ? "价格以校区确认为准" : "￥" + money(price));
        view.put("classes", classViews);
        view.put("hasFullClass", hasFull);
        List<Map<String, Object>> promotions = new ArrayList<>();
        Long bestPromotionId = null;
        BigDecimal bestDiscount = BigDecimal.ZERO;
        if (price != null && price.compareTo(BigDecimal.ZERO) > 0) {
            // 公网商城只展示对外方案：测试 / 联调券不参与展示与自动选优
            Map<String, Object> preview = promotionService.publicPreview(orgId, null, price, LocalDate.now());
            Object rawItems = preview.get("items");
            if (rawItems instanceof List<?> list) {
                for (Object raw : list) {
                    if (promotions.size() >= 3) {
                        break;
                    }
                    if (raw instanceof Map<?, ?> promotion) {
                        Map<String, Object> promo = new LinkedHashMap<>();
                        promo.put("id", promotion.get("id"));
                        promo.put("name", promotion.get("name"));
                        promo.put("ruleText", promotion.get("ruleText"));
                        promo.put("discount", promotion.get("discount"));
                        promo.put("payable", promotion.get("payable"));
                        promotions.add(promo);
                    }
                }
            }
            bestPromotionId = preview.get("bestPromotionId") instanceof Long id ? id : null;
            bestDiscount = preview.get("bestDiscount") instanceof BigDecimal discount ? discount : BigDecimal.ZERO;
        }
        view.put("promotions", promotions);
        view.put("bestPromotionId", bestPromotionId);
        view.put("bestDiscount", money(bestDiscount));
        view.put("payable", price == null ? null : money(price.subtract(nz(bestDiscount))));
        return view;
    }

    /**
     * 班级余位：有班期的班级按座位 SOLD 口径统计人数与余位（与选座页同一份数据），
     * 没有班期的老班级仍按在读学员数统计，保证旧入口与旧展示不受影响。
     */
    private Map<String, Object> classView(EduClass clazz, Map<Long, Long> enrolledMap,
                                          Map<Long, SysUser> teachers, SeatStat seatStat,
                                          Map<Long, String> campusNames) {
        long enrolled = seatStat == null ? enrolledMap.getOrDefault(clazz.getId(), 0L) : seatStat.sold();
        int capacity = capacity(clazz);
        SysUser teacher = clazz.getTeacherId() == null ? null : teachers.get(clazz.getTeacherId());
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("classId", clazz.getId());
        view.put("name", clazz.getName());
        view.put("teacherId", clazz.getTeacherId());
        view.put("teacherName", teacher == null ? "老师待定" : teacher.getName());
        view.put("scheduleText", normalizeScheduleText(clazz.getScheduleText()));
        // 校区名：AI 知识块要告诉家长在哪个校区上课，目录与报名页共用同一份数据
        view.put("campusName", clazz.getCampusId() == null ? ""
                : campusNames.getOrDefault(clazz.getCampusId(), ""));
        view.put("unitName", clazz.getUnitName() == null ? "" : clazz.getUnitName());
        view.put("capacity", capacity);
        view.put("enrolled", enrolled);
        long remaining = seatStat == null ? Math.max(0, capacity - enrolled) : seatStat.free();
        view.put("remaining", remaining);
        view.put("full", remaining <= 0);
        view.put("enrolledSource", seatStat == null ? "STUDENT" : "SEAT");
        if (seatStat != null) {
            view.put("sessions", seatStat.sessions());
            view.put("seatMode", "SEAT");
        }
        return view;
    }

    /**
     * 家长端不展示测试 / 演示班级，避免内部验证数据出现在报名页
     */
    private boolean publicVisibleClass(EduClass clazz) {
        String name = clazz == null || clazz.getName() == null ? "" : clazz.getName();
        String upper = name.toUpperCase();
        return !name.contains("测试") && !upper.contains("TEST") && !upper.contains("DEMO");
    }

    /**
     * 上课时间统一成 HH:mm-HH:mm：只有一个开始时间时按 1 小时补结束时间，与其它班级展示一致
     */
    private String normalizeScheduleText(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String text = raw.trim().replaceAll("(?<!\\d)(\\d):(\\d{2})", "0$1:$2");
        if (text.matches("(?s).*\\d{2}:\\d{2}\\s*-\\s*\\d{2}:\\d{2}.*")) {
            return text;
        }
        java.util.regex.Matcher matcher = java.util.regex.Pattern.compile("(\\d{2}:\\d{2})").matcher(text);
        if (!matcher.find()) {
            return text;
        }
        String start = matcher.group(1);
        try {
            String[] parts = start.split(":");
            int minutes = Integer.parseInt(parts[0]) * 60 + Integer.parseInt(parts[1]) + 60;
            String end = String.format("%02d:%02d", minutes / 60, minutes % 60);
            return text.substring(0, matcher.end()) + "-" + end + text.substring(matcher.end());
        } catch (Exception e) {
            return text;
        }
    }

    // ==================== AI 知识源 ====================

    /** AI 可引用的商城知识：整块文本、课程名（用于与 COURSE 源去重）、课程数与可报班级数 */
    public record AiShopKnowledge(String text, java.util.Set<String> courseNames, int courseCount, int classCount) {
        public static AiShopKnowledge empty() {
            return new AiShopKnowledge("", java.util.Set.of(), 0, 0);
        }
    }

    /**
     * 报名商城知识块：课程名、适龄、级别、课时、价格、可报班级、班期与报名须知。
     * 价格是否输出由 quotePrice 控制；整块不超过 1200 字、最多 6 门课、每门 2 个班。
     */
    public AiShopKnowledge aiKnowledge(Long orgId, boolean quotePrice, int maxCourses) {
        Org org = orgMapper.selectById(orgId);
        if (org == null) {
            return AiShopKnowledge.empty();
        }
        return aiKnowledgeFromCatalog(catalog(org), quotePrice, maxCourses);
    }

    /** 试听链接默认绑定：第一门有未满班级的课程与其老师，用于链接卡片文案 */
    public record AiTrialTarget(Long courseId, String courseName, Long teacherId, String teacherName) {
    }

    /**
     * 取一个可承接试听的课程 + 老师：只从公开目录里挑未满班级，全部满班 / 未上架时返回 null。
     */
    public AiTrialTarget aiTrialTarget(Long orgId) {
        Org org = orgMapper.selectById(orgId);
        if (org == null) {
            return null;
        }
        Object rawCourses = catalog(org).get("courses");
        if (!(rawCourses instanceof List<?> courses)) {
            return null;
        }
        for (Object raw : courses) {
            if (!(raw instanceof Map<?, ?> course)) {
                continue;
            }
            Object rawClasses = course.get("classes");
            if (!(rawClasses instanceof List<?> classes)) {
                continue;
            }
            for (Object rawClass : classes) {
                if (!(rawClass instanceof Map<?, ?> clazz)) {
                    continue;
                }
                if (Boolean.TRUE.equals(clazz.get("full"))) {
                    continue;
                }
                Long courseId = longOf(course.get("courseId"));
                return new AiTrialTarget(courseId, textValue(course.get("name")),
                        longOf(clazz.get("teacherId")), textValue(clazz.get("teacherName")));
            }
        }
        return null;
    }

    /**
     * 从公开目录视图提炼知识块：只取未满班级，座位号、订单、学员与支付配置一律不进入文本。
     * 独立成静态方法便于单测，不依赖数据库。
     */
    static AiShopKnowledge aiKnowledgeFromCatalog(Map<String, Object> catalog, boolean quotePrice, int maxCourses) {
        if (catalog == null) {
            return AiShopKnowledge.empty();
        }
        int limit = maxCourses <= 0 ? 6 : Math.min(maxCourses, 12);
        Object rawCourses = catalog.get("courses");
        if (!(rawCourses instanceof List<?> courses) || courses.isEmpty()) {
            return AiShopKnowledge.empty();
        }
        StringBuilder text = new StringBuilder("【报名商城在售课程】\n");
        java.util.Set<String> names = new java.util.LinkedHashSet<>();
        int courseCount = 0;
        int classCount = 0;
        for (Object raw : courses) {
            if (courseCount >= limit || text.length() >= 1080) {
                break;
            }
            if (!(raw instanceof Map<?, ?> course)) {
                continue;
            }
            String name = textValue(course.get("name"));
            if (name.isBlank()) {
                continue;
            }
            List<?> classes = course.get("classes") instanceof List<?> list ? list : List.of();
            List<Map<?, ?>> openClasses = classes.stream()
                    .filter(item -> item instanceof Map<?, ?>)
                    .<Map<?, ?>>map(item -> (Map<?, ?>) item)
                    .filter(row -> !Boolean.TRUE.equals(row.get("full")))
                    .limit(2)
                    .toList();
            // 全部满班的课程不推荐，避免家长点进空班
            if (openClasses.isEmpty()) {
                continue;
            }
            StringBuilder line = new StringBuilder("- ").append(name);
            List<String> tags = new ArrayList<>();
            String category = textValue(course.get("category"));
            String level = textValue(course.get("level"));
            if (!category.isBlank()) {
                tags.add(category);
            }
            if (!level.isBlank() && !level.equals(category)) {
                tags.add(level);
            }
            String ageRange = textValue(course.get("ageRange"));
            if (!ageRange.isBlank()) {
                tags.add("适合 " + ageRange);
            }
            int lessons = intOf(course.get("lessons"));
            if (lessons > 0) {
                tags.add(lessons + " 课时");
            }
            if (!tags.isEmpty()) {
                line.append("（").append(String.join("，", tags)).append("）");
            }
            String intro = safeIntro(textValue(course.get("description")));
            if (!intro.isBlank()) {
                line.append("：").append(intro);
            }
            text.append(line).append("\n");
            for (Map<?, ?> clazz : openClasses) {
                text.append("  可报班：").append(classLine(clazz)).append("\n");
                classCount++;
                String session = sessionsLine(clazz);
                if (!session.isBlank()) {
                    text.append("  ").append(session).append("\n");
                }
            }
            String price = priceLine(course, quotePrice);
            if (!price.isBlank()) {
                text.append("  价格：").append(price).append("\n");
            }
            names.add(name);
            String courseName = textValue(course.get("courseName"));
            if (!courseName.isBlank()) {
                names.add(courseName);
            }
            courseCount++;
        }
        if (courseCount == 0) {
            return AiShopKnowledge.empty();
        }
        String notice = safeIntro(textValue(catalog.get("notice")));
        if (!notice.isBlank()) {
            text.append("报名须知：").append(notice.length() > 120 ? notice.substring(0, 120) : notice).append("\n");
        }
        String block = text.length() > 1200 ? text.substring(0, 1200) : text.toString();
        return new AiShopKnowledge(block, names, courseCount, classCount);
    }

    private static String classLine(Map<?, ?> clazz) {
        List<String> parts = new ArrayList<>();
        parts.add(textValue(clazz.get("name")));
        parts.add(textValue(clazz.get("teacherName")));
        parts.add(textValue(clazz.get("scheduleText")));
        parts.add(textValue(clazz.get("campusName")));
        parts.add("余 " + Math.max(0, intOf(clazz.get("remaining"))) + " 位");
        return parts.stream().filter(part -> !part.isBlank()).collect(Collectors.joining(" · "));
    }

    private static String sessionsLine(Map<?, ?> clazz) {
        Object raw = clazz.get("sessions");
        if (!(raw instanceof List<?> sessions) || sessions.isEmpty()) {
            return "";
        }
        List<String> parts = new ArrayList<>();
        for (Object item : sessions) {
            if (parts.size() >= 2) {
                break;
            }
            if (!(item instanceof Map<?, ?> session)) {
                continue;
            }
            String name = textValue(session.get("name"));
            if (name.isBlank()) {
                continue;
            }
            String start = textValue(session.get("startDate"));
            String end = textValue(session.get("endDate"));
            String range = start.isBlank() ? "" : (end.isBlank() ? start : start + "~" + end);
            int remaining = Math.max(0, intOf(session.get("remaining")));
            parts.add(name + (range.isBlank() ? "" : "（" + range + "）") + " · 余 " + remaining + " 位");
        }
        return parts.isEmpty() ? "" : "班期：" + String.join("；", parts);
    }

    private static String priceLine(Map<?, ?> course, boolean quotePrice) {
        if (!quotePrice) {
            // 价格口径未开放：只说费用与课时、班型有关，不给任何金额
            return "费用与课时、班型有关，试听后给方案";
        }
        BigDecimal price = decimalOf(course.get("price"));
        String base = price == null || price.compareTo(BigDecimal.ZERO) <= 0
                ? "价格以校区确认为准" : textValue(course.get("priceText"));
        List<String> promos = new ArrayList<>();
        if (course.get("promotions") instanceof List<?> list) {
            for (Object item : list) {
                if (promos.size() >= 2) {
                    break;
                }
                if (item instanceof Map<?, ?> promo) {
                    String name = textValue(promo.get("name"));
                    if (name.isBlank()) {
                        continue;
                    }
                    String rule = textValue(promo.get("ruleText"));
                    promos.add(rule.isBlank() ? name : name + "（" + rule + "）");
                }
            }
        }
        return base + (promos.isEmpty() ? "" : "（" + String.join("；", promos) + "）");
    }

    private static String safeIntro(String raw) {
        if (raw == null) {
            return "";
        }
        String text = raw.replaceAll("\\s+", " ").trim();
        for (String risk : List.of("承诺", "保证", "包过", "提分", "最便宜", "第一")) {
            if (text.contains(risk)) {
                return "";
            }
        }
        return text.length() > 60 ? text.substring(0, 60) : text;
    }

    private static String textValue(Object raw) {
        return raw == null ? "" : String.valueOf(raw).trim();
    }

    private static int intOf(Object raw) {
        if (raw instanceof Number number) {
            return number.intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(raw).trim());
        } catch (Exception e) {
            return 0;
        }
    }

    private static BigDecimal decimalOf(Object raw) {
        if (raw instanceof BigDecimal decimal) {
            return decimal;
        }
        if (raw == null) {
            return null;
        }
        try {
            return new BigDecimal(String.valueOf(raw).trim());
        } catch (Exception e) {
            return null;
        }
    }

    private static Long longOf(Object raw) {
        if (raw instanceof Number number) {
            long value = number.longValue();
            return value > 0 ? value : null;
        }
        if (raw == null) {
            return null;
        }
        try {
            long value = Long.parseLong(String.valueOf(raw).trim());
            return value > 0 ? value : null;
        } catch (Exception e) {
            return null;
        }
    }

    // ==================== 班期与选座 ====================

    /** 班级维度的座位汇总：sold 用于人数口径，free 用于余位，sessions 是可选班期 */
    private record SeatStat(long sold, long free, List<Map<String, Object>> sessions) {
    }

    /**
     * 按班级聚合在售班期的座位情况：余位只认 FREE（过期 LOCKED 视为可抢），
     * 人数口径按 SOLD 统计，与后台报名列表、选座页保持同一份数据。
     */
    private Map<Long, SeatStat> seatStatsByClass(Long orgId) {
        List<EduShopSession> sessions = sessionMapper.selectList(new LambdaQueryWrapper<EduShopSession>()
                .eq(EduShopSession::getOrgId, orgId)
                .eq(EduShopSession::getSaleStatus, "ON")
                .orderByAsc(EduShopSession::getStartDate)
                .orderByAsc(EduShopSession::getId));
        if (sessions.isEmpty()) {
            return Map.of();
        }
        List<com.qiming.ai.entity.EduShopSeat> seats = seatMapper.selectList(
                new LambdaQueryWrapper<com.qiming.ai.entity.EduShopSeat>()
                        .eq(com.qiming.ai.entity.EduShopSeat::getOrgId, orgId));
        LocalDateTime now = LocalDateTime.now();
        Map<Long, long[]> bySession = new LinkedHashMap<>();
        for (com.qiming.ai.entity.EduShopSeat seat : seats) {
            long[] stat = bySession.computeIfAbsent(seat.getSessionId(), key -> new long[2]);
            if (com.qiming.ai.entity.EduShopSeat.STATUS_SOLD.equals(seat.getStatus())) {
                stat[0]++;
            } else if (com.qiming.ai.entity.EduShopSeat.STATUS_FREE.equals(seat.getStatus())
                    || (com.qiming.ai.entity.EduShopSeat.STATUS_LOCKED.equals(seat.getStatus())
                    && (seat.getLockExpireAt() == null || !seat.getLockExpireAt().isAfter(now)))) {
                stat[1]++;
            }
        }
        Map<Long, SeatStat> result = new LinkedHashMap<>();
        Map<Long, List<Map<String, Object>>> sessionViews = new LinkedHashMap<>();
        Map<Long, long[]> classStat = new LinkedHashMap<>();
        for (EduShopSession session : sessions) {
            long[] stat = bySession.getOrDefault(session.getId(), new long[2]);
            long[] sum = classStat.computeIfAbsent(session.getClassId(), key -> new long[2]);
            sum[0] += stat[0];
            sum[1] += stat[1];
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", session.getId());
            item.put("sessionId", session.getId());
            item.put("name", session.getName());
            item.put("startDate", session.getStartDate());
            item.put("endDate", session.getEndDate());
            item.put("weekday", session.getWeekday());
            item.put("startTime", session.getStartTime());
            item.put("endTime", session.getEndTime());
            item.put("price", session.getPrice());
            item.put("capacity", session.getCapacity());
            item.put("seatMode", session.getSeatMode());
            item.put("sold", stat[0]);
            item.put("remaining", stat[1]);
            sessionViews.computeIfAbsent(session.getClassId(), key -> new ArrayList<>()).add(item);
        }
        classStat.forEach((classId, sum) -> result.put(classId,
                new SeatStat(sum[0], sum[1], sessionViews.getOrDefault(classId, List.of()))));
        return result;
    }

    /**
     * 公开班期列表：班期 + 实时余位 + 座位图（选座模式且机构开启选座时下发）。
     * 只给座位号与状态，不含任何订单 / 学员信息。
     */
    public Map<String, Object> sessions(Org org, Long classId) {
        Long orgId = org.getId();
        ShopSeatService.SeatConfig seatConfig = shopSeatService.config(orgId);
        LambdaQueryWrapper<EduShopSession> query = new LambdaQueryWrapper<EduShopSession>()
                .eq(EduShopSession::getOrgId, orgId)
                .eq(EduShopSession::getSaleStatus, "ON")
                .orderByAsc(EduShopSession::getStartDate)
                .orderByAsc(EduShopSession::getId);
        if (classId != null) {
            query.eq(EduShopSession::getClassId, classId);
        }
        List<Map<String, Object>> items = new ArrayList<>();
        for (EduShopSession session : sessionMapper.selectList(query)) {
            items.add(shopSeatService.seatMap(orgId, session.getId()));
        }
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("orgName", org.getName());
        view.put("seatEnabled", seatConfig.seatEnabled());
        view.put("lockMinutes", seatConfig.lockMinutes());
        view.put("maxPerOrder", seatConfig.maxPerOrder());
        view.put("sessions", items);
        return view;
    }

    // ==================== 自助报名 ====================

    /**
     * 自助报名：校验班级余位 → 建档 / 关联学员与线索 → 复用报名收费闭环开单（未收款）
     * → 应用优惠 → 发起在线支付（通道未配置时降级为线下收款登记，不返回失败）。
     * 同一手机号 + 同一班级 5 分钟内重复提交返回已存在的订单，避免家长连点生成多张单。
     * <p>
     * 学员档案、订单与线索在 TransactionTemplate 内提交，支付调用放在该事务之外；
     * 在线支付失败只回滚支付单，不会把已提交订单标记成 rollback-only，
     * 也能继续在独立事务里登记线下收款。
     */
    public Map<String, Object> enroll(Org org, EnrollRequest request) {
        Long orgId = org.getId();
        if (request == null) {
            throw new BizException("请填写报名信息");
        }
        ShopConfig config = config(orgId);
        if (!config.enrollEnabled()) {
            throw new BizException("该机构商城暂停自助报名，请联系校区老师");
        }
        Long classId = request.classId();
        if (classId == null) {
            throw new BizException("请选择要报名的班级");
        }
        String childName = clip(request.childName(), 20);
        if (childName == null || childName.isBlank()) {
            throw new BizException("请填写孩子姓名");
        }
        String parentName = clip(request.parentName(), 20);
        String phone = request.phone() == null ? "" : request.phone().trim().replace(" ", "");
        if (!PHONE.matcher(phone).matches()) {
            throw new BizException("请填写正确的手机号");
        }
        String channel = normalizeChannel(request.channel());
        String clientType = request.clientType() == null || request.clientType().isBlank()
                ? "H5" : request.clientType().trim().toUpperCase();

        EduClass clazz = classMapper.selectById(classId);
        if (clazz == null || !Objects.equals(clazz.getOrgId(), orgId)) {
            // 班级必须属于该机构，防止拿别家班级 id 报名
            throw new BizException(404, "班级不存在或已下架，请重新选择");
        }
        Course course = clazz.getCourseId() == null ? null : courseMapper.selectById(clazz.getCourseId());
        if (course == null || !Objects.equals(course.getOrgId(), orgId)
                || !"ACTIVE".equals(course.getStatus())) {
            throw new BizException("该班级所属课程已下架，请选择其他班级");
        }
        CourseItem item = pickItem(config, classId, course.getId());
        boolean whitelist = !config.courses().isEmpty();
        if (whitelist && item == null) {
            throw new BizException("该班级暂未开放网报，请选择其他班级或联系校区老师");
        }
        Map<Long, Long> enrolledMap = activeEnrolled(orgId);
        if (fullOf(clazz, enrolledMap)) {
            throw new BizException("班级「" + clazz.getName() + "」已满（"
                    + enrolledMap.getOrDefault(clazz.getId(), 0L) + "/" + capacity(clazz)
                    + "），请选择其他班级");
        }

        // 防重：同一手机号 + 同一班级 5 分钟内只留一张单，重复提交直接回原单
        EduOrder duplicate = recentDuplicateOrder(orgId, classId, phone);
        if (duplicate != null) {
            Map<String, Object> view = orderView(duplicate);
            view.put("duplicate", true);
            view.put("classId", clazz.getId());
            view.put("className", clazz.getName());
            view.put("courseName", course.getName());
            view.put("payment", latestPaymentView(orgId, duplicate.getId()));
            view.put("tip", "您刚刚已提交过该班级的报名，无需重复提交。订单号 "
                    + duplicate.getOrderNo() + "，校区老师会尽快与您确认。");
            return view;
        }

        TransactionTemplate orderTx = new TransactionTemplate(transactionManager);
        orderTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        CreatedEnrollment created = asSystem(orgId, () -> orderTx.execute(status -> {
            // 锁班级后再查一次防重单：并发提交在锁上串行，后一个请求能复用前一个已提交订单
            EduClass lockedClass = classMapper.selectOne(new LambdaQueryWrapper<EduClass>()
                    .eq(EduClass::getId, classId)
                    .eq(EduClass::getOrgId, orgId)
                    .last("FOR UPDATE"));
            if (lockedClass == null) {
                throw new BizException("班级不存在或已下架，请重新选择");
            }
            EduOrder concurrentDuplicate = recentDuplicateOrder(orgId, classId, phone);
            if (concurrentDuplicate != null) {
                return new CreatedEnrollment(concurrentDuplicate, BigDecimal.ZERO, true);
            }
            Student student = resolveStudent(orgId, request.studentId(), childName, parentName, phone, clazz);
            BigDecimal amount = item == null ? BigDecimal.ZERO : nz(item.price());
            int lessons = item != null && item.lessons() != null && item.lessons() > 0
                    ? item.lessons() : EnrollmentService.nz(course.getTotalLessons());

            // 优惠：家长显式选了就用选的，没选则自动带出当前最优方案；算不出来就按原价下单，不影响报名
            Long promotionId = request.promotionId();
            BigDecimal discount = BigDecimal.ZERO;
            boolean autoPicked = promotionId == null;
            if (amount.compareTo(BigDecimal.ZERO) > 0) {
                if (promotionId == null) {
                    Map<String, Object> preview = promotionService.publicPreview(orgId, student.getId(), amount, LocalDate.now());
                    if (preview.get("bestPromotionId") instanceof Long bestId) {
                        promotionId = bestId;
                    }
                }
                if (promotionId != null) {
                    try {
                        PromotionService.Applied applied = promotionService.publicResolve(orgId, promotionId,
                                amount, LocalDate.now(), student.getId());
                        discount = nz(applied.discountAmount());
                    } catch (BizException e) {
                        if (!autoPicked) {
                            throw e;
                        }
                        promotionId = null;
                    }
                }
            }
            BigDecimal payable = amount.subtract(discount).max(BigDecimal.ZERO);
            // 0 元单先定性：价格没配置 = 待定价（课时冻结、不计应收）；定价为 0 = 赠课；折扣减到 0 = 全额减免
            boolean priceConfigured = item != null && item.price() != null;
            String pricingMode = !priceConfigured ? "PENDING_PRICING"
                    : amount.compareTo(BigDecimal.ZERO) <= 0 ? "GIFT"
                    : payable.compareTo(BigDecimal.ZERO) <= 0 ? "DISCOUNT" : "NORMAL";
            boolean pendingPricing = "PENDING_PRICING".equals(pricingMode);

            String remark = "网报商城自助报名 " + marker(classId) + " 班级「" + clazz.getName() + "」"
                    + (!priceConfigured ? "，价格待校区确认"
                    : "GIFT".equals(pricingMode) ? "，赠课报名"
                    : "DISCOUNT".equals(pricingMode) ? "，已全额减免"
                    : "，待支付");
            if (remark.length() > 200) {
                remark = remark.substring(0, 200);
            }
            EduOrder order = enrollmentService.createOrder(
                    new EnrollmentService.OrderDraft(student.getId(), course.getId(), course.getName(), "ENROLL",
                            // 待定价单先按 0 课时开单，避免 createOrder 的 0 元分支直接发课时
                            pendingPricing ? 0 : lessons, amount, BigDecimal.ZERO, BigDecimal.ZERO, null, remark, null,
                            promotionId),
                    // 有应收才走「收款后发课时」；0 元单先留待补录，交给校区确认金额，避免白送课时
                    payable.compareTo(BigDecimal.ZERO) > 0);
            if (pendingPricing) {
                // 课时冻结：订单上保留应发课时，供后续确认价格 / 取消时回收，但不写进学员课时账户
                order.setLessons(lessons);
                // 待定价不是已结清，状态同步为 PENDING_PRICING，才能进入「报名单待补录」页签
                order.setStatus("PENDING_PRICING");
            } else if ("GIFT".equals(pricingMode)) {
                // 0 元赠课单必须走审批：先挂 PENDING_GIFT，审批通过后才发课时
                BigDecimal standardPrice = course.getUnitPrice();
                if (standardPrice == null || standardPrice.compareTo(BigDecimal.ZERO) <= 0) {
                    // 课程没配标准价：先转待定价，校区补录标准价后再赠课审批，避免台账成本为 0
                    order.setPricingMode("PENDING_PRICING");
                    order.setStatus("PENDING_PRICING");
                    order.setPricingNote("商城赠课报名，课程标准价未配置，待校区补录标准课时单价");
                    enrollmentService.ensureAmountPendingTodo(order, student);
                } else {
                    order.setPricingMode("GIFT");
                    order.setStatus("PENDING_GIFT");
                    order.setStandardUnitPrice(standardPrice.setScale(2, java.math.RoundingMode.HALF_UP));
                    zeroOrderService.ensureGiftTodo(order);
                }
            } else if ("DISCOUNT".equals(pricingMode)) {
                // 折扣减到 0 等价于全额减免：保留原价与减免额，直接结清并发课时
                order.setPricingMode("WAIVER");
                order.setStatus("PAID");
                String key = "PENDING";
                HourPackage placeholder = packageMapper.selectOne(new LambdaQueryWrapper<HourPackage>()
                        .eq(HourPackage::getOrderId, order.getId())
                        .eq(HourPackage::getStatus, "PENDING")
                        .last("limit 1"));
                if (placeholder != null) {
                    packageMapper.deleteById(placeholder.getId());
                }
                if (lessons > 0) {
                    enrollmentService.grantHours(order, student, lessons);
                }
            }
            // 分支里可能把赠课降级为待定价（课程标准价缺失），这里不能再用原始 pricingMode 覆盖
            order.setPricingMode("DISCOUNT".equals(pricingMode) ? "WAIVER"
                    : order.getPricingMode() == null ? pricingMode : order.getPricingMode());
            orderMapper.updateById(order);

            // 线索：来源统一标记「网报商城」，老线索只补记报名动作与学员关联，不重复建档
            touchLead(orgId, clazz, course, student, childName, parentName, phone, order,
                    payable.compareTo(BigDecimal.ZERO) > 0);
            return new CreatedEnrollment(order, payable, false);
        }));
        if (created == null) {
            throw new BizException("报名订单创建失败，请稍后重试");
        }
        EduOrder order = created.order();
        if (created.duplicate()) {
            Map<String, Object> view = orderView(order);
            view.put("duplicate", true);
            view.put("classId", clazz.getId());
            view.put("className", clazz.getName());
            view.put("courseName", course.getName());
            view.put("payment", latestPayView(orgId, order.getId()));
            view.put("tip", "您刚刚已提交过该班级的报名，无需重复提交。订单号 "
                    + order.getOrderNo() + "，校区老师会尽快与您确认。");
            return view;
        }
        BigDecimal payable = created.payable();

        // 支付：优先微信 APIv3（JSAPI / H5 / Native），未配置或失败时降级线下收款登记，仍然返回订单号与指引
        PaymentAttempt attempt = startPayment(orgId, order.getId(), channel, clientType,
                request.openid(), payable);
        Map<String, Object> pay = attempt.view();
        String payError = attempt.error();

        Map<String, Object> view = orderView(order);
        view.put("duplicate", false);
        view.put("classId", clazz.getId());
        view.put("className", clazz.getName());
        view.put("courseName", course.getName());
        view.put("payment", pay);
        view.put("payError", payError);
        String tip;
        if (payError != null) {
            tip = "在线支付暂不可用：" + payError + "；已为您登记线下收款，校区老师会尽快与您联系确认缴费";
        } else if (pay != null) {
            tip = pay.get("tip") == null ? "请尽快完成支付" : String.valueOf(pay.get("tip"));
        } else if (payable.compareTo(BigDecimal.ZERO) <= 0) {
            tip = "本单无需在线支付，校区老师会尽快与您联系确认报名与金额";
        } else {
            tip = "报名已提交，请等待校区老师与您确认";
        }
        view.put("tip", tip);
        log.info("shop enroll org={} order={} class={} phone={} payable={} duplicate=false",
                orgId, order.getOrderNo(), classId, mask(phone), payable);
        return view;
    }

    /**
     * 选座报名：锁座与开单在同一事务内完成，任一座位被抢走整笔回滚（订单不会残留）。
     * 支付仍在事务外发起；锁座时长与单笔座位数取机构配置。
     */
    public Map<String, Object> seatEnroll(Org org, SeatEnrollRequest request) {
        Long orgId = org.getId();
        if (request == null || request.sessionId() == null) {
            throw new BizException(4001, "请选择要报名的班期");
        }
        ShopConfig config = config(orgId);
        if (!config.enrollEnabled()) {
            throw new BizException("该机构商城暂停自助报名，请联系校区老师");
        }
        EduShopSession session = sessionMapper.selectById(request.sessionId());
        if (session == null || !Objects.equals(session.getOrgId(), orgId)) {
            throw new BizException(404, "班期不存在或已下线，请重新选择");
        }
        if (!"ON".equals(session.getSaleStatus())) {
            throw new BizException(4001, "该班期已停售，请选择其他班期");
        }
        EduClass clazz = session.getClassId() == null ? null : classMapper.selectById(session.getClassId());
        if (clazz == null || !Objects.equals(clazz.getOrgId(), orgId)) {
            throw new BizException(404, "班级不存在或已下架，请重新选择");
        }
        Course course = session.getCourseId() == null ? null : courseMapper.selectById(session.getCourseId());
        if (course == null || !Objects.equals(course.getOrgId(), orgId) || !"ACTIVE".equals(course.getStatus())) {
            throw new BizException("该班期所属课程已下架，请选择其他班期");
        }
        boolean whitelist = !config.courses().isEmpty();
        if (whitelist && pickItem(config, clazz.getId(), course.getId()) == null) {
            throw new BizException("该班期暂未开放网报，请选择其他班期或联系校区老师");
        }
        String childName = clip(request.childName(), 20);
        if (childName == null || childName.isBlank()) {
            throw new BizException("请填写孩子姓名");
        }
        String parentName = clip(request.parentName(), 20);
        String phone = request.phone() == null ? "" : request.phone().trim().replace(" ", "");
        if (!PHONE.matcher(phone).matches()) {
            throw new BizException("请填写正确的手机号");
        }
        String channel = normalizeChannel(request.channel());
        String clientType = request.clientType() == null || request.clientType().isBlank()
                ? "H5" : request.clientType().trim().toUpperCase();

        ShopSeatService.SeatConfig seatConfig = shopSeatService.config(orgId);
        boolean chooseSeat = seatConfig.seatEnabled() && !"FREE".equalsIgnoreCase(session.getSeatMode());
        List<String> seatNos = new ArrayList<>();
        if (chooseSeat) {
            if (request.seatNos() == null || request.seatNos().isEmpty()) {
                throw new BizException(4001, "请选择座位");
            }
            for (String raw : request.seatNos()) {
                if (raw != null && !raw.trim().isEmpty()) {
                    seatNos.add(raw.trim().toUpperCase());
                }
            }
            if (seatNos.isEmpty()) {
                throw new BizException(4001, "请选择座位");
            }
            if (seatNos.size() > seatConfig.maxPerOrder()) {
                throw new BizException(4001, "单笔最多选择 " + seatConfig.maxPerOrder() + " 个座位");
            }
        }

        TransactionTemplate orderTx = new TransactionTemplate(transactionManager);
        orderTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        List<String> wantedSeats = chooseSeat ? seatNos : null;
        SeatEnrollment created = asSystem(orgId, () -> orderTx.execute(status -> {
            Student student = resolveStudent(orgId, request.studentId(), childName, parentName, phone, clazz);
            BigDecimal amount = nz(session.getPrice());
            int lessons = EnrollmentService.nz(course.getTotalLessons());

            Long promotionId = request.promotionId();
            BigDecimal discount = BigDecimal.ZERO;
            boolean autoPicked = promotionId == null;
            if (amount.compareTo(BigDecimal.ZERO) > 0) {
                if (promotionId == null) {
                    Map<String, Object> preview = promotionService.publicPreview(orgId, student.getId(), amount, LocalDate.now());
                    if (preview.get("bestPromotionId") instanceof Long bestId) {
                        promotionId = bestId;
                    }
                }
                if (promotionId != null) {
                    try {
                        PromotionService.Applied applied = promotionService.publicResolve(orgId, promotionId,
                                amount, LocalDate.now(), student.getId());
                        discount = nz(applied.discountAmount());
                    } catch (BizException e) {
                        if (!autoPicked) {
                            throw e;
                        }
                        promotionId = null;
                    }
                }
            }
            BigDecimal payable = amount.subtract(discount).max(BigDecimal.ZERO);
            String remark = clip("商城选座报名 " + marker(clazz.getId()) + " #s" + session.getId() + "# 班期「"
                    + session.getName() + "」", 160);
            EduOrder order = enrollmentService.createOrder(
                    new EnrollmentService.OrderDraft(student.getId(), course.getId(), course.getName(), "ENROLL",
                            lessons, amount, BigDecimal.ZERO, BigDecimal.ZERO, null, remark, null, promotionId),
                    true);
            List<com.qiming.ai.entity.EduShopSeat> locked = wantedSeats == null
                    ? shopSeatService.autoLockSeats(orgId, order.getId(), student.getId(), session.getId(),
                    seatConfig.lockMinutes())
                    : shopSeatService.lockSeats(orgId, order.getId(), student.getId(), session.getId(),
                    wantedSeats, seatConfig.lockMinutes());
            if (locked.isEmpty()) {
                throw new BizException(409, "该座位刚被选走，请重新选择");
            }
            String seatText = locked.stream().map(com.qiming.ai.entity.EduShopSeat::getSeatNo)
                    .sorted().collect(Collectors.joining("、"));
            order.setRemark(clip(remark + "座位 " + seatText, 200));
            orderMapper.updateById(order);
            touchLead(orgId, clazz, course, student, childName, parentName, phone, order,
                    payable.compareTo(BigDecimal.ZERO) > 0);
            return new SeatEnrollment(order, payable, locked);
        }));
        if (created == null) {
            throw new BizException("报名订单创建失败，请稍后重试");
        }
        EduOrder order = created.order();
        BigDecimal payable = created.payable();

        // 支付与旧入口一致：通道不可用时降级线下收款登记，不把已锁座订单丢掉
        PaymentAttempt attempt = startPayment(orgId, order.getId(), channel, clientType,
                request.openid(), payable);
        Map<String, Object> pay = attempt.view();
        String payError = attempt.error();
        LocalDateTime lockExpireAt = created.seats().stream()
                .map(com.qiming.ai.entity.EduShopSeat::getLockExpireAt)
                .filter(Objects::nonNull).max(LocalDateTime::compareTo).orElse(null);
        Map<String, Object> view = orderView(order);
        view.put("sessionId", session.getId());
        view.put("sessionName", session.getName());
        view.put("classId", clazz.getId());
        view.put("className", clazz.getName());
        view.put("courseName", course.getName());
        view.put("seats", created.seats().stream().map(com.qiming.ai.entity.EduShopSeat::getSeatNo).sorted().toList());
        view.put("lockExpireAt", lockExpireAt);
        view.put("lockMinutes", seatConfig.lockMinutes());
        view.put("payment", pay);
        view.put("payError", payError);
        view.put("duplicate", false);
        String tip;
        if (payError != null) {
            tip = "在线支付暂不可用：" + payError + "；已为您登记线下收款，座位保留 "
                    + seatConfig.lockMinutes() + " 分钟，请尽快完成缴费";
        } else if (pay != null) {
            tip = "座位已为您锁定 " + seatConfig.lockMinutes() + " 分钟，请尽快完成支付；超时未支付座位将自动释放";        } else {
            tip = "报名已提交，校区老师会尽快与您联系确认";
        }
        view.put("tip", tip);
        log.info("shop seat enroll org={} order={} session={} seats={} payable={}",
                orgId, order.getOrderNo(), session.getId(), view.get("seats"), payable);
        return view;
    }

    private record SeatEnrollment(EduOrder order, BigDecimal payable,
                                  List<com.qiming.ai.entity.EduShopSeat> seats) {
    }

    /** 白名单命中：课程未配置班级时代表该课程全部班级可报 */
    private CourseItem pickItem(ShopConfig config, Long classId, Long courseId) {
        for (CourseItem item : config.courses()) {
            if (!Objects.equals(item.courseId(), courseId)) {
                continue;
            }
            if (item.classIds() == null || item.classIds().isEmpty()
                    || item.classIds().contains(classId)) {
                return item;
            }
        }
        return null;
    }

    /**
     * 学员解析：带 studentId 时校验归属与手机号；不带时按「手机号 + 孩子姓名」复用老档案，
     * 同家长的二宝姓名不同则另建一份档案，避免把两个孩子合并成一个人。
     */
    private Student resolveStudent(Long orgId, Long studentId, String childName, String parentName,
                                   String phone, EduClass clazz) {
        if (studentId != null) {
            Student found = studentMapper.selectById(studentId);
            if (found == null || !Objects.equals(found.getOrgId(), orgId)) {
                throw new BizException(403, "学员不存在或不属于该机构");
            }
            if (found.getParentPhone() != null && !found.getParentPhone().isBlank()
                    && !found.getParentPhone().trim().equals(phone)) {
                throw new BizException(403, "手机号与学员档案不一致，请用报名手机号重试");
            }
            return found;
        }
        List<Student> samePhone = studentMapper.selectList(new LambdaQueryWrapper<Student>()
                .eq(Student::getOrgId, orgId)
                .eq(Student::getParentPhone, phone));
        for (Student exists : samePhone) {
            if (childName.equals(exists.getName())) {
                return exists;
            }
        }
        Student student = new Student();
        student.setOrgId(orgId);
        student.setCampusId(clazz.getCampusId());
        student.setClassId(clazz.getId());
        student.setName(childName);
        student.setParentName(parentName == null || parentName.isBlank() ? childName + "家长" : parentName);
        student.setParentPhone(phone);
        student.setOwnerId(operatorId(orgId));
        student.setStatus("ACTIVE");
        student.setTotalLessons(0);
        student.setUsedLessons(0);
        student.setOwedLessons(0);
        student.setContinueSignDays(0);
        student.setAvatarColor(pickColor(childName));
        student.setCreatedAt(LocalDateTime.now());
        studentMapper.insert(student);
        parentAccountService.ensure(student);
        refreshClassCount(clazz, orgId);
        return student;
    }

    /**
     * 线索关联：新家长建一条来源「网报商城」的线索，老线索只补记报名动作、推进阶段并回写学员
     */
    private void touchLead(Long orgId, EduClass clazz, Course course, Student student, String childName,
                           String parentName, String phone, EduOrder order, boolean needPay) {
        String action = "网报商城自助报名：课程「" + course.getName() + "」班级「" + clazz.getName()
                + "」，订单 " + order.getOrderNo() + "，" + (needPay ? "待家长完成支付" : "待校区确认金额");
        Lead lead = leadMapper.selectOne(new LambdaQueryWrapper<Lead>()
                .eq(Lead::getOrgId, orgId)
                .eq(Lead::getPhone, phone)
                .eq(Lead::getDeleted, 0)
                .orderByDesc(Lead::getId)
                .last("limit 1"));
        LocalDateTime now = LocalDateTime.now();
        if (lead == null) {
            Lead created = new Lead();
            created.setOrgId(orgId);
            created.setCampusId(clazz.getCampusId());
            created.setChildName(childName);
            created.setParentName(parentName == null || parentName.isBlank() ? childName + "家长" : parentName);
            created.setPhone(phone);
            created.setSource(SOURCE_SHOP);
            created.setStage("SIGNED");
            created.setIntentLevel("A");
            created.setIntentScore(90);
            created.setOwnerId(operatorId(orgId));
            created.setStudentId(student.getId());
            created.setRemark(clip(action, 480));
            created.setDeleted(0);
            created.setCreatedAt(now);
            created.setUpdatedAt(now);
            leadMapper.insert(created);
            return;
        }
        if (lead.getStudentId() == null) {
            lead.setStudentId(student.getId());
        }
        if (lead.getCampusId() == null) {
            lead.setCampusId(clazz.getCampusId());
        }
        // 已经走到终态的线索不倒退，其余统一推进到「已报名」
        boolean signed = false;
        if (lead.getStage() == null
                || List.of("NEW", "CONTACTED", "BOOKED", "ARRIVED", "TRIAL").contains(lead.getStage())) {
            lead.setStage("SIGNED");
            signed = true;
        }
        String origin = lead.getRemark() == null ? "" : lead.getRemark().trim();
        String merged = origin.isEmpty() ? action : origin + "；" + action;
        lead.setRemark(clip(merged, 480));
        lead.setUpdatedAt(now);
        if (signed) {
            // 已报名是终态：关闭跟进任务（updateById 会忽略 null 字段，这里显式置空）
            leadMapper.update(null, new LambdaUpdateWrapper<Lead>()
                    .eq(Lead::getId, lead.getId())
                    .set(Lead::getNextFollowDate, null)
                    .set(Lead::getUpdatedAt, now));
        } else {
            leadMapper.updateById(lead);
        }
    }

    // ==================== 订单查询 ====================

    /**
     * 公开订单查询：订单号或支付单号都能查，但必须提供报名手机号后 4 位，
     * 避免通过枚举订单号看到别人家的订单与金额。
     */
    public Map<String, Object> orderStatus(Org org, String tradeNo, String phone) {
        Long orgId = org.getId();
        String key = tradeNo == null ? "" : tradeNo.trim();
        if (key.isEmpty()) {
            throw new BizException("请提供订单号或支付单号");
        }
        String digits = phone == null ? "" : phone.replaceAll("\\D", "");
        if (digits.length() < 4) {
            throw new BizException("请填写报名手机号后 4 位");
        }
        EduPayment payment = paymentMapper.selectOne(new LambdaQueryWrapper<EduPayment>()
                .eq(EduPayment::getOrgId, orgId)
                .eq(EduPayment::getOutTradeNo, key)
                .last("limit 1"));
        EduOrder order = payment == null ? null : orderMapper.selectById(payment.getOrderId());
        // 新支付单（pay_order）也要能被「订单号 + 手机号后 4 位」查到，否则家长付款后刷不出已支付
        PayOrder payOrder = null;
        if (order == null && payment == null) {
            PayOrder found = payOrderService.findByOutTradeNo(key);
            if (found != null && Objects.equals(found.getOrgId(), orgId)) {
                payOrder = found;
                order = orderMapper.selectById(found.getOrderId());
            }
        }
        if (order == null) {
            order = orderMapper.selectOne(new LambdaQueryWrapper<EduOrder>()
                    .eq(EduOrder::getOrgId, orgId)
                    .eq(EduOrder::getOrderNo, key)
                    .last("limit 1"));
        }
        if (order == null || !Objects.equals(order.getOrgId(), orgId)) {
            throw new BizException(404, "订单不存在，请核对订单号");
        }
        Student student = order.getStudentId() == null ? null : studentMapper.selectById(order.getStudentId());
        String parentPhone = student == null || student.getParentPhone() == null
                ? "" : student.getParentPhone().replaceAll("\\D", "");
        if (parentPhone.isEmpty()) {
            throw new BizException(404, "订单不存在，请核对订单号");
        }
        String tail = digits.substring(digits.length() - 4);
        if (!parentPhone.endsWith(tail)) {
            throw new BizException(403, "手机号后 4 位不匹配，无法查看该订单");
        }
        Map<String, Object> view = orderView(order);
        view.put("studentName", student.getName());
        view.put("phoneMasked", mask(parentPhone));
        view.put("payment", payOrder != null ? payOrderService.view(payOrder, false)
                : (payment == null ? null : paymentView(payment)));
        return view;
    }

    // ==================== 校方配置 ====================

    /**
     * 校方配置视图：上架配置 + 可选课程与班级（勾选用），配置页只用这一个接口
     */
    public Map<String, Object> adminView(Long orgId) {
        ShopConfig config = config(orgId);
        String raw = settingService.get(orgId, KEY_SHOP_COURSES);
        List<Map<String, Object>> options = new ArrayList<>();
        Map<Long, Long> enrolledMap = activeEnrolled(orgId);
        Map<Long, SysUser> teachers = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getOrgId, orgId))
                .stream().collect(Collectors.toMap(SysUser::getId, user -> user, (a, b) -> a));
        Map<Long, String> campusNames = campusMapper.selectList(new LambdaQueryWrapper<com.qiming.ai.entity.Campus>()
                        .eq(com.qiming.ai.entity.Campus::getOrgId, orgId))
                .stream().collect(Collectors.toMap(com.qiming.ai.entity.Campus::getId,
                        campus -> campus.getName() == null ? "" : campus.getName(), (a, b) -> a));
        List<EduClass> classes = classMapper.selectList(new LambdaQueryWrapper<EduClass>()
                .eq(EduClass::getOrgId, orgId).orderByAsc(EduClass::getId));
        for (Course course : courseMapper.selectList(new LambdaQueryWrapper<Course>()
                .eq(Course::getOrgId, orgId).eq(Course::getStatus, "ACTIVE").orderByAsc(Course::getId))) {
            List<Map<String, Object>> classViews = new ArrayList<>();
            for (EduClass clazz : classes) {
                if (!Objects.equals(clazz.getCourseId(), course.getId())) {
                    continue;
                }
                classViews.add(classView(clazz, enrolledMap, teachers, null, campusNames));
            }
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("courseId", course.getId());
            view.put("name", course.getName());
            view.put("description", course.getDescription());
            view.put("totalLessons", course.getTotalLessons());
            view.put("classes", classViews);
            options.add(view);
        }
        List<Map<String, Object>> courses = new ArrayList<>();
        for (CourseItem item : config.courses()) {
            Course course = courseMapper.selectById(item.courseId());
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("courseId", item.courseId());
            view.put("courseName", course == null ? "课程已删除" : course.getName());
            view.put("title", item.title());
            view.put("subtitle", item.subtitle());
            view.put("price", item.price());
            view.put("lessons", item.lessons());
            view.put("classIds", item.classIds());
            // 是否真的能报名：课程下一节课都没有时，家长端会把它过滤掉，
            // 配置页统计也必须按「有班课程」算，不能列表 4 门、统计 3 门
            long classCount = classes.stream()
                    .filter(clazz -> Objects.equals(clazz.getCourseId(), item.courseId())).count();
            view.put("classCount", classCount);
            view.put("visible", classCount > 0);
            courses.add(view);
        }
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("shopCode", shopCode(orgId));
        view.put("customShopCode", Objects.toString(settingService.get(orgId, KEY_SHOP_CODE), "").trim());
        view.put("shopUrl", shopUrl(orgId));
        boolean configured = raw != null && !raw.isBlank();
        view.put("configured", configured);
        // 家长端实际可见范围：未配置上架时默认全量，配置页统计按同一口径展示，避免显示 0 门造成误判
        Org org = orgMapper.selectById(orgId);
        Map<String, Object> catalog = org == null ? Map.of() : catalog(org);
        int visibleCourseCount = 0;
        int visibleClassCount = 0;
        if (catalog.get("courses") instanceof List<?> catalogCourses) {
            visibleCourseCount = catalogCourses.size();
            for (Object item : catalogCourses) {
                if (item instanceof Map<?, ?> course
                        && course.get("classes") instanceof List<?> classList) {
                    visibleClassCount += classList.size();
                }
            }
        }
        view.put("visibleCourseCount", visibleCourseCount);
        view.put("visibleClassCount", visibleClassCount);
        view.put("notice", config.notice());
        view.put("enrollEnabled", config.enrollEnabled());
        view.put("courses", courses);
        view.put("options", options);
        view.put("tip", raw == null || raw.isBlank()
                ? "当前未配置上架课程，商城会默认展示全部在售课程与未满班级；配置后只展示勾选的课程与班级"
                : "已按配置展示：家长只能看到勾选的课程与班级，已满班级会标记「已满」且不能提交报名");
        return view;
    }

    /**
     * 保存上架配置：店铺编码（唯一）+ 展示文案 + 课程 / 班级白名单，全部落到 org_setting
     */
    @Transactional
    public Map<String, Object> saveAdmin(Long orgId, Map<String, Object> body) {
        if (body == null) {
            throw new BizException("请填写商城配置");
        }
        Object rawCode = body.get("shopCode");
        String shopCode = rawCode == null ? "" : String.valueOf(rawCode).trim();
        if (!shopCode.isEmpty()) {
            if (!SHOP_CODE.matcher(shopCode).matches()) {
                throw new BizException("商城编号只能包含字母、数字、下划线与短横线，最多 32 位");
            }
            if (shopCode.chars().allMatch(Character::isDigit)) {
                throw new BizException("商城编号不能是纯数字，会和机构编号冲突");
            }
            OrgSetting other = settingMapper.selectOne(new LambdaQueryWrapper<OrgSetting>()
                    .eq(OrgSetting::getSettingKey, KEY_SHOP_CODE)
                    .eq(OrgSetting::getSettingValue, shopCode)
                    .last("limit 1"));
            if (other != null && !Objects.equals(other.getOrgId(), orgId)) {
                throw new BizException("商城编号「" + shopCode + "」已被其他机构使用，请换一个");
            }
        }
        settingService.saveValue(orgId, KEY_SHOP_CODE, shopCode);

        String notice = clip(body.get("notice") == null ? "" : String.valueOf(body.get("notice")), 200);
        boolean enabled = !body.containsKey("enrollEnabled") || bool(body.get("enrollEnabled"));
        Map<Long, Map<String, Object>> items = new LinkedHashMap<>();
        Object rawCourses = body.get("courses");
        if (rawCourses instanceof List<?> list) {
            for (Object raw : list) {
                if (!(raw instanceof Map<?, ?> node)) {
                    continue;
                }
                Long courseId = longValue(node.get("courseId"));
                if (courseId == null) {
                    continue;
                }
                Course course = courseMapper.selectById(courseId);
                if (course == null || !Objects.equals(course.getOrgId(), orgId)) {
                    throw new BizException("课程不存在，请刷新后重试");
                }
                if (!"ACTIVE".equals(course.getStatus())) {
                    throw new BizException("课程「" + course.getName() + "」已下架，不能上架到商城");
                }
                BigDecimal price = decimal(node.get("price") == null ? null : String.valueOf(node.get("price")));
                if (price != null && price.compareTo(BigDecimal.ZERO) < 0) {
                    throw new BizException("课程「" + course.getName() + "」的价格不能为负");
                }
                Integer lessons = intValue(node.get("lessons"));
                if (lessons != null && (lessons < 0 || lessons > 999)) {
                    throw new BizException("课程「" + course.getName() + "」的展示课时数应在 0-999 之间");
                }
                List<Long> classIds = new ArrayList<>();
                if (node.get("classIds") instanceof List<?> classList) {
                    for (Object rawClass : classList) {
                        Long classId = longValue(rawClass);
                        if (classId == null || classIds.contains(classId)) {
                            continue;
                        }
                        EduClass clazz = classMapper.selectById(classId);
                        if (clazz == null || !Objects.equals(clazz.getOrgId(), orgId)) {
                            throw new BizException("班级不存在，请刷新后重试");
                        }
                        if (!Objects.equals(clazz.getCourseId(), courseId)) {
                            throw new BizException("班级「" + clazz.getName() + "」不属于课程「"
                                    + course.getName() + "」");
                        }
                        classIds.add(classId);
                    }
                }
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("courseId", courseId);
                item.put("title", clip(node.get("title") == null ? "" : String.valueOf(node.get("title")), 64));
                item.put("subtitle", clip(node.get("subtitle") == null ? "" : String.valueOf(node.get("subtitle")), 200));
                item.put("price", price);
                item.put("lessons", lessons);
                item.put("classIds", classIds);
                items.put(courseId, item);
            }
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("notice", notice);
        root.put("enrollEnabled", enabled);
        root.put("courses", new ArrayList<>(items.values()));
        try {
            settingService.saveValue(orgId, KEY_SHOP_COURSES, objectMapper.writeValueAsString(root));
        } catch (Exception e) {
            throw new BizException(500, "商城配置保存失败");
        }
        log.info("shop config saved org={} courses={} enrollEnabled={}", orgId, items.size(), enabled);
        return adminView(orgId);
    }

    // ==================== 公共工具 ====================

    /** 在读学员数（按班级聚合），余位一律用这一份数据算 */
    private Map<Long, Long> activeEnrolled(Long orgId) {
        return studentMapper.selectList(new LambdaQueryWrapper<Student>()
                        .eq(Student::getOrgId, orgId)
                        .eq(Student::getStatus, "ACTIVE")
                        .isNotNull(Student::getClassId))
                .stream().collect(Collectors.groupingBy(Student::getClassId, Collectors.counting()));
    }

    private boolean fullOf(EduClass clazz, Map<Long, Long> enrolledMap) {
        return fullOf(clazz, enrolledMap, null);
    }

    private boolean fullOf(EduClass clazz, Map<Long, Long> enrolledMap, SeatStat seatStat) {
        if (seatStat != null) {
            return seatStat.free() <= 0;
        }
        return enrolledMap.getOrDefault(clazz.getId(), 0L) >= capacity(clazz);
    }

    private int capacity(EduClass clazz) {
        return clazz.getCapacity() == null || clazz.getCapacity() <= 0 ? DEFAULT_CAPACITY : clazz.getCapacity();
    }

    private void refreshClassCount(EduClass clazz, Long orgId) {
        long count = studentMapper.selectCount(new LambdaQueryWrapper<Student>()
                .eq(Student::getOrgId, orgId)
                .eq(Student::getClassId, clazz.getId())
                // 班级人数只计在读学员，流失 / 退班学员不占名额
                .eq(Student::getStatus, "ACTIVE"));
        clazz.setStudentCount((int) count);
        classMapper.updateById(clazz);
    }

    /** 订单展示：金额口径与收费单一致（应付 = 应收 - 优惠 - 已收） */
    private Map<String, Object> orderView(EduOrder order) {
        BigDecimal amount = nz(order.getAmount());
        BigDecimal discount = nz(order.getDiscount());
        BigDecimal paid = nz(order.getPaid());
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("orderId", order.getId());
        view.put("orderNo", order.getOrderNo());
        view.put("courseName", order.getCourseName());
        view.put("lessons", EnrollmentService.nz(order.getLessons()));
        view.put("amount", money(amount));
        view.put("discount", money(discount));
        view.put("payable", money(amount.subtract(discount).max(BigDecimal.ZERO)));
        view.put("paid", money(paid));
        view.put("unpaid", money(PaymentService.unpaidOf(order)));
        view.put("status", order.getStatus());
        view.put("statusText", statusText(order.getStatus()));
        view.put("pricingMode", order.getPricingMode());
        view.put("createdAt", order.getCreatedAt());
        view.put("paidAt", order.getPaidAt());
        return view;
    }

    /** 支付信息：前端据此渲染二维码 / 跳转按钮 / 线下指引 */
    private Map<String, Object> payView(PaymentService.PayResult pay) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("outTradeNo", pay.outTradeNo());
        view.put("channel", pay.channel());
        view.put("payType", pay.payType());
        view.put("qrImage", pay.qrImage());
        view.put("h5Url", pay.h5Url());
        view.put("amount", money(pay.amount()));
        view.put("status", pay.status());
        view.put("tip", pay.tip());
        return view;
    }

    /** 已存在的支付单（重复提交 / 订单查询用）：跳转地址与提示可从预支付信息里还原 */
    private Map<String, Object> paymentView(EduPayment payment) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("outTradeNo", payment.getOutTradeNo());
        view.put("channel", payment.getChannel());
        view.put("payType", payment.getPayType());
        view.put("amount", money(payment.getAmount()));
        view.put("status", payment.getStatus());
        view.put("paidAt", payment.getPaidAt());
        String h5Url = null;
        String tip = null;
        if (payment.getPrepayInfo() != null && payment.getPrepayInfo().trim().startsWith("{")) {
            try {
                JsonNode node = objectMapper.readTree(payment.getPrepayInfo());
                h5Url = node.path("h5Url").asText(null);
                tip = node.path("tip").asText(null);
            } catch (Exception ignored) {
                // 预支付信息只是展示用，解析失败不影响查单
            }
        }
        view.put("h5Url", h5Url);
        view.put("tip", tip == null ? statusTip(payment) : tip);
        return view;
    }

    private Map<String, Object> latestPayView(Long orgId, Long orderId) {
        PayOrder latest = payOrderService.latestOfOrder(orgId, orderId);
        if (latest != null) {
            return payOrderService.view(latest, false);
        }
        return latestPaymentView(orgId, orderId);
    }

    /**
     * 统一发起支付：按所选渠道走校区级微信 APIv3（JSAPI / H5 / Native）或支付宝（H5 / Native），
     * 未配置或发起失败时降级线下收款登记。返回的 view 供前端渲染二维码 / 跳转按钮 / 线下指引。
     */
    private PaymentAttempt startPayment(Long orgId, Long orderId, String channel, String clientType,
                                        String openid, BigDecimal payable) {
        if (payable.compareTo(BigDecimal.ZERO) <= 0) {
            return new PaymentAttempt(null, null);
        }
        String payError = null;
        // 商城下单也按订单所属校区取商户配置，避免家长付款落到总部商户形成二清
        Long campusId = payOrderService.resolveCampusId(orgId, orderMapper.selectById(orderId));
        boolean alipay = PaymentService.CHANNEL_ALIPAY.equalsIgnoreCase(channel);
        boolean onlineReady = alipay ? alipayConfigService.onlineReady(orgId, campusId)
                : payOrderService.onlineReady(orgId, campusId);
        if (onlineReady) {
            try {
                Map<String, Object> online = asSystem(orgId, () -> {
                    if (alipay) {
                        boolean mobile = "H5".equalsIgnoreCase(clientType);
                        return payOrderService.prepay(orgId, orderId,
                                mobile ? PayOrderService.CHANNEL_H5 : PayOrderService.CHANNEL_NATIVE,
                                mobile ? "H5" : "PC", null, null, PayOrderService.PROVIDER_ALIPAY);
                    }
                    return payOrderService.prepayForShop(orgId, orderId, clientType, openid, null);
                });
                return new PaymentAttempt(online, null);
            } catch (BizException e) {
                payError = e.getMessage();
                log.warn("shop online pay failed order={} channel={} reason={}", orderId, channel, e.getMessage());
            }
        } else {
            payError = alipay ? "支付宝在线支付未开通" : "在线支付未开通";
        }
        Map<String, Object> offline = null;
        try {
            PaymentService.PayResult pay = asSystem(orgId, () -> paymentService.create(orderId,
                    PaymentService.CHANNEL_OFFLINE, clientType));
            offline = payView(pay);
        } catch (BizException e) {
            log.warn("shop offline payment register failed order={} reason={}", orderId, e.getMessage());
        }
        return new PaymentAttempt(offline, payError);
    }

    private record PaymentAttempt(Map<String, Object> view, String error) {
    }

    private Map<String, Object> latestPaymentView(Long orgId, Long orderId) {
        EduPayment payment = paymentMapper.selectOne(new LambdaQueryWrapper<EduPayment>()
                .eq(EduPayment::getOrgId, orgId)
                .eq(EduPayment::getOrderId, orderId)
                .orderByDesc(EduPayment::getId)
                .last("limit 1"));
        return payment == null ? null : paymentView(payment);
    }

    private String statusTip(EduPayment payment) {
        if (PaymentService.STATUS_PAID.equals(payment.getStatus())) {
            return "支付已完成，校区老师会尽快与您确认上课安排";
        }
        return "订单待支付，请按页面指引完成付款或到校区前台缴费";
    }

    private String statusText(String status) {
        if ("PAID".equals(status)) {
            return "已支付";
        }
        if ("PARTIAL".equals(status)) {
            return "部分收款";
        }
        if ("REFUNDED".equals(status)) {
            return "已退费";
        }
        if ("CANCELLED".equals(status)) {
            return "已取消";
        }
        return "待支付";
    }

    private String normalizeChannel(String channel) {
        String value = channel == null ? "" : channel.trim().toUpperCase();
        if (value.isEmpty()) {
            return PaymentService.CHANNEL_OFFLINE;
        }
        if (!List.of(PaymentService.CHANNEL_WECHAT, PaymentService.CHANNEL_ALIPAY,
                PaymentService.CHANNEL_OFFLINE).contains(value)) {
            throw new BizException("支付方式不合法，请选择微信 / 支付宝 / 线下收款");
        }
        return value;
    }

    /** 5 分钟防重窗口内，备注带同一班级标记且手机号一致的最新网报订单 */
    private EduOrder recentDuplicateOrder(Long orgId, Long classId, String phone) {
        EduOrder duplicate = orderMapper.selectOne(new LambdaQueryWrapper<EduOrder>()
                .eq(EduOrder::getOrgId, orgId)
                .eq(EduOrder::getType, "ENROLL")
                .ge(EduOrder::getCreatedAt, LocalDateTime.now().minusMinutes(DEDUP_MINUTES))
                .like(EduOrder::getRemark, marker(classId))
                .orderByDesc(EduOrder::getId)
                .last("limit 1"));
        return duplicate != null && Objects.equals(phoneOf(duplicate), phone) ? duplicate : null;
    }

    private String phoneOf(EduOrder order) {
        if (order.getStudentId() == null) {
            return "";
        }
        Student student = studentMapper.selectById(order.getStudentId());
        return student == null || student.getParentPhone() == null ? "" : student.getParentPhone().trim();
    }

    /** 订单备注里的班级标记：防重与追溯都靠它，不额外加字段 */
    private String marker(Long classId) {
        return "#c" + classId + "#";
    }

    /**
     * 公开接口没有登录态：临时兜一个「系统」上下文，报名收费闭环与支付下单都靠它取机构与被操作人，
     * 执行完恢复原上下文，不影响同一线程上的其它请求
     */
    private <T> T asSystem(Long orgId, Supplier<T> action) {
        LoginUser previous = null;
        try {
            previous = UserContext.get();
        } catch (BizException ignored) {
            previous = null;
        }
        Long previousCampus = CampusContext.get();
        UserContext.set(new LoginUser(operatorId(orgId), orgId, SOURCE_SHOP, "SYSTEM"));
        try {
            return action.get();
        } finally {
            if (previous == null) {
                UserContext.clear();
            } else {
                UserContext.set(previous);
            }
            if (previousCampus == null) {
                CampusContext.clear();
            } else {
                CampusContext.set(previousCampus);
            }
        }
    }

    /** 网报单的负责人兜底成机构校长，待办与销售归属都有人可看 */
    private Long operatorId(Long orgId) {
        SysUser boss = userMapper.selectOne(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getOrgId, orgId)
                .eq(SysUser::getRole, "BOSS")
                .orderByAsc(SysUser::getId)
                .last("limit 1"));
        return boss == null ? null : boss.getId();
    }

    private String mask(String phone) {
        if (phone == null || phone.length() < 7) {
            return "";
        }
        return phone.substring(0, 3) + "****" + phone.substring(phone.length() - 4);
    }

    private String pickColor(String name) {
        String[] colors = {"#17524A", "#C0452F", "#2E7D5B", "#A96B2A", "#3E5C76", "#7A4E48"};
        return colors[Math.abs(name == null ? 0 : name.hashCode()) % colors.length];
    }

    private static BigDecimal nz(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    private static BigDecimal money(BigDecimal value) {
        return nz(value).setScale(2, RoundingMode.HALF_UP);
    }

    private static String clip(String value, int max) {
        if (value == null) {
            return "";
        }
        String text = value.trim();
        return text.length() <= max ? text : text.substring(0, max);
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isMissingNode() || value.isNull() ? "" : value.asText("");
    }

    private static BigDecimal decimal(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return new BigDecimal(raw.trim()).setScale(2, RoundingMode.HALF_UP);
        } catch (Exception e) {
            return null;
        }
    }

    private static Long longValue(Object raw) {
        if (raw == null) {
            return null;
        }
        try {
            long value = Long.parseLong(String.valueOf(raw).trim());
            return value > 0 ? value : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static Integer intValue(Object raw) {
        if (raw == null || String.valueOf(raw).isBlank()) {
            return null;
        }
        try {
            return Integer.parseInt(String.valueOf(raw).trim());
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean bool(Object raw) {
        if (raw instanceof Boolean value) {
            return value;
        }
        String text = raw == null ? "" : String.valueOf(raw).trim();
        return "1".equals(text) || "true".equalsIgnoreCase(text) || "on".equalsIgnoreCase(text);
    }
}
