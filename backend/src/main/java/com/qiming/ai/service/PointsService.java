package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.entity.EduPointsGoods;
import com.qiming.ai.entity.EduPointsLog;
import com.qiming.ai.entity.EduPointsRedemption;
import com.qiming.ai.entity.Student;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.mapper.EduPointsGoodsMapper;
import com.qiming.ai.mapper.EduPointsLogMapper;
import com.qiming.ai.mapper.EduPointsRedemptionMapper;
import com.qiming.ai.mapper.StudentMapper;
import com.qiming.ai.mapper.SysUserMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * P2-16 学员积分 / 会员体系。
 *
 * 规则存 org_setting.setting_key = points_rules，值是
 * {"checkin":5,"homework":3,"activity":10}；打卡、作业提交成功时自动加分，
 * 活动积分由老师用「手动加减」发放。
 *
 * 余额不单独建表，直接按 edu_points_log.points 求和（正数加分、负数扣分），
 * 明细与余额永远一致；自动加分按 biz_key（refType:refId）唯一判重，重复提交不重复加分。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PointsService {

    /** 积分规则配置 key */
    public static final String KEY_POINTS_RULES = "points_rules";

    public static final String TYPE_EARN = "EARN";
    public static final String TYPE_REDEEM = "REDEEM";
    public static final String TYPE_ADJUST = "ADJUST";
    public static final String TYPE_REFUND = "REFUND";

    /** 业务来源：打卡 / 作业 / 兑换礼品 */
    public static final String REF_CHECKIN = "CHECKIN";
    public static final String REF_HOMEWORK = "HOMEWORK";
    public static final String REF_GOODS = "GOODS";
    /** 取消兑换退分：ref_id 为履约单 id，同一张单只允许一条正向退分流水 */
    public static final String REF_REDEEM_CANCEL = "REDEEM_CANCEL";

    public static final String REDEEM_PENDING = "PENDING";
    public static final String REDEEM_FULFILLED = "FULFILLED";
    public static final String REDEEM_CANCELED = "CANCELED";

    public static final String GOODS_GIFT = "GIFT";
    public static final String GOODS_LESSON = "LESSON";
    public static final String STATUS_ON = "ON";
    public static final String STATUS_OFF = "OFF";

    public static final int DEFAULT_CHECKIN_POINTS = 5;
    public static final int DEFAULT_HOMEWORK_POINTS = 3;
    public static final int DEFAULT_ACTIVITY_POINTS = 10;

    /** 单次调整 / 规则上限，避免误填巨大数值 */
    private static final int MAX_RULE_POINTS = 1000;
    private static final int MAX_ADJUST_POINTS = 10000;

    private final EduPointsLogMapper logMapper;
    private final EduPointsGoodsMapper goodsMapper;
    private final EduPointsRedemptionMapper redemptionMapper;
    private final SysUserMapper userMapper;
    private final StudentMapper studentMapper;
    private final SettingService settingService;
    private final EnrollmentService enrollmentService;
    private final ObjectMapper objectMapper;

    // ---------------- 积分规则 ----------------

    /**
     * 机构积分规则：配置损坏或未配置时回落到默认值
     */
    public Map<String, Object> rules(Long orgId) {
        Map<String, Object> parsed = parseRules(settingService.get(orgId, KEY_POINTS_RULES));
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("checkin", intOf(parsed.get("checkin"), DEFAULT_CHECKIN_POINTS));
        view.put("homework", intOf(parsed.get("homework"), DEFAULT_HOMEWORK_POINTS));
        view.put("activity", intOf(parsed.get("activity"), DEFAULT_ACTIVITY_POINTS));
        return view;
    }

    public Map<String, Object> saveRules(Long orgId, Map<String, Object> body) {
        if (body == null) {
            throw new BizException("缺少积分规则");
        }
        Map<String, Object> current = rules(orgId);
        Map<String, Object> next = new LinkedHashMap<>();
        next.put("checkin", clampPoints(body.get("checkin"), intOf(current.get("checkin"), DEFAULT_CHECKIN_POINTS)));
        next.put("homework", clampPoints(body.get("homework"), intOf(current.get("homework"), DEFAULT_HOMEWORK_POINTS)));
        next.put("activity", clampPoints(body.get("activity"), intOf(current.get("activity"), DEFAULT_ACTIVITY_POINTS)));
        try {
            settingService.saveValue(orgId, KEY_POINTS_RULES, objectMapper.writeValueAsString(next));
        } catch (Exception e) {
            throw new BizException(500, "积分规则保存失败");
        }
        return rules(orgId);
    }

    private Map<String, Object> parseRules(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            Object parsed = objectMapper.readValue(json, Object.class);
            if (parsed instanceof Map<?, ?> map) {
                Map<String, Object> result = new LinkedHashMap<>();
                map.forEach((key, value) -> result.put(String.valueOf(key), value));
                return result;
            }
        } catch (Exception e) {
            log.warn("积分规则解析失败，使用默认值: {}", e.getMessage());
        }
        return Map.of();
    }

    // ---------------- 自动加分 ----------------

    /**
     * 打卡完成加分；同一打卡记录只加一次
     */
    public void earnForCheckin(Long orgId, Long studentId, Long checkinId) {
        int points = intOf(rules(orgId).get("checkin"), DEFAULT_CHECKIN_POINTS);
        earn(orgId, studentId, REF_CHECKIN, checkinId, points, "完成打卡");
    }

    /**
     * 作业提交成功加分；同一份作业只加一次
     */
    public void earnForHomework(Long orgId, Long studentId, Long homeworkId) {
        int points = intOf(rules(orgId).get("homework"), DEFAULT_HOMEWORK_POINTS);
        earn(orgId, studentId, REF_HOMEWORK, homeworkId, points, "提交作业");
    }

    /**
     * 幂等加分：先按 ref_type + ref_id 查重，已加过直接返回；
     * 兑换流水不参与这条判重（同一学员可以重复兑换同一礼品）
     */
    private void earn(Long orgId, Long studentId, String refType, Long refId, int points, String reason) {
        if (studentId == null || refId == null || points <= 0) {
            return;
        }
        if (existsRef(orgId, refType, refId)) {
            return;
        }
        EduPointsLog entry = new EduPointsLog();
        entry.setOrgId(orgId);
        entry.setStudentId(studentId);
        entry.setType(TYPE_EARN);
        entry.setPoints(points);
        entry.setReason(reason);
        entry.setRefType(refType);
        entry.setRefId(refId);
        entry.setBizKey(refType + ":" + refId);
        entry.setCreatedAt(LocalDateTime.now());
        try {
            logMapper.insert(entry);
        } catch (DuplicateKeyException e) {
            log.debug("积分已加过，忽略重复写入: {} {}", refType, refId);
        }
    }

    private boolean existsRef(Long orgId, String refType, Long refId) {
        return logMapper.selectCount(new LambdaQueryWrapper<EduPointsLog>()
                .eq(EduPointsLog::getOrgId, orgId)
                .eq(EduPointsLog::getRefType, refType)
                .eq(EduPointsLog::getRefId, refId)) > 0;
    }

    // ---------------- 查询 ----------------

    /**
     * 学员积分：余额、累计获得 / 累计兑换与最近明细
     */
    public Map<String, Object> studentView(Long orgId, Long studentId, int limit) {
        Student student = requireStudent(orgId, studentId);
        List<EduPointsLog> logs = logMapper.selectList(new LambdaQueryWrapper<EduPointsLog>()
                .eq(EduPointsLog::getOrgId, orgId)
                .eq(EduPointsLog::getStudentId, studentId)
                .orderByDesc(EduPointsLog::getId)
                .last("limit " + Math.max(1, Math.min(limit, 100))));

        Map<String, Object> view = new LinkedHashMap<>();
        view.put("studentId", student.getId());
        view.put("studentName", student.getName());
        view.put("balance", balance(orgId, studentId));
        // 取消兑换的 REFUND 是退分而非新增获得，不计入累计获得；其余正向流水保持原口径
        view.put("earned", sumBy(orgId, studentId, "points > 0 AND type <> 'REFUND'"));
        view.put("redeemed", Math.abs(sumBy(orgId, studentId, "points < 0")));

        // 最近兑换单：新兑换流水用 bizKey=REDEEM:<履约单id> 关联，家长端据此显示待领取 / 已领取。
        List<EduPointsRedemption> recent = redemptionMapper.selectList(
                new LambdaQueryWrapper<EduPointsRedemption>()
                        .eq(EduPointsRedemption::getOrgId, orgId)
                        .eq(EduPointsRedemption::getStudentId, studentId)
                        .orderByDesc(EduPointsRedemption::getId)
                        .last("limit 20"));
        Map<Long, EduPointsRedemption> byId = recent.stream()
                .collect(Collectors.toMap(EduPointsRedemption::getId, item -> item, (a, b) -> a));
        Map<Long, EduPointsGoods> goodsById = goodsMap(orgId,
                recent.stream().map(EduPointsRedemption::getGoodsId).filter(Objects::nonNull).distinct().toList());
        view.put("logs", logs.stream().map(entry -> {
            EduPointsRedemption redemption = redemptionOfLog(entry, byId);
            // Map.of 系列不允许 get(null)，没有关联兑换单时商品直接传 null
            EduPointsGoods goods = redemption == null || redemption.getGoodsId() == null
                    ? null : goodsById.get(redemption.getGoodsId());
            return logView(entry, redemption, goods);
        }).toList());
        view.put("redemptions", recent.stream()
                .map(item -> redemptionView(item, student, null,
                        item.getGoodsId() == null ? null : goodsById.get(item.getGoodsId())))
                .toList());
        return view;
    }

    private EduPointsRedemption redemptionOfLog(EduPointsLog entry,
                                                 Map<Long, EduPointsRedemption> byId) {
        String key = entry.getBizKey();
        if (key == null || !key.startsWith("REDEEM:")) {
            return null;
        }
        try {
            return byId.get(Long.valueOf(key.substring("REDEEM:".length())));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private Map<String, Object> logView(EduPointsLog entry, EduPointsRedemption redemption,
                                         EduPointsGoods goods) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", entry.getId());
        view.put("type", entry.getType());
        view.put("typeLabel", typeLabel(entry.getType()));
        view.put("points", entry.getPoints());
        view.put("reason", entry.getReason());
        view.put("refType", entry.getRefType());
        view.put("refId", entry.getRefId());
        view.put("createdAt", entry.getCreatedAt());
        if (redemption != null) {
            view.put("redemptionId", redemption.getId());
            view.put("redemptionStatus", redemption.getStatus());
            view.put("redemptionStatusLabel", redemptionStatusLabel(redemption.getStatus(), goods));
            view.put("fulfilledAt", redemption.getFulfilledAt());
        }
        return view;
    }

    private String typeLabel(String type) {
        if (TYPE_EARN.equals(type)) {
            return "获得积分";
        }
        if (TYPE_REDEEM.equals(type)) {
            return "兑换扣分";
        }
        if (TYPE_ADJUST.equals(type)) {
            return "手动调整";
        }
        if (TYPE_REFUND.equals(type)) {
            return "取消退回";
        }
        return type == null ? "" : type;
    }

    /** 余额 = 积分流水求和，正负号已包含在流水里 */
    public int balance(Long orgId, Long studentId) {
        return sumBy(orgId, studentId, null);
    }

    private int sumBy(Long orgId, Long studentId, String condition) {
        QueryWrapper<EduPointsLog> query = new QueryWrapper<EduPointsLog>()
                .select("COALESCE(SUM(points),0) AS total")
                .eq("org_id", orgId)
                .eq("student_id", studentId);
        if (condition != null) {
            query.apply(condition);
        }
        List<Object> values = logMapper.selectObjs(query);
        if (values == null || values.isEmpty() || values.get(0) == null) {
            return 0;
        }
        return intOf(values.get(0), 0);
    }

    // ---------------- 手动加减 ----------------

    /**
     * 老师 / 校长手动加减积分（活动奖励等），必须写原因；写操作本身由操作审计落库
     */
    @Transactional
    public Map<String, Object> adjust(Long orgId, Long studentId, Integer points, String reason, Long operatorId) {
        if (points == null || points == 0) {
            throw new BizException("积分调整数量不能为 0");
        }
        if (Math.abs(points) > MAX_ADJUST_POINTS) {
            throw new BizException("单次调整不能超过 " + MAX_ADJUST_POINTS + " 分");
        }
        String text = reason == null ? "" : reason.trim();
        if (text.isEmpty()) {
            throw new BizException("请填写调整原因");
        }
        // 扣减与兑换锁同一学员行，串行计算「流水求和余额」，避免两个并发负数调整同时通过校验
        Student student = points < 0 ? lockStudent(orgId, studentId) : requireStudent(orgId, studentId);
        if (points < 0 && balance(orgId, studentId) + points < 0) {
            throw new BizException("积分不足，扣减后余额不能为负");
        }
        EduPointsLog entry = new EduPointsLog();
        entry.setOrgId(orgId);
        entry.setStudentId(student.getId());
        entry.setType(TYPE_ADJUST);
        entry.setPoints(points);
        entry.setReason(text.length() > 200 ? text.substring(0, 200) : text);
        entry.setOperatorId(operatorId);
        entry.setCreatedAt(LocalDateTime.now());
        logMapper.insert(entry);
        return studentView(orgId, studentId, 10);
    }

    // ---------------- 积分礼品 ----------------

    /**
     * 礼品列表：includeOff = true 时返回全部（管理端），否则只返回在售（兑换页）
     */
    public List<Map<String, Object>> goods(Long orgId, boolean includeOff) {
        LambdaQueryWrapper<EduPointsGoods> query = new LambdaQueryWrapper<EduPointsGoods>()
                .eq(EduPointsGoods::getOrgId, orgId)
                .orderByDesc(EduPointsGoods::getId);
        if (!includeOff) {
            query.eq(EduPointsGoods::getStatus, STATUS_ON);
        }
        return goodsMapper.selectList(query).stream().map(this::goodsView).toList();
    }

    private Map<String, Object> goodsView(EduPointsGoods goods) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", goods.getId());
        view.put("name", goods.getName());
        view.put("points", goods.getPoints() == null ? 0 : goods.getPoints());
        view.put("stock", goods.getStock() == null ? 0 : goods.getStock());
        view.put("type", goods.getType());
        view.put("typeLabel", GOODS_LESSON.equals(goods.getType()) ? "赠送课时" : "实物礼品");
        view.put("status", goods.getStatus());
        view.put("statusLabel", STATUS_OFF.equals(goods.getStatus()) ? "已下架" : "在售");
        view.put("createdAt", goods.getCreatedAt());
        return view;
    }

    public Map<String, Object> goodsDetail(Long orgId, Long id) {
        return goodsView(requireGoods(orgId, id));
    }

    /**
     * 删除礼品：已被兑换过的礼品保留档案，只能下架；从未兑换的可物理删除，便于清理测试数据
     */
    public Map<String, Object> deleteGoods(Long orgId, Long id) {
        EduPointsGoods goods = requireGoods(orgId, id);
        long used = redemptionMapper.selectCount(new LambdaQueryWrapper<EduPointsRedemption>()
                .eq(EduPointsRedemption::getOrgId, orgId)
                .eq(EduPointsRedemption::getGoodsId, id));
        if (used > 0) {
            throw new BizException("该礼品已有 " + used + " 条兑换记录，不能删除，请改为下架");
        }
        goodsMapper.deleteById(id);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("deleted", true);
        result.put("id", id);
        result.put("name", goods.getName());
        return result;
    }

    public Map<String, Object> createGoods(Long orgId, Map<String, Object> body) {
        EduPointsGoods goods = new EduPointsGoods();
        goods.setOrgId(orgId);
        goods.setName(goodsName(body.get("name")));
        goods.setPoints(goodsPoints(body.get("points")));
        goods.setStock(goodsStock(body.get("stock")));
        goods.setType(goodsType(body.get("type")));
        goods.setStatus(goodsStatus(body.get("status")));
        goods.setCreatedAt(LocalDateTime.now());
        goodsMapper.insert(goods);
        return goodsView(goods);
    }

    public Map<String, Object> updateGoods(Long orgId, Long id, Map<String, Object> body) {
        EduPointsGoods goods = requireGoods(orgId, id);
        if (body == null) {
            return goodsView(goods);
        }
        if (body.containsKey("name")) {
            goods.setName(goodsName(body.get("name")));
        }
        if (body.containsKey("points")) {
            goods.setPoints(goodsPoints(body.get("points")));
        }
        if (body.containsKey("stock")) {
            goods.setStock(goodsStock(body.get("stock")));
        }
        if (body.containsKey("type")) {
            goods.setType(goodsType(body.get("type")));
        }
        if (body.containsKey("status")) {
            goods.setStatus(goodsStatus(body.get("status")));
        }
        goodsMapper.updateById(goods);
        return goodsView(goods);
    }

    /**
     * 兑换礼品：余额校验与扣减在同一事务内完成，
     * 先锁住学员行再算余额，库存用「stock > 0」条件更新，避免并发重复扣分 / 超卖。
     * LESSON 类礼品兑换成功后为该学员增加 1 节赠送课时（走统一课时入口，写 GRANT 流水）。
     */
    @Transactional
    public Map<String, Object> redeem(Long orgId, Long studentId, Long goodsId, Long operatorId) {
        if (goodsId == null) {
            throw new BizException("请选择要兑换的礼品");
        }
        Student student = lockStudent(orgId, studentId);
        EduPointsGoods goods = requireGoods(orgId, goodsId);
        if (!STATUS_ON.equals(goods.getStatus())) {
            throw new BizException("该礼品已下架");
        }
        int cost = goods.getPoints() == null ? 0 : goods.getPoints();
        if (cost <= 0) {
            throw new BizException("礼品积分设置有误，请联系校区");
        }
        int balance = balance(orgId, studentId);
        if (balance < cost) {
            throw new BizException("积分不足，当前余额 " + balance + " 分");
        }
        int updated = goodsMapper.update(null, new LambdaUpdateWrapper<EduPointsGoods>()
                .eq(EduPointsGoods::getId, goods.getId())
                .gt(EduPointsGoods::getStock, 0)
                .setSql("stock = stock - 1"));
        if (updated != 1) {
            throw new BizException("该礼品库存不足或已兑完");
        }

        boolean lessonGoods = GOODS_LESSON.equals(goods.getType());
        LocalDateTime now = LocalDateTime.now();
        EduPointsRedemption redemption = new EduPointsRedemption();
        redemption.setOrgId(orgId);
        redemption.setStudentId(student.getId());
        redemption.setGoodsId(goods.getId());
        redemption.setGoodsName(goods.getName());
        redemption.setPoints(cost);
        redemption.setStatus(lessonGoods ? REDEEM_FULFILLED : REDEEM_PENDING);
        redemption.setCreatedAt(now);
        if (lessonGoods) {
            redemption.setFulfilledBy(operatorId);
            redemption.setFulfilledAt(now);
        }
        redemptionMapper.insert(redemption);

        EduPointsLog entry = new EduPointsLog();
        entry.setOrgId(orgId);
        entry.setStudentId(student.getId());
        entry.setType(TYPE_REDEEM);
        entry.setPoints(-cost);
        entry.setReason("兑换礼品：" + goods.getName());
        entry.setRefType(REF_GOODS);
        entry.setRefId(goods.getId());
        // 仅用于把兑换流水关联到本次履约单；唯一键保证历史自动加分幂等逻辑不受影响
        entry.setBizKey("REDEEM:" + redemption.getId());
        entry.setOperatorId(operatorId);
        entry.setCreatedAt(now);
        logMapper.insert(entry);

        if (lessonGoods) {
            enrollmentService.applyHours(student, 1, "GRANT",
                    "积分兑换赠送课时：" + goods.getName() + "（" + cost + " 分）", null);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("redemptionId", redemption.getId());
        result.put("status", redemption.getStatus());
        result.put("statusLabel", redemptionStatusLabel(redemption.getStatus(), goods));
        result.put("goodsId", goods.getId());
        result.put("goodsName", goods.getName());
        result.put("cost", cost);
        result.put("balance", balance(orgId, studentId));
        result.put("lessonGranted", lessonGoods);
        return result;
    }

    // ---------------- 实物礼品履约 / 取消退分 ----------------

    /**
     * 校长 / 老师查看兑换单。status=PENDING 时供设置页展示待办；
     * 学员姓名与领取人姓名批量补齐，避免逐条查询。
     */
    public List<Map<String, Object>> redemptions(Long orgId, String status, List<Long> studentScope) {
        if (studentScope != null && studentScope.isEmpty()) {
            return List.of();
        }
        String normalized = status == null ? "" : status.trim().toUpperCase();
        LambdaQueryWrapper<EduPointsRedemption> query = new LambdaQueryWrapper<EduPointsRedemption>()
                .eq(EduPointsRedemption::getOrgId, orgId)
                .in(studentScope != null, EduPointsRedemption::getStudentId, studentScope)
                .orderByDesc(EduPointsRedemption::getId);
        if (!normalized.isEmpty() && !"ALL".equals(normalized)) {
            if (!Set.of(REDEEM_PENDING, REDEEM_FULFILLED, REDEEM_CANCELED).contains(normalized)) {
                throw new BizException("兑换状态不正确");
            }
            query.eq(EduPointsRedemption::getStatus, normalized);
        }
        // 待办与角标需要完整数量；历史列表只展示最近 200 条，避免设置页一次渲染过多
        if (!REDEEM_PENDING.equals(normalized)) {
            query.last("limit 200");
        }
        List<EduPointsRedemption> rows = redemptionMapper.selectList(query);
        Map<Long, Student> students = studentMap(orgId,
                rows.stream().map(EduPointsRedemption::getStudentId).toList());
        Map<Long, EduPointsGoods> goods = goodsMap(orgId,
                rows.stream().map(EduPointsRedemption::getGoodsId).toList());
        Map<Long, SysUser> operators = userMap(rows.stream()
                .map(EduPointsRedemption::getFulfilledBy).filter(Objects::nonNull).toList());
        return rows.stream().map(row -> redemptionView(row,
                row.getStudentId() == null ? null : students.get(row.getStudentId()),
                row.getFulfilledBy() == null ? null : operators.get(row.getFulfilledBy()),
                row.getGoodsId() == null ? null : goods.get(row.getGoodsId()))).toList();
    }

    /** 标记已领取：重复调用幂等返回原单；已取消的单不能再履约 */
    @Transactional
    public Map<String, Object> fulfill(Long orgId, Long id, Long operatorId) {
        EduPointsRedemption row = lockRedemption(orgId, id);
        if (REDEEM_CANCELED.equals(row.getStatus())) {
            throw new BizException("该兑换已取消并退回积分，不能再标记领取");
        }
        if (!REDEEM_FULFILLED.equals(row.getStatus())) {
            row.setStatus(REDEEM_FULFILLED);
            row.setFulfilledBy(operatorId);
            row.setFulfilledAt(LocalDateTime.now());
            redemptionMapper.updateById(row);
        }
        return redemptionView(row, requireStudent(orgId, row.getStudentId()), null, null);
    }

    /**
     * 取消兑换并退回积分：只允许取消待领取实物单。
     * 重复取消直接返回原状态，不重复退分；已发放课时 / 已领取礼品不可取消。
     */
    @Transactional
    public Map<String, Object> cancel(Long orgId, Long id, Long operatorId) {
        EduPointsRedemption row = lockRedemption(orgId, id);
        if (REDEEM_CANCELED.equals(row.getStatus())) {
            return redemptionView(row, requireStudent(orgId, row.getStudentId()), null, null);
        }
        if (REDEEM_FULFILLED.equals(row.getStatus())) {
            throw new BizException(GOODS_LESSON.equals(goodsType(orgId, row.getGoodsId()))
                    ? "课时已自动发放，不能取消兑换" : "礼品已领取，不能取消兑换");
        }
        Student student = lockStudent(orgId, row.getStudentId());
        row.setStatus(REDEEM_CANCELED);
        // fulfilled_by / fulfilled_at 只表示实际领取；取消操作人写入退分流水与操作审计
        redemptionMapper.updateById(row);
        // 待领取取消意味着礼品未出库，恢复兑换时扣减的 1 份库存；重复取消在上面已直接返回，不会重复回补
        goodsMapper.update(null, new LambdaUpdateWrapper<EduPointsGoods>()
                .eq(EduPointsGoods::getId, row.getGoodsId())
                .eq(EduPointsGoods::getOrgId, orgId)
                .setSql("stock = stock + 1"));

        EduPointsLog refund = new EduPointsLog();
        refund.setOrgId(orgId);
        refund.setStudentId(student.getId());
        refund.setType(TYPE_REFUND);
        refund.setPoints(row.getPoints());
        refund.setReason("取消兑换退回积分：" + row.getGoodsName());
        refund.setRefType(REF_REDEEM_CANCEL);
        refund.setRefId(row.getId());
        refund.setBizKey("REDEEM_CANCEL:" + row.getId());
        refund.setOperatorId(operatorId);
        refund.setCreatedAt(LocalDateTime.now());
        try {
            logMapper.insert(refund);
        } catch (DuplicateKeyException e) {
            // 极端并发下唯一键兜底：另一请求已退分，当前事务回滚后由前端重新读取状态
            throw new BizException("该兑换已退分，请勿重复操作");
        }
        return redemptionView(row, student, null, null);
    }

    private String goodsType(Long orgId, Long goodsId) {
        EduPointsGoods goods = goodsId == null ? null : goodsMapper.selectById(goodsId);
        return goods != null && Objects.equals(goods.getOrgId(), orgId) ? goods.getType() : GOODS_GIFT;
    }

    /** 操作前由控制器校验该兑换学员是否在当前老师 / 校长的数据范围内 */
    public Long redemptionStudentId(Long orgId, Long id) {
        EduPointsRedemption row = id == null ? null : redemptionMapper.selectById(id);
        if (row == null || !Objects.equals(row.getOrgId(), orgId)) {
            throw new BizException("兑换记录不存在");
        }
        return row.getStudentId();
    }

    private EduPointsRedemption lockRedemption(Long orgId, Long id) {
        EduPointsRedemption row = id == null ? null : redemptionMapper.selectOne(
                new LambdaQueryWrapper<EduPointsRedemption>()
                        .eq(EduPointsRedemption::getId, id)
                        .eq(EduPointsRedemption::getOrgId, orgId)
                        .last("FOR UPDATE"));
        if (row == null) {
            throw new BizException("兑换记录不存在");
        }
        return row;
    }

    private Map<String, Object> redemptionView(EduPointsRedemption row, Student student,
                                                 SysUser operator, EduPointsGoods goods) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", row.getId());
        view.put("studentId", row.getStudentId());
        view.put("studentName", student == null ? "学员" : student.getName());
        view.put("goodsId", row.getGoodsId());
        view.put("goodsName", row.getGoodsName());
        view.put("points", row.getPoints());
        view.put("status", row.getStatus());
        view.put("statusLabel", redemptionStatusLabel(row.getStatus(), goods));
        view.put("goodsType", goods == null ? GOODS_GIFT : goods.getType());
        view.put("fulfilledBy", row.getFulfilledBy());
        view.put("fulfilledByName", operator == null ? "" : operator.getName());
        view.put("fulfilledAt", row.getFulfilledAt());
        view.put("createdAt", row.getCreatedAt());
        return view;
    }

    private String redemptionStatusLabel(String status, EduPointsGoods goods) {
        if (REDEEM_PENDING.equals(status)) {
            return "待领取";
        }
        if (REDEEM_FULFILLED.equals(status)) {
            return goods != null && GOODS_LESSON.equals(goods.getType()) ? "已发放" : "已领取";
        }
        if (REDEEM_CANCELED.equals(status)) {
            return "已取消·已退分";
        }
        return status == null ? "" : status;
    }

    private Map<Long, Student> studentMap(Long orgId, List<Long> ids) {
        List<Long> distinct = ids.stream().filter(Objects::nonNull).distinct().toList();
        if (distinct.isEmpty()) {
            return Map.of();
        }
        return studentMapper.selectList(new LambdaQueryWrapper<Student>()
                        .eq(Student::getOrgId, orgId)
                        .in(Student::getId, distinct)).stream()
                .collect(Collectors.toMap(Student::getId, Function.identity(), (a, b) -> a));
    }

    private Map<Long, EduPointsGoods> goodsMap(Long orgId, List<Long> ids) {
        List<Long> distinct = ids.stream().filter(Objects::nonNull).distinct().toList();
        if (distinct.isEmpty()) {
            return Map.of();
        }
        return goodsMapper.selectList(new LambdaQueryWrapper<EduPointsGoods>()
                        .eq(EduPointsGoods::getOrgId, orgId)
                        .in(EduPointsGoods::getId, distinct)).stream()
                .collect(Collectors.toMap(EduPointsGoods::getId, Function.identity(), (a, b) -> a));
    }

    private Map<Long, SysUser> userMap(List<Long> ids) {
        List<Long> distinct = ids.stream().filter(Objects::nonNull).distinct().toList();
        if (distinct.isEmpty()) {
            return Map.of();
        }
        return userMapper.selectBatchIds(distinct).stream()
                .collect(Collectors.toMap(SysUser::getId, Function.identity(), (a, b) -> a));
    }

    private EduPointsGoods requireGoods(Long orgId, Long id) {
        EduPointsGoods goods = id == null ? null : goodsMapper.selectById(id);
        if (goods == null || !Objects.equals(goods.getOrgId(), orgId)) {
            // 资源不存在统一返回 404，与退费 / 课酬 / 权限模块保持一致
            throw new BizException(404, "礼品不存在");
        }
        return goods;
    }

    private Student requireStudent(Long orgId, Long studentId) {
        Student student = studentId == null ? null : studentMapper.selectById(studentId);
        if (student == null || !Objects.equals(student.getOrgId(), orgId)) {
            throw new BizException("学员不存在");
        }
        return student;
    }

    /** 积分扣减 / 兑换的统一互斥锁；必须在 @Transactional 方法内调用 */
    private Student lockStudent(Long orgId, Long studentId) {
        Student student = studentId == null ? null : studentMapper.selectOne(new LambdaQueryWrapper<Student>()
                .eq(Student::getId, studentId)
                .eq(Student::getOrgId, orgId)
                .last("FOR UPDATE"));
        if (student == null) {
            throw new BizException("学员不存在");
        }
        return student;
    }

    private String goodsName(Object raw) {
        String name = raw == null ? "" : String.valueOf(raw).trim();
        if (name.isEmpty()) {
            throw new BizException("请填写礼品名称");
        }
        return name.length() > 120 ? name.substring(0, 120) : name;
    }

    private int goodsPoints(Object raw) {
        int value = intOf(raw, 0);
        if (value <= 0) {
            throw new BizException("兑换所需积分需大于 0");
        }
        return Math.min(value, MAX_ADJUST_POINTS);
    }

    private int goodsStock(Object raw) {
        return Math.max(0, intOf(raw, 0));
    }

    private String goodsType(Object raw) {
        String type = raw == null ? "" : String.valueOf(raw).trim().toUpperCase();
        return GOODS_LESSON.equals(type) ? GOODS_LESSON : GOODS_GIFT;
    }

    private String goodsStatus(Object raw) {
        String status = raw == null ? "" : String.valueOf(raw).trim().toUpperCase();
        return STATUS_OFF.equals(status) ? STATUS_OFF : STATUS_ON;
    }

    private int clampPoints(Object raw, int fallback) {
        if (raw == null) {
            return fallback;
        }
        return Math.max(0, Math.min(MAX_RULE_POINTS, intOf(raw, fallback)));
    }

    private int intOf(Object raw, int fallback) {
        if (raw instanceof Number number) {
            return number.intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(raw).trim());
        } catch (Exception e) {
            return fallback;
        }
    }
}
