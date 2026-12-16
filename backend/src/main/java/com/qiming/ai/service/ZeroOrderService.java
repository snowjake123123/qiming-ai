package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.entity.Course;
import com.qiming.ai.entity.EduGiftLedger;
import com.qiming.ai.entity.EduOrder;
import com.qiming.ai.entity.HourPackage;
import com.qiming.ai.entity.Student;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.mapper.CourseMapper;
import com.qiming.ai.mapper.EduGiftLedgerMapper;
import com.qiming.ai.mapper.EduOrderMapper;
import com.qiming.ai.mapper.HourPackageMapper;
import com.qiming.ai.mapper.StudentMapper;
import com.qiming.ai.mapper.SysUserMapper;
import com.qiming.ai.common.UserContext;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 0 元单三分类：
 * GIFT 赠课（审批通过后发课时，应收 / 欠费 0，进赠送台账并按标准价记成本）；
 * PENDING_PRICING 待补录（课时冻结、不计应收，补录后转 UNPAID）；
 * WAIVER 减免（保留原价与减免额，课时正常发放）。
 *
 * 任何路径都不允许「金额 0 直接 PAID」，已定价订单改回 0 元只能走赠课审批。
 */
@Service
@RequiredArgsConstructor
public class ZeroOrderService {

    public static final String STATUS_PENDING_GIFT = "PENDING_GIFT";
    public static final String TODO_TYPE = "ORDER_GIFT_APPROVAL";

    private final EduOrderMapper orderMapper;
    private final StudentMapper studentMapper;
    private final CourseMapper courseMapper;
    private final HourPackageMapper packageMapper;
    private final EduGiftLedgerMapper giftLedgerMapper;
    private final SysUserMapper userMapper;
    private final EnrollmentService enrollmentService;
    private final TodoService todoService;
    private final MessageService messageService;

    /**
     * 申请转为赠课：只允许未定价、未收款、未发课时的 0 元单发起，进入审批队列
     */
    @Transactional
    public Map<String, Object> applyGift(Long orderId, BigDecimal standardUnitPrice, String remark) {
        EduOrder order = requireOrder(orderId);
        if (STATUS_PENDING_GIFT.equals(order.getStatus()) && "GIFT".equals(order.getPricingMode())) {
            // 二次提交带价不能静默早退：标准价更高时更新，保证审批看到的成本口径是最新值
            BigDecimal price = standardUnitPrice == null ? null : standardUnitPrice.setScale(2, RoundingMode.HALF_UP);
            if (price != null && price.compareTo(BigDecimal.ZERO) > 0
                    && price.compareTo(nz(order.getStandardUnitPrice())) > 0) {
                order.setStandardUnitPrice(price);
                order.setPricingNote(appendNote(order.getPricingNote(),
                        "标准课时单价更新为 " + price.toPlainString(), "重新提交赠课申请"));
                orderMapper.updateById(order);
                ensureGiftTodo(order);
                return result(order);
            }
            ensureGiftTodo(order);
            return result(order);
        }
        boolean giftDirty = "GIFT".equals(order.getPricingMode());
        if (giftDirty) {
            // 历史脏数据修复只覆盖「还没定价 / 还没收款、课时也没发过」的单；
            // 已 PAID、已发课时、已写台账的单不能被打回待审批
            if (!List.of("PENDING_PRICING", "UNPAID").contains(order.getStatus())) {
                throw new BizException("该订单当前状态为 " + order.getStatus()
                        + "，不能转为赠课待审批；如确需赠送请改走课时调整或减免流程");
            }
            if (hasGrantedPackage(order.getId())) {
                throw new BizException("课时已发放，不能改为赠课，请用课时调整");
            }
            if (nz(order.getPaid()).compareTo(BigDecimal.ZERO) > 0) {
                throw new BizException("该订单已有实收，不能直接改为赠课，请先走退费流程");
            }
        } else {
            if (nz(order.getPaid()).compareTo(BigDecimal.ZERO) > 0 || nz(order.getAmount()).compareTo(BigDecimal.ZERO) > 0) {
                throw new BizException("已定价或已收款的订单不能直接改为赠课，请先走退费 / 变更流程");
            }
            if (hasGrantedPackage(order.getId())) {
                throw new BizException("课时已发放，不能改为赠课，请用课时调整");
            }
        }
        BigDecimal price = resolveStandardPrice(order, standardUnitPrice);
        if (price.compareTo(BigDecimal.ZERO) <= 0) {
            // 取不到课程标准价时必须人工填写，否则台账成本会是 0
            throw new BizException(400, "请填写标准课时单价（课程标准价未配置时必填），赠课成本不能为 0");
        }
        order.setPricingMode("GIFT");
        order.setStatus(STATUS_PENDING_GIFT);
        order.setStandardUnitPrice(price);
        order.setAmount(BigDecimal.ZERO);
        order.setDiscount(BigDecimal.ZERO);
        order.setPricingNote(appendNote(order.getPricingNote(), remark, "申请变更为赠课，待审批"));
        orderMapper.updateById(order);
        freezePendingPackage(order);
        ensureGiftTodo(order);
        return result(order);
    }

    /**
     * 赠课审批待办：PC 开单、转赠课与商城 0 元单共用，同一订单只保留一条
     */
    public void ensureGiftTodo(EduOrder order) {
        if (order == null) {
            return;
        }
        Long bossId = bossId();
        todoService.createIfAbsent(order.getOrgId(), order.getCampusId(), TODO_TYPE,
                "赠课待审批：" + order.getOrderNo(),
                "订单 " + order.getOrderNo() + " 申请变更为赠课，审批通过后发放 "
                        + nz(order.getLessons()) + " 课时并按标准价记成本。",
                "ORDER", order.getId(), bossId, LocalDateTime.now().plusDays(2));
    }

    /**
     * 赠课审批：通过后发课时、写赠送台账；驳回则关闭订单
     */
    @Transactional
    public Map<String, Object> reviewGift(Long orderId, boolean approved, String remark) {
        EduOrder order = requireOrder(orderId);
        if (!STATUS_PENDING_GIFT.equals(order.getStatus())) {
            throw new BizException("该订单不在赠课待审批状态");
        }
        if (!approved) {
            // 驳回不是「通过」，不再写 giftApprovedBy/At，只把操作人与时间写进定价说明留痕
            order.setStatus("CANCELLED");
            order.setPricingNote(appendNote(order.getPricingNote(),
                    (remark == null || remark.isBlank() ? "不符合赠课条件" : remark)
                            + "（驳回人 " + UserContext.userId() + "，"
                            + LocalDateTime.now().withNano(0) + "）", "赠课审批驳回"));
            orderMapper.updateById(order);
            closeGiftTodo(order);
            return result(order);
        }
        int lessons = nz(order.getLessons());
        BigDecimal price = order.getStandardUnitPrice() == null
                ? resolveStandardPrice(order, null) : order.getStandardUnitPrice();
        if (price.compareTo(BigDecimal.ZERO) <= 0) {
            // 审批通过前必须有标准价，否则台账成本为 0，成本口径失真
            throw new BizException(400, "赠课标准课时单价缺失，请先填写标准价再审批通过");
        }
        BigDecimal cost = price.multiply(BigDecimal.valueOf(lessons)).setScale(2, RoundingMode.HALF_UP);
        Student student = order.getStudentId() == null ? null : studentMapper.selectById(order.getStudentId());
        // 条件更新：并发重复审批只有一次能生效，避免二次发放课时
        int updated = orderMapper.update(null, new LambdaUpdateWrapper<EduOrder>()
                .eq(EduOrder::getId, order.getId())
                .eq(EduOrder::getOrgId, order.getOrgId())
                .eq(EduOrder::getStatus, STATUS_PENDING_GIFT)
                .set(EduOrder::getStatus, "PAID")
                .set(EduOrder::getAmount, BigDecimal.ZERO)
                .set(EduOrder::getDiscount, BigDecimal.ZERO)
                .set(EduOrder::getPaid, BigDecimal.ZERO)
                .set(EduOrder::getGiftCost, cost)
                .set(EduOrder::getStandardUnitPrice, price)
                .set(EduOrder::getGiftApprovedBy, UserContext.userId())
                .set(EduOrder::getGiftApprovedAt, LocalDateTime.now())
                .set(EduOrder::getPricingNote, appendNote(order.getPricingNote(), remark, "赠课审批通过")));
        if (updated == 0) {
            throw new BizException("该订单不在赠课待审批状态");
        }
        order.setStatus("PAID");
        order.setGiftCost(cost);
        order.setStandardUnitPrice(price);
        order.setGiftApprovedBy(UserContext.userId());
        order.setGiftApprovedAt(LocalDateTime.now());
        if (student != null && lessons > 0 && !hasGrantedPackage(order.getId())) {
            removePendingPackages(order.getId());
            enrollmentService.grantHours(order, student, lessons);
        }
        insertGiftLedger(order, price, cost);
        closeGiftTodo(order);
        Map<String, String> vars = new LinkedHashMap<>();
        vars.put("lessons", String.valueOf(lessons));
        vars.put("expireDate", student == null || student.getEnrollEndDate() == null
                ? "以合同为准" : String.valueOf(student.getEnrollEndDate()));
        messageService.sendToStudent("GIFT_RECEIVED", order.getStudentId(), "ORDER", order.getId(), vars);
        return result(order);
    }

    /**
     * 转为减免：保留原价与减免额，应收 / 欠费为 0，课时正常发放
     */
    @Transactional
    public Map<String, Object> waive(Long orderId, BigDecimal originalAmount, String remark) {
        EduOrder order = requireOrder(orderId);
        if (nz(order.getPaid()).compareTo(BigDecimal.ZERO) > 0) {
            throw new BizException("已收款订单不能直接改为减免");
        }
        if (hasGrantedPackage(order.getId())) {
            throw new BizException("课时已发放，不能再改为减免");
        }
        BigDecimal original = nz(originalAmount).compareTo(BigDecimal.ZERO) > 0
                ? nz(originalAmount) : nz(order.getAmount());
        if (original.compareTo(BigDecimal.ZERO) <= 0) {
            throw new BizException("请填写减免前的原价");
        }
        order.setPricingMode("WAIVER");
        order.setAmount(original.setScale(2, RoundingMode.HALF_UP));
        order.setDiscount(original.setScale(2, RoundingMode.HALF_UP));
        order.setPaid(BigDecimal.ZERO);
        order.setStatus("PAID");
        order.setStandardUnitPrice(nz(order.getLessons()) > 0
                ? original.divide(BigDecimal.valueOf(order.getLessons()), 2, RoundingMode.HALF_UP)
                : BigDecimal.ZERO);
        order.setGiftCost(BigDecimal.ZERO);
        order.setPricingNote(appendNote(order.getPricingNote(), remark, "转为全额减免"));
        orderMapper.updateById(order);
        Student student = order.getStudentId() == null ? null : studentMapper.selectById(order.getStudentId());
        if (student != null && nz(order.getLessons()) > 0 && !hasGrantedPackage(order.getId())) {
            removePendingPackages(order.getId());
            enrollmentService.grantHours(order, student, order.getLessons());
        }
        closeGiftTodo(order);
        return result(order);
    }

    /**
     * 补录金额后确认：转 NORMAL / UNPAID（已收清则 PAID），并解除课时冻结
     */
    @Transactional
    public void confirmPricing(EduOrder order, Student student, int lessons) {
        order.setPricingMode("NORMAL");
        order.setStatus(EnrollmentService.orderStatus(order));
        order.setPricingNote(appendNote(order.getPricingNote(), null, "完成补录定价"));
        orderMapper.updateById(order);
        if (lessons > 0 && student != null && !hasGrantedPackage(order.getId())) {
            HourPackage pending = packageMapper.selectOne(new LambdaQueryWrapper<HourPackage>()
                    .eq(HourPackage::getOrgId, order.getOrgId())
                    .eq(HourPackage::getOrderId, order.getId())
                    .eq(HourPackage::getStatus, "PENDING")
                    .last("limit 1"));
            if (pending != null) {
                pending.setTotalHours(lessons);
                pending.setCourseId(order.getCourseId());
                pending.setName((order.getCourseName() == null || order.getCourseName().isBlank()
                        ? "报名课包" : order.getCourseName() + " 课包") + " " + lessons + " 课时");
                packageMapper.updateById(pending);
            } else {
                enrollmentService.createPackageForOrder(order, student, lessons, "PENDING");
            }
        }
    }

    /**
     * 待补录单冻结课包：状态保持 PENDING，课时不可消费
     */
    public void freezePendingPackage(EduOrder order) {
        List<HourPackage> packages = packageMapper.selectList(new LambdaQueryWrapper<HourPackage>()
                .eq(HourPackage::getOrgId, order.getOrgId())
                .eq(HourPackage::getOrderId, order.getId()));
        for (HourPackage pkg : packages) {
            if (!"REFUNDED".equals(pkg.getStatus()) && !"PENDING".equals(pkg.getStatus())) {
                pkg.setStatus("PENDING");
                pkg.setRemark("0 元单待补录，课时冻结");
                packageMapper.updateById(pkg);
            }
        }
    }

    private void insertGiftLedger(EduOrder order, BigDecimal price, BigDecimal cost) {
        Long exists = giftLedgerMapper.selectCount(new LambdaQueryWrapper<EduGiftLedger>()
                .eq(EduGiftLedger::getOrderId, order.getId()));
        if (exists != null && exists > 0) {
            return;
        }
        EduGiftLedger ledger = new EduGiftLedger();
        ledger.setOrgId(order.getOrgId());
        ledger.setCampusId(order.getCampusId());
        ledger.setOrderId(order.getId());
        ledger.setStudentId(order.getStudentId());
        ledger.setLessons(nz(order.getLessons()));
        ledger.setStandardUnitPrice(price);
        ledger.setCostAmount(cost);
        ledger.setApprovedBy(UserContext.userId());
        ledger.setRemark("赠课审批通过");
        ledger.setCreatedAt(LocalDateTime.now());
        giftLedgerMapper.insert(ledger);
    }

    /**
     * 发放前清掉冻结课包：待补录 / 待审批阶段建的是 PENDING 占位包，
     * 正式发课时 grantHours 会新建 ACTIVE 课包，占位包必须移除避免重复
     */
    private void removePendingPackages(Long orderId) {
        packageMapper.delete(new LambdaQueryWrapper<HourPackage>()
                .eq(HourPackage::getOrderId, orderId)
                .eq(HourPackage::getStatus, "PENDING"));
    }

    private BigDecimal resolveStandardPrice(EduOrder order, BigDecimal explicit) {
        if (explicit != null && explicit.compareTo(BigDecimal.ZERO) > 0) {
            return explicit.setScale(2, RoundingMode.HALF_UP);
        }
        if (order.getCourseId() != null) {
            Course course = courseMapper.selectById(order.getCourseId());
            if (course != null && course.getUnitPrice() != null && course.getUnitPrice().compareTo(BigDecimal.ZERO) > 0) {
                return course.getUnitPrice().setScale(2, RoundingMode.HALF_UP);
            }
        }
        if (nz(order.getLessons()) > 0 && nz(order.getAmount()).compareTo(BigDecimal.ZERO) > 0) {
            return order.getAmount().divide(BigDecimal.valueOf(order.getLessons()), 2, RoundingMode.HALF_UP);
        }
        return BigDecimal.ZERO;
    }

    private boolean hasGrantedPackage(Long orderId) {
        Long count = packageMapper.selectCount(new LambdaQueryWrapper<HourPackage>()
                .eq(HourPackage::getOrderId, orderId)
                .notIn(HourPackage::getStatus, List.of("PENDING", "REFUNDED")));
        return count != null && count > 0;
    }

    private Long bossId() {
        SysUser boss = userMapper.selectOne(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getOrgId, UserContext.orgId())
                .eq(SysUser::getRole, "BOSS")
                .eq(SysUser::getStatus, "ACTIVE")
                .last("limit 1"));
        return boss == null ? UserContext.userId() : boss.getId();
    }

    private void closeGiftTodo(EduOrder order) {
        todoService.closePendingByRef(order.getOrgId(), TODO_TYPE, "ORDER", order.getId(), UserContext.userId());
    }

    private EduOrder requireOrder(Long orderId) {
        EduOrder order = orderId == null ? null : orderMapper.selectById(orderId);
        if (order == null || !Objects.equals(order.getOrgId(), UserContext.orgId())) {
            throw new BizException("订单不存在");
        }
        return order;
    }

    private Map<String, Object> result(EduOrder order) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", order.getId());
        map.put("orderNo", order.getOrderNo());
        map.put("status", order.getStatus());
        map.put("pricingMode", order.getPricingMode());
        map.put("standardUnitPrice", order.getStandardUnitPrice());
        map.put("giftCost", order.getGiftCost());
        return map;
    }

    private static String appendNote(String origin, String remark, String tag) {
        String base = origin == null ? "" : origin;
        String extra = remark == null || remark.isBlank() ? tag : tag + "：" + remark;
        return (base + " | " + extra).trim();
    }

    private static BigDecimal nz(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    private static int nz(Integer value) {
        return value == null ? 0 : value;
    }
}
