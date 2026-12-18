package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.entity.EduOrder;
import com.qiming.ai.entity.EduPromotion;
import com.qiming.ai.entity.EduPromotionApply;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.mapper.EduPromotionApplyMapper;
import com.qiming.ai.mapper.EduPromotionMapper;
import com.qiming.ai.mapper.SysUserMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * P0-5 优惠方案与价格策略：满减 / 满折 / 满赠 / 限时
 * <p>
 * 计算口径：订单原价（EduOrder.amount）达到门槛后按方案算出一笔优惠金额，
 * 最终应付 = 原价 - 优惠（EduOrder.discount），一张订单只用一条优惠（不叠加）。
 * 方案必须审批通过（APPROVED）且在当前时间窗口内才可使用，用过的方案只能停用不能删除，
 * 每次使用都写一条 edu_promotion_apply，订单详情与报表按这条记录追溯优惠来源。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PromotionService {

    /** 满减 */
    public static final String TYPE_FULL_CUT = "FULL_CUT";
    /** 满折 */
    public static final String TYPE_FULL_DISCOUNT = "FULL_DISCOUNT";
    /** 满赠 */
    public static final String TYPE_GIFT = "GIFT";
    /** 限时 */
    public static final String TYPE_LIMITED = "LIMITED";

    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_APPROVED = "APPROVED";
    public static final String STATUS_REJECTED = "REJECTED";
    public static final String STATUS_EXPIRED = "EXPIRED";

    private static final Set<String> TYPES = Set.of(TYPE_FULL_CUT, TYPE_FULL_DISCOUNT,
            TYPE_GIFT, TYPE_LIMITED);

    private static final Map<String, String> TYPE_LABELS = Map.of(
            TYPE_FULL_CUT, "满减",
            TYPE_FULL_DISCOUNT, "满折",
            TYPE_GIFT, "满赠",
            TYPE_LIMITED, "限时");

    public static final Map<String, String> STATUS_LABELS = Map.of(
            "DRAFT", "草稿",
            STATUS_PENDING, "待审批",
            STATUS_APPROVED, "已通过",
            STATUS_REJECTED, "已驳回",
            STATUS_EXPIRED, "已停用");

    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final EduPromotionMapper promotionMapper;
    private final EduPromotionApplyMapper applyMapper;
    private final SysUserMapper userMapper;

    /** 方案表单：时间传字符串，兼容 yyyy-MM-dd 与 yyyy-MM-dd HH:mm(:ss) / ISO 带 T */
    public record PromotionCommand(String name, String type, BigDecimal thresholdAmount,
                                   BigDecimal discountAmount, BigDecimal discountRate,
                                   String giftDesc, String startAt, String endAt) {
    }

    /** 订单上实际用掉的一次优惠 */
    public record Applied(Long promotionId, String promotionName, String type,
                          BigDecimal discountAmount, String giftDesc) {
    }

    // ---------------- 列表 ----------------

    /**
     * 方案列表：支持状态与关键字筛选，状态按时间窗口实时折算（APPROVED 但已过期显示为已停用）
     */
    public Map<String, Object> list(Long orgId, String status, String keyword) {
        List<EduPromotion> all = promotionMapper.selectList(new LambdaQueryWrapper<EduPromotion>()
                .eq(EduPromotion::getOrgId, orgId)
                .orderByDesc(EduPromotion::getId));
        Map<Long, Long> usedCount = new LinkedHashMap<>();
        Map<Long, BigDecimal> usedAmount = new LinkedHashMap<>();
        if (!all.isEmpty()) {
            for (EduPromotionApply apply : applyMapper.selectList(new LambdaQueryWrapper<EduPromotionApply>()
                    .eq(EduPromotionApply::getOrgId, orgId)
                    .in(EduPromotionApply::getPromotionId, all.stream().map(EduPromotion::getId).toList()))) {
                usedCount.merge(apply.getPromotionId(), 1L, Long::sum);
                usedAmount.merge(apply.getPromotionId(), nz(apply.getDiscountAmount()), BigDecimal::add);
            }
        }
        Map<Long, String> users = new LinkedHashMap<>();
        Set<Long> userIds = new HashSet<>();
        all.forEach(p -> {
            if (p.getCreatedBy() != null) {
                userIds.add(p.getCreatedBy());
            }
            if (p.getApproverId() != null) {
                userIds.add(p.getApproverId());
            }
        });
        if (!userIds.isEmpty()) {
            userMapper.selectList(new LambdaQueryWrapper<SysUser>().in(SysUser::getId, userIds))
                    .forEach(u -> users.put(u.getId(), u.getName()));
        }

        LocalDateTime now = LocalDateTime.now();
        String kw = keyword == null || keyword.isBlank() ? null : keyword.trim().toLowerCase();
        String wanted = status == null || status.isBlank() || "ALL".equals(status) ? null : status;
        BigDecimal totalDiscount = BigDecimal.ZERO;
        long pending = 0;
        long approved = 0;
        long usedPromotions = 0;
        List<Map<String, Object>> items = new ArrayList<>();
        for (EduPromotion p : all) {
            String viewStatus = viewStatus(p, now);
            if (wanted != null && !wanted.equals(viewStatus)) {
                continue;
            }
            if (kw != null && (p.getName() == null || !p.getName().toLowerCase().contains(kw))) {
                continue;
            }
            long used = usedCount.getOrDefault(p.getId(), 0L);
            BigDecimal usedSum = usedAmount.getOrDefault(p.getId(), BigDecimal.ZERO);
            if (STATUS_PENDING.equals(viewStatus)) {
                pending++;
            }
            if (STATUS_APPROVED.equals(viewStatus)) {
                approved++;
            }
            if (used > 0) {
                usedPromotions++;
                totalDiscount = totalDiscount.add(usedSum);
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", p.getId());
            item.put("name", p.getName());
            item.put("type", p.getType());
            item.put("typeLabel", TYPE_LABELS.getOrDefault(p.getType(), p.getType()));
            item.put("thresholdAmount", nz(p.getThresholdAmount()));
            item.put("discountAmount", nz(p.getDiscountAmount()));
            item.put("discountRate", p.getDiscountRate());
            item.put("giftDesc", p.getGiftDesc());
            item.put("startAt", p.getStartAt());
            item.put("endAt", p.getEndAt());
            item.put("status", viewStatus);
            item.put("statusLabel", STATUS_LABELS.getOrDefault(viewStatus, viewStatus));
            item.put("ruleText", ruleText(p));
            item.put("usedCount", used);
            item.put("usedAmount", money(usedSum));
            item.put("approverName", p.getApproverId() == null ? "" : users.getOrDefault(p.getApproverId(), ""));
            item.put("approvedAt", p.getApprovedAt());
            item.put("createdByName", p.getCreatedBy() == null ? "" : users.getOrDefault(p.getCreatedBy(), ""));
            item.put("createdAt", p.getCreatedAt());
            items.add(item);
        }
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("count", items.size());
        summary.put("pending", pending);
        summary.put("approved", approved);
        summary.put("usedPromotions", usedPromotions);
        summary.put("totalDiscount", money(totalDiscount));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("summary", summary);
        result.put("items", items);
        return result;
    }

    public Map<String, Object> detail(Long orgId, Long id) {
        EduPromotion promotion = requirePromotion(orgId, id);
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", promotion.getId());
        view.put("name", promotion.getName());
        view.put("type", promotion.getType());
        view.put("typeLabel", TYPE_LABELS.getOrDefault(promotion.getType(), promotion.getType()));
        view.put("thresholdAmount", nz(promotion.getThresholdAmount()));
        view.put("discountAmount", nz(promotion.getDiscountAmount()));
        view.put("discountRate", promotion.getDiscountRate());
        view.put("giftDesc", promotion.getGiftDesc());
        view.put("startAt", promotion.getStartAt());
        view.put("endAt", promotion.getEndAt());
        view.put("status", viewStatus(promotion, LocalDateTime.now()));
        view.put("ruleText", ruleText(promotion));
        return view;
    }

    // ---------------- 企微 AI 知识源 ----------------

    /** AI 引用优惠块：条数与长度限额，只保留家长能看懂的字段 */
    private static final int AI_BLOCK_MAX_ITEMS = 5;
    private static final int AI_BLOCK_MAX_CHARS = 700;

    /**
     * 企微 AI 自动回复可引用的优惠方案块：只取本机构审批通过且在有效期内的方案。
     * <p>
     * 输出名称、适用课程、优惠内容与有效期；审批人、使用次数、创建人等内部字段不下发模型。
     */
    public String aiReplyBlock(Long orgId) {
        List<EduPromotion> promotions = aiReplyPromotions(orgId);
        if (promotions.isEmpty()) {
            return "";
        }
        String header = "【当前优惠方案】\n";
        StringBuilder sb = new StringBuilder(header);
        for (EduPromotion promotion : promotions) {
            String name = promotion.getName() == null ? "" : promotion.getName().trim();
            if (name.isEmpty()) {
                continue;
            }
            String line = "- " + name + "｜适用课程：全部课程｜优惠内容：" + ruleText(promotion)
                    + "｜有效期：" + aiPeriodText(promotion) + "\n";
            if (sb.length() + line.length() > AI_BLOCK_MAX_CHARS) {
                break;
            }
            sb.append(line);
        }
        return sb.length() > header.length() ? sb.toString() : "";
    }

    /** 当前机构可用于 AI 引用的优惠方案条数（审批通过且在有效期内），给配置页展示 */
    public long aiReplyCount(Long orgId) {
        return candidates(orgId, LocalDate.now(), true).size();
    }

    private List<EduPromotion> aiReplyPromotions(Long orgId) {
        return candidates(orgId, LocalDate.now(), true).stream()
                .sorted(Comparator.comparing((EduPromotion p) -> p.getEndAt() == null
                        ? LocalDateTime.MAX : p.getEndAt())
                        .thenComparing(EduPromotion::getId))
                .limit(AI_BLOCK_MAX_ITEMS)
                .toList();
    }

    /** 有效期文案：家长能直接读懂，长期有效时不编造日期 */
    private String aiPeriodText(EduPromotion promotion) {
        LocalDateTime start = promotion.getStartAt();
        LocalDateTime end = promotion.getEndAt();
        if (start == null && end == null) {
            return "长期有效";
        }
        if (start == null) {
            return "至 " + end.toLocalDate();
        }
        if (end == null) {
            return start.toLocalDate() + " 起";
        }
        return start.toLocalDate() + " 至 " + end.toLocalDate();
    }

    // ---------------- 维护 ----------------

    /**
     * 新建方案：一律落为待审批，审批通过后才可用于订单
     */
    @Transactional
    public Map<String, Object> create(Long orgId, Long userId, PromotionCommand command) {
        String name = command == null || command.name() == null ? "" : command.name().trim();
        if (!name.isEmpty()) {
            // 同名方案不允许同时存在两条待审批 / 已通过记录，配合唯一索引兜住并发重复提交
            long sameName = promotionMapper.selectCount(new LambdaQueryWrapper<EduPromotion>()
                    .eq(EduPromotion::getOrgId, orgId)
                    .eq(EduPromotion::getName, name)
                    .in(EduPromotion::getStatus, List.of(STATUS_PENDING, STATUS_APPROVED)));
            if (sameName > 0) {
                throw new BizException("已有同名优惠方案，请换个名称或直接编辑原方案");
            }
        }
        EduPromotion promotion = new EduPromotion();
        promotion.setOrgId(orgId);
        promotion.setStatus(STATUS_PENDING);
        promotion.setCreatedBy(userId);
        promotion.setCreatedAt(LocalDateTime.now());
        fill(promotion, command);
        promotionMapper.insert(promotion);
        return detail(orgId, promotion.getId());
    }

    /**
     * 编辑方案：已审批通过的方案不允许改优惠口径（避免历史订单的优惠对不上账），
     * 改完回到待审批，需要重新审批
     */
    @Transactional
    public Map<String, Object> update(Long orgId, Long id, PromotionCommand command) {
        EduPromotion promotion = requirePromotion(orgId, id);
        String current = viewStatus(promotion, LocalDateTime.now());
        if (STATUS_EXPIRED.equals(current)) {
            throw new BizException("方案已停用或已过期，不能再修改");
        }
        if (STATUS_APPROVED.equals(current)) {
            throw new BizException("方案已审批通过，如需调整优惠口径请新建方案或先停用");
        }
        long used = applyCount(orgId, id);
        if (used > 0) {
            throw new BizException("方案已被 " + used + " 张订单使用，不能再修改，请新建方案");
        }
        fill(promotion, command);
        // 驳回后修改等同于重新提交，回到待审批，原审批人与审批时间一并清空
        promotionMapper.update(null, new LambdaUpdateWrapper<EduPromotion>()
                .eq(EduPromotion::getId, promotion.getId())
                .set(EduPromotion::getName, promotion.getName())
                .set(EduPromotion::getType, promotion.getType())
                .set(EduPromotion::getThresholdAmount, promotion.getThresholdAmount())
                .set(EduPromotion::getDiscountAmount, promotion.getDiscountAmount())
                .set(EduPromotion::getDiscountRate, promotion.getDiscountRate())
                .set(EduPromotion::getGiftDesc, promotion.getGiftDesc())
                .set(EduPromotion::getStartAt, promotion.getStartAt())
                .set(EduPromotion::getEndAt, promotion.getEndAt())
                .set(EduPromotion::getStatus, STATUS_PENDING)
                .set(EduPromotion::getApproverId, null)
                .set(EduPromotion::getApprovedAt, null));
        return detail(orgId, id);
    }

    /**
     * 审批：只有待审批的方案可以被审批，审批人 / 审批时间留痕（操作审计另有一条接口流水）
     */
    @Transactional
    public Map<String, Object> review(Long orgId, Long id, String status, Long approverId) {
        EduPromotion promotion = requirePromotion(orgId, id);
        if (!STATUS_PENDING.equals(promotion.getStatus())) {
            throw new BizException("只有待审批的方案可以审批，当前状态："
                    + STATUS_LABELS.getOrDefault(promotion.getStatus(), promotion.getStatus()));
        }
        if (!STATUS_APPROVED.equals(status) && !STATUS_REJECTED.equals(status)) {
            throw new BizException("审批结果不合法");
        }
        promotion.setStatus(status);
        promotion.setApproverId(approverId);
        promotion.setApprovedAt(LocalDateTime.now());
        promotionMapper.updateById(promotion);
        return detail(orgId, id);
    }

    /**
     * 停用：用过的方案不能删除，只能停用；停用后立即不能再用于新订单
     */
    @Transactional
    public Map<String, Object> stop(Long orgId, Long id) {
        EduPromotion promotion = requirePromotion(orgId, id);
        if (STATUS_EXPIRED.equals(promotion.getStatus())) {
            throw new BizException("该方案已停用");
        }
        promotion.setStatus(STATUS_EXPIRED);
        promotionMapper.updateById(promotion);
        return detail(orgId, id);
    }

    /**
     * 删除：仅未被任何订单使用过的方案可以删除，用过的只能停用
     */
    @Transactional
    public void remove(Long orgId, Long id) {
        requirePromotion(orgId, id);
        long used = applyCount(orgId, id);
        if (used > 0) {
            throw new BizException("方案已被 " + used + " 张订单使用，不能删除，只能停用");
        }
        promotionMapper.deleteById(id);
    }

    // ---------------- 试算与应用 ----------------

    /**
     * 下单页试算：返回当前金额可用的优惠列表，以及最优优惠与对应应付金额
     */
    public Map<String, Object> preview(Long orgId, Long studentId, BigDecimal amount, LocalDate date) {
        return preview(orgId, studentId, amount, date, false);
    }

    /**
     * 公网商城试算：测试 / 联调用的历史方案不参与展示与自动选优，
     * 避免家长端被「满 1 减 0.1」这类测试券悄悄减掉应收。
     */
    public Map<String, Object> publicPreview(Long orgId, Long studentId, BigDecimal amount, LocalDate date) {
        return preview(orgId, studentId, amount, date, true);
    }

    private Map<String, Object> preview(Long orgId, Long studentId, BigDecimal amount, LocalDate date,
                                        boolean publicOnly) {
        BigDecimal gross = nz(amount).max(BigDecimal.ZERO);
        LocalDate day = date == null ? LocalDate.now() : date;
        List<Map<String, Object>> items = new ArrayList<>();
        for (EduPromotion promotion : candidates(orgId, day, publicOnly)) {
            BigDecimal discount = calc(gross, promotion);
            if (discount == null) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", promotion.getId());
            item.put("name", promotion.getName());
            item.put("type", promotion.getType());
            item.put("typeLabel", TYPE_LABELS.getOrDefault(promotion.getType(), promotion.getType()));
            item.put("giftDesc", promotion.getGiftDesc());
            item.put("ruleText", ruleText(promotion));
            item.put("discount", money(discount));
            item.put("payable", money(gross.subtract(discount)));
            items.add(item);
        }
        // 优惠金额高的排前面，满赠（0 元）排后面；第一项即最优方案
        items.sort(Comparator.comparing((Map<String, Object> item) -> (BigDecimal) item.get("discount"))
                .reversed());
        BigDecimal bestDiscount = items.isEmpty() ? BigDecimal.ZERO
                : (BigDecimal) items.get(0).get("discount");
        Long bestId = items.isEmpty() ? null : (Long) items.get(0).get("id");
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("orgId", orgId);
        result.put("studentId", studentId);
        result.put("amount", money(gross));
        result.put("date", day.toString());
        result.put("items", items);
        result.put("bestPromotionId", bestId);
        result.put("bestDiscount", money(bestDiscount));
        result.put("payable", money(gross.subtract(bestDiscount)));
        return result;
    }

    /**
     * 下单 / 收款时校验并计算所选优惠：必须审批通过、在时间窗口内、金额达到门槛
     */
    public Applied resolve(Long orgId, Long promotionId, BigDecimal amount, LocalDate date, Long studentId) {
        return resolve(orgId, promotionId, amount, date, studentId, false);
    }

    /** 公网商城校验：测试方案一律不可用，即使有人手工传了 promotionId */
    public Applied publicResolve(Long orgId, Long promotionId, BigDecimal amount, LocalDate date, Long studentId) {
        return resolve(orgId, promotionId, amount, date, studentId, true);
    }

    private Applied resolve(Long orgId, Long promotionId, BigDecimal amount, LocalDate date, Long studentId,
                            boolean publicOnly) {
        if (promotionId == null) {
            return null;
        }
        EduPromotion promotion = requirePromotion(orgId, promotionId);
        if (publicOnly && isInternalTest(promotion)) {
            throw new BizException("该优惠方案仅供内部测试，不能在公网商城使用");
        }
        String status = viewStatus(promotion, LocalDateTime.now());
        if (!STATUS_APPROVED.equals(status)) {
            throw new BizException("优惠方案「" + promotion.getName() + "」"
                    + STATUS_LABELS.getOrDefault(status, status) + "，不能使用");
        }
        if (date != null && !inWindow(promotion, date)) {
            throw new BizException("优惠方案「" + promotion.getName() + "」不在有效期内");
        }
        BigDecimal discount = calc(nz(amount), promotion);
        if (discount == null) {
            throw new BizException("当前金额不满足优惠方案「" + promotion.getName() + "」的使用条件（"
                    + ruleText(promotion) + "）");
        }
        log.info("优惠方案命中：org={} order-student={} promotion={} amount={} discount={}",
                orgId, studentId, promotion.getId(), amount, discount);
        return new Applied(promotion.getId(), promotion.getName(), promotion.getType(),
                money(discount), promotion.getGiftDesc());
    }

    /**
     * 记录订单优惠使用明细：一张订单只允许一条，重复使用直接被唯一索引挡掉
     */
    @Transactional
    public void recordApply(EduOrder order, Applied applied) {
        if (order == null || applied == null) {
            return;
        }
        EduPromotionApply apply = new EduPromotionApply();
        apply.setOrgId(order.getOrgId());
        apply.setOrderId(order.getId());
        apply.setPromotionId(applied.promotionId());
        apply.setPromotionName(applied.promotionName());
        apply.setDiscountAmount(nz(applied.discountAmount()));
        apply.setGiftDesc(applied.giftDesc());
        apply.setCreatedAt(LocalDateTime.now());
        applyMapper.insert(apply);
    }

    /**
     * 整单退费后回滚优惠使用记录：使用次数 / 金额由明细实时汇总，删除后统计自然回到退费前
     */
    @Transactional
    public int revokeApply(Long orgId, Long orderId) {
        if (orgId == null || orderId == null) {
            return 0;
        }
        return applyMapper.delete(new LambdaQueryWrapper<EduPromotionApply>()
                .eq(EduPromotionApply::getOrgId, orgId)
                .eq(EduPromotionApply::getOrderId, orderId));
    }

    /**
     * 订单优惠明细：订单详情展示「用了哪条优惠」
     */
    public Map<String, Object> applies(Long orgId, Long orderId) {
        List<EduPromotionApply> records = applyMapper.selectList(new LambdaQueryWrapper<EduPromotionApply>()
                .eq(EduPromotionApply::getOrgId, orgId)
                .eq(EduPromotionApply::getOrderId, orderId)
                .orderByDesc(EduPromotionApply::getId));
        if (records.isEmpty()) {
            return new LinkedHashMap<>();
        }
        EduPromotionApply apply = records.get(0);
        EduPromotion promotion = promotionMapper.selectById(apply.getPromotionId());
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", apply.getId());
        view.put("orderId", apply.getOrderId());
        view.put("promotionId", apply.getPromotionId());
        view.put("promotionName", apply.getPromotionName());
        view.put("type", promotion == null ? null : promotion.getType());
        view.put("typeLabel", promotion == null ? "" : TYPE_LABELS.getOrDefault(promotion.getType(), promotion.getType()));
        view.put("ruleText", promotion == null ? "" : ruleText(promotion));
        view.put("discountAmount", nz(apply.getDiscountAmount()));
        view.put("giftDesc", apply.getGiftDesc());
        view.put("createdAt", apply.getCreatedAt());
        return view;
    }

    /**
     * 订单是否已经用过优惠方案：用过的订单不允许再手工改优惠金额，避免追溯口径对不上
     */
    public boolean hasApply(Long orgId, Long orderId) {
        if (orderId == null) {
            return false;
        }
        return applyMapper.selectCount(new LambdaQueryWrapper<EduPromotionApply>()
                .eq(EduPromotionApply::getOrgId, orgId)
                .eq(EduPromotionApply::getOrderId, orderId)) > 0;
    }

    /**
     * 批量取订单优惠明细：收费单列表一次查完，避免逐单查询
     */
    public Map<Long, EduPromotionApply> appliesByOrder(Long orgId, List<Long> orderIds) {
        if (orderIds == null || orderIds.isEmpty()) {
            return Map.of();
        }
        return applyMapper.selectList(new LambdaQueryWrapper<EduPromotionApply>()
                        .eq(EduPromotionApply::getOrgId, orgId)
                        .in(EduPromotionApply::getOrderId, orderIds))
                .stream()
                .collect(Collectors.toMap(EduPromotionApply::getOrderId, Function.identity(), (a, b) -> a));
    }

    // ---------------- 计算规则 ----------------

    /**
     * 四类优惠的计算规则，返回 null 表示不满足使用条件（金额未达门槛等）
     * <ul>
     *   <li>满减：原价 ≥ 门槛 → 直减 discount_amount，不超过原价</li>
     *   <li>满折：原价 ≥ 门槛 → 原价 × (100 - 折扣率) / 100，如 85 表示 8.5 折</li>
     *   <li>满赠：原价 ≥ 门槛 → 不减钱，记录赠品（gift_desc）</li>
     *   <li>限时：时间窗口内有效，直减 discount_amount（无门槛）</li>
     * </ul>
     */
    public BigDecimal calc(BigDecimal amount, EduPromotion promotion) {
        BigDecimal gross = nz(amount);
        BigDecimal threshold = nz(promotion.getThresholdAmount());
        String type = promotion.getType() == null ? "" : promotion.getType();
        switch (type) {
            case TYPE_FULL_CUT, TYPE_LIMITED -> {
                if (gross.compareTo(threshold) < 0) {
                    return null;
                }
                BigDecimal discount = nz(promotion.getDiscountAmount());
                if (discount.compareTo(BigDecimal.ZERO) <= 0) {
                    return null;
                }
                return money(discount.min(gross));
            }
            case TYPE_FULL_DISCOUNT -> {
                if (gross.compareTo(threshold) < 0) {
                    return null;
                }
                BigDecimal rate = promotion.getDiscountRate();
                if (rate == null || rate.compareTo(BigDecimal.ZERO) <= 0
                        || rate.compareTo(BigDecimal.valueOf(100)) >= 0) {
                    return null;
                }
                BigDecimal discount = gross.multiply(BigDecimal.valueOf(100).subtract(rate))
                        .divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
                return discount.compareTo(BigDecimal.ZERO) <= 0 ? null : discount.min(gross);
            }
            case TYPE_GIFT -> {
                if (gross.compareTo(threshold) < 0) {
                    return null;
                }
                return BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
            }
            default -> {
                return null;
            }
        }
    }

    /**
     * 可用方案：审批通过 + 该日期落在时间窗口内
     */
    private List<EduPromotion> candidates(Long orgId, LocalDate day, boolean publicOnly) {
        return promotionMapper.selectList(new LambdaQueryWrapper<EduPromotion>()
                        .eq(EduPromotion::getOrgId, orgId)
                        .eq(EduPromotion::getStatus, STATUS_APPROVED))
                .stream()
                .filter(p -> inWindow(p, day))
                .filter(p -> !publicOnly || !isInternalTest(p))
                .toList();
    }

    /** 测试 / 联调方案名称标记：公网商城不展示、不自动套用 */
    private static final List<String> INTERNAL_NAME_MARKERS = List.of("【测试】", "【闭环】", "【线上回归】");

    static boolean isInternalTest(EduPromotion promotion) {
        String name = promotion == null || promotion.getName() == null ? "" : promotion.getName().trim();
        if (name.isEmpty()) {
            return false;
        }
        String lower = name.toLowerCase();
        if (lower.startsWith("test-") || lower.startsWith("test_") || lower.startsWith("测试-")) {
            return true;
        }
        return INTERNAL_NAME_MARKERS.stream().anyMatch(name::contains);
    }

    private boolean inWindow(EduPromotion promotion, LocalDate day) {
        LocalDateTime dayStart = day.atStartOfDay();
        LocalDateTime dayEnd = day.atTime(23, 59, 59);
        if (promotion.getStartAt() != null && promotion.getStartAt().isAfter(dayEnd)) {
            return false;
        }
        return promotion.getEndAt() == null || !promotion.getEndAt().isBefore(dayStart);
    }

    /**
     * 展示状态：审批通过但已过时间窗口的方案自动算已停用，不用定时任务扫表
     */
    private String viewStatus(EduPromotion promotion, LocalDateTime now) {
        String status = promotion.getStatus() == null ? STATUS_PENDING : promotion.getStatus();
        if (STATUS_APPROVED.equals(status) && promotion.getEndAt() != null
                && promotion.getEndAt().isBefore(now)) {
            return STATUS_EXPIRED;
        }
        return status;
    }

    private String ruleText(EduPromotion promotion) {
        String type = promotion.getType() == null ? "" : promotion.getType();
        String threshold = nz(promotion.getThresholdAmount()).stripTrailingZeros().toPlainString();
        BigDecimal thresholdAmount = nz(promotion.getThresholdAmount());
        String prefix = thresholdAmount.compareTo(BigDecimal.ZERO) > 0 ? "满 " + threshold + " 元" : "";
        String body = switch (type) {
            case TYPE_FULL_CUT -> "减 " + nz(promotion.getDiscountAmount()).stripTrailingZeros().toPlainString() + " 元";
            case TYPE_FULL_DISCOUNT -> promotion.getDiscountRate() == null ? "折扣未设置"
                    : "打 " + promotion.getDiscountRate().divide(BigDecimal.TEN)
                    .stripTrailingZeros().toPlainString() + " 折";
            case TYPE_GIFT -> "赠 " + (promotion.getGiftDesc() == null ? "礼品" : promotion.getGiftDesc());
            case TYPE_LIMITED -> "限时立减 " + nz(promotion.getDiscountAmount()).stripTrailingZeros().toPlainString() + " 元";
            default -> "";
        };
        return prefix + body;
    }

    // ---------------- 校验与工具 ----------------

    private void fill(EduPromotion promotion, PromotionCommand command) {
        if (command == null) {
            throw new BizException("请填写优惠方案");
        }
        String name = command.name() == null ? "" : command.name().trim();
        if (name.isEmpty()) {
            throw new BizException("请填写方案名称");
        }
        if (name.length() > 64) {
            throw new BizException("方案名称不能超过 64 个字");
        }
        String type = command.type() == null ? "" : command.type().trim().toUpperCase();
        if (!TYPES.contains(type)) {
            throw new BizException("优惠类型不合法");
        }
        BigDecimal threshold = nz(command.thresholdAmount()).max(BigDecimal.ZERO);
        BigDecimal discountAmount = nz(command.discountAmount()).max(BigDecimal.ZERO);
        BigDecimal rate = command.discountRate();
        LocalDateTime start = parseTime(command.startAt(), false);
        LocalDateTime end = parseTime(command.endAt(), true);
        if (start != null && end != null && !end.isAfter(start)) {
            throw new BizException("结束时间必须晚于开始时间");
        }
        switch (type) {
            case TYPE_FULL_CUT -> {
                if (threshold.compareTo(BigDecimal.ZERO) <= 0) {
                    throw new BizException("满减方案请填写满多少元");
                }
                if (discountAmount.compareTo(BigDecimal.ZERO) <= 0) {
                    throw new BizException("满减方案请填写减多少元");
                }
            }
            case TYPE_FULL_DISCOUNT -> {
                if (rate == null || rate.compareTo(BigDecimal.ZERO) <= 0
                        || rate.compareTo(BigDecimal.valueOf(100)) >= 0) {
                    throw new BizException("满折方案请填写折扣率，如 85 表示 8.5 折");
                }
            }
            case TYPE_LIMITED -> {
                if (discountAmount.compareTo(BigDecimal.ZERO) <= 0) {
                    throw new BizException("限时方案请填写立减金额");
                }
                if (start == null || end == null) {
                    throw new BizException("限时方案必须填写开始与结束时间");
                }
            }
            default -> {
                if (command.giftDesc() == null || command.giftDesc().isBlank()) {
                    throw new BizException("满赠方案请填写赠品内容");
                }
            }
        }
        promotion.setName(name);
        promotion.setType(type);
        promotion.setThresholdAmount(threshold);
        promotion.setDiscountAmount(discountAmount);
        promotion.setDiscountRate(type.equals(TYPE_FULL_DISCOUNT) ? rate : null);
        promotion.setGiftDesc(command.giftDesc() == null || command.giftDesc().isBlank()
                ? null : command.giftDesc().trim());
        promotion.setStartAt(start);
        promotion.setEndAt(end);
    }

    /**
     * 时间解析：日期（yyyy-MM-dd）按天补全，开始取 00:00:00，结束取 23:59:59
     */
    private LocalDateTime parseTime(String raw, boolean endOfDay) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String text = raw.trim().replace('T', ' ');
        try {
            if (text.length() <= 10) {
                return LocalDate.parse(text).atTime(endOfDay ? 23 : 0, endOfDay ? 59 : 0, endOfDay ? 59 : 0);
            }
            if (text.length() == 16) {
                text = text + ":00";
            }
            return LocalDateTime.parse(text, DATE_TIME);
        } catch (Exception e) {
            throw new BizException("时间格式不正确，请用 yyyy-MM-dd 或 yyyy-MM-dd HH:mm");
        }
    }

    private long applyCount(Long orgId, Long promotionId) {
        return applyMapper.selectCount(new LambdaQueryWrapper<EduPromotionApply>()
                .eq(EduPromotionApply::getOrgId, orgId)
                .eq(EduPromotionApply::getPromotionId, promotionId));
    }

    private EduPromotion requirePromotion(Long orgId, Long id) {
        EduPromotion promotion = id == null ? null : promotionMapper.selectById(id);
        if (promotion == null || !Objects.equals(promotion.getOrgId(), orgId)) {
            throw new BizException("优惠方案不存在");
        }
        return promotion;
    }

    private static BigDecimal nz(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    private static BigDecimal money(BigDecimal value) {
        return nz(value).setScale(2, RoundingMode.HALF_UP);
    }
}
