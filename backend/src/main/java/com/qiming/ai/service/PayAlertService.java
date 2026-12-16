package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.entity.PayReconcileDiff;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.mapper.PayReconcileDiffMapper;
import com.qiming.ai.mapper.SysUserMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 支付异常登记：对账差异 + 财务待办。
 *
 * <p>独立新事务（REQUIRES_NEW）：回调金额不一致等场景会在业务事务里抛异常回滚，
 * 但「差异必须留下证据」不能被一起回滚，否则财务永远看不到这笔钱。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PayAlertService {

    private final PayReconcileDiffMapper diffMapper;
    private final SysUserMapper userMapper;
    private final TodoService todoService;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordDiff(Long orgId, Long campusId, String mchId, String diffType, String outTradeNo,
                           String transactionId, Long orderId, BigDecimal wechatAmount,
                           BigDecimal localAmount, String remark) {
        recordDiffInternal(orgId, campusId, mchId, diffType, outTradeNo, transactionId, orderId,
                wechatAmount, localAmount, remark);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordDiff(Long orgId, String diffType, String outTradeNo, String transactionId,
                           Long orderId, BigDecimal wechatAmount, BigDecimal localAmount, String remark) {
        recordDiffInternal(orgId, 0L, null, diffType, outTradeNo, transactionId, orderId,
                wechatAmount, localAmount, remark);
    }

    private void recordDiffInternal(Long orgId, Long campusId, String mchId, String diffType, String outTradeNo,
                                    String transactionId, Long orderId, BigDecimal wechatAmount,
                                    BigDecimal localAmount, String remark) {
        if (orgId == null) {
            log.error("reconcile diff without org: type={} outTradeNo={} remark={}",
                    diffType, outTradeNo, remark);
            return;
        }
        PayReconcileDiff diff = new PayReconcileDiff();
        diff.setBatchId(0L);
        diff.setOrgId(orgId);
        diff.setCampusId(campusId == null ? 0L : campusId);
        diff.setMchId(mchId);
        diff.setDiffType(diffType);
        diff.setOutTradeNo(outTradeNo);
        diff.setTransactionId(transactionId);
        diff.setOrderId(orderId);
        diff.setWechatAmount(wechatAmount);
        diff.setLocalAmount(localAmount);
        diff.setStatus("OPEN");
        diff.setRemark(remark != null && remark.length() > 200 ? remark.substring(0, 200) : remark);
        diff.setCreatedAt(LocalDateTime.now());
        diffMapper.insert(diff);
        todoService.createIfAbsent(orgId, null, "PAY_RECONCILE_DIFF", "支付异常待处理：" + diffType,
                (outTradeNo == null ? "" : "支付单 " + outTradeNo + "；") + remark,
                "PAY_DIFF", diff.getId(), financeOf(orgId), LocalDateTime.now().plusDays(3));
    }

    private Long financeOf(Long orgId) {
        SysUser finance = userMapper.selectOne(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getOrgId, orgId).eq(SysUser::getRole, "FINANCE")
                .orderByAsc(SysUser::getId).last("limit 1"));
        if (finance != null) {
            return finance.getId();
        }
        SysUser boss = userMapper.selectOne(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getOrgId, orgId).eq(SysUser::getRole, "BOSS")
                .orderByAsc(SysUser::getId).last("limit 1"));
        return boss == null ? null : boss.getId();
    }
}
