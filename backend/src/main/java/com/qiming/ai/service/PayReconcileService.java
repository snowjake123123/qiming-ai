package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.EduOrder;
import com.qiming.ai.entity.PayOrder;
import com.qiming.ai.entity.PayReconcileBatch;
import com.qiming.ai.entity.PayReconcileDiff;
import com.qiming.ai.entity.PayRefund;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.mapper.EduOrderMapper;
import com.qiming.ai.mapper.PayOrderMapper;
import com.qiming.ai.mapper.PayReconcileBatchMapper;
import com.qiming.ai.mapper.PayReconcileDiffMapper;
import com.qiming.ai.mapper.PayRefundMapper;
import com.qiming.ai.mapper.SysUserMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 日结对账（规格 1.8）：拉 T-1 账单 → 五类差异 → 补单 / 冲正 / 忽略 → 差异清零才能关批。
 *
 * <p>差异分类：LONG 微信有本地无、SHORT 本地有微信无、ONE_SIDE 本地 PREPAID 微信 SUCCESS、
 * AMOUNT 金额不符、FEE 手续费差异。AMOUNT 禁止自动改金额，FEE 只能忽略；
 * 补单与冲正都写 {@code sys_action_log}（动作编码 pay.reconcile），锁定月补单记入调整期。</p>
 *
 * <p>本地 mock：账单由本地支付单生成，另可通过 mock 接口注入「微信侧才有的」账单行，
 * 用来复现长款 / 单边账 / 金额不符。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PayReconcileService {

    public static final String STATUS_DOWNLOADED = "DOWNLOADED";
    public static final String STATUS_PARSED = "PARSED";
    public static final String STATUS_CLOSED = "CLOSED";
    public static final String STATUS_FAILED = "FAILED";

    /** 支付宝交易账单类型（与微信 ALL/SUCCESS/REFUND 并列，按批次区分渠道） */
    public static final String BILL_TYPE_ALIPAY = "ALIPAY";

    private final PayReconcileBatchMapper batchMapper;
    private final PayReconcileDiffMapper diffMapper;
    private final PayOrderMapper payOrderMapper;
    private final EduOrderMapper orderMapper;
    private final SysUserMapper userMapper;
    private final PayConfigService payConfigService;
    private final AlipayConfigService alipayConfigService;
    private final WechatPayV3Client client;
    private final AlipayClient alipayClient;
    private final PayOrderService payOrderService;
    private final PayRefundService payRefundService;
    private final PayRefundMapper payRefundMapper;
    private final EnrollmentService enrollmentService;
    private final MonthCloseService monthCloseService;
    private final TodoService todoService;
    private final MessageService messageService;
    private final JdbcTemplate jdbcTemplate;

    /** 账单行：amount / fee 单位元 */
    public record BillRow(String outTradeNo, String transactionId, String state, BigDecimal amount,
                          BigDecimal fee, Long orderId) {
    }

    /** 退款账单行：outRefundNo 为渠道退款单号，outTradeNo 为原支付商户单号 */
    public record RefundBillRow(String outRefundNo, String outTradeNo, String refundIdWx,
                                String state, BigDecimal amount) {
    }

    private record BillData(List<BillRow> rows, List<RefundBillRow> refundRows) {
    }

    /** mock 注入的额外账单行（仅测试用） */
    private static final Map<String, List<BillRow>> MOCK_ROWS = new ConcurrentHashMap<>();

    // ==================== 下载 / 解析 ====================

    /**
     * 生成（或重跑）对账批次：下载 T-1 账单 → 逐笔比对 → 写差异 → 有差异生成待办。
     * 已关闭批次不允许重跑；PARSED / FAILED 可重新对账（保留已处理差异，只重算 OPEN）。
     * 批次按「校区 + 账单日 + 类型」唯一，汇总结算与关批都不跨校区。
     */
    public Map<String, Object> run(Long orgId, LocalDate billDate, String billType) {
        return run(orgId, PayConfigService.HQ_CAMPUS_ID, billDate, billType);
    }

    public Map<String, Object> run(Long orgId, Long campusId, LocalDate billDate, String billType) {
        if (billDate == null) {
            throw new BizException(400, "请选择账单日期");
        }
        Long cid = PayConfigService.normalizeCampus(campusId);
        String type = billType == null || billType.isBlank() ? "ALL" : billType.trim().toUpperCase();
        boolean alipay = BILL_TYPE_ALIPAY.equals(type);
        String merchant;
        String channelLabel;
        if (alipay) {
            AlipayConfigService.AlipayConfig acfg = alipayConfigService.config(orgId, cid);
            if (!acfg.payReady()) {
                throw new BizException(400, "该校区支付宝未启用或未配置完整，无需对账");
            }
            merchant = acfg.appId();
            channelLabel = "支付宝";
        } else {
            PayConfigService.PayConfig cfg = payConfigService.config(orgId, cid);
            if (!cfg.enabled() || (!cfg.ready() && !cfg.mockEnabled())) {
                throw new BizException(400, "该校区在线支付未启用或未配置完整，无需对账");
            }
            merchant = cfg.mchId();
            channelLabel = "渠道";
        }
        PayReconcileBatch batch = batchMapper.selectOne(new LambdaQueryWrapper<PayReconcileBatch>()
                .eq(PayReconcileBatch::getOrgId, orgId)
                .eq(PayReconcileBatch::getCampusId, cid)
                .eq(PayReconcileBatch::getBillDate, billDate)
                .eq(PayReconcileBatch::getBillType, type).last("limit 1"));
        if (batch != null && STATUS_CLOSED.equals(batch.getStatus())) {
            throw new BizException(400, "该校区该批次已关闭，不能重新对账");
        }
        if (batch == null) {
            batch = new PayReconcileBatch();
            batch.setOrgId(orgId);
            batch.setCampusId(cid);
            batch.setMchId(merchant);
            batch.setBillDate(billDate);
            batch.setBillType(type);
            batch.setTotalCount(0);
            batch.setTotalAmount(BigDecimal.ZERO);
            batch.setLocalCount(0);
            batch.setDiffCount(0);
            batch.setStatus(STATUS_DOWNLOADED);
            batch.setCreatedAt(LocalDateTime.now());
            batchMapper.insert(batch);
        } else {
            batchMapper.update(null, new LambdaUpdateWrapper<PayReconcileBatch>()
                    .eq(PayReconcileBatch::getId, batch.getId())
                    .set(PayReconcileBatch::getMchId, merchant)
                    .set(PayReconcileBatch::getStatus, STATUS_DOWNLOADED));
        }
        try {
            BillData bill = loadBill(orgId, cid, billDate, type);
            List<BillRow> billRows = bill.rows();
            List<RefundBillRow> refundBillRows = bill.refundRows();
            // 重跑：只清掉未处理的差异，已处理 / 已忽略的历史保留
            diffMapper.delete(new LambdaQueryWrapper<PayReconcileDiff>()
                    .eq(PayReconcileDiff::getBatchId, batch.getId())
                    .eq(PayReconcileDiff::getStatus, "OPEN"));
            List<PayOrder> localOrders = localOrders(orgId, cid, billDate, alipay);
            List<PayRefund> localRefunds = localRefunds(orgId, cid, billDate, alipay);
            List<PayReconcileDiff> diffs = new ArrayList<>(compare(orgId, cid, merchant, batch.getId(), billRows, localOrders));
            diffs.addAll(compareRefunds(orgId, cid, merchant, batch.getId(), refundBillRows, localRefunds));
            BigDecimal totalAmount = billRows.stream().map(row -> nz(row.amount()))
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            batchMapper.update(null, new LambdaUpdateWrapper<PayReconcileBatch>()
                    .eq(PayReconcileBatch::getId, batch.getId())
                    .set(PayReconcileBatch::getMchId, merchant)
                    .set(PayReconcileBatch::getTotalCount, billRows.size())
                    .set(PayReconcileBatch::getTotalAmount, totalAmount)
                    .set(PayReconcileBatch::getLocalCount, localOrders.size() + localRefunds.size())
                    .set(PayReconcileBatch::getDiffCount, diffs.size())
                    .set(PayReconcileBatch::getStatus, STATUS_PARSED)
                    .set(PayReconcileBatch::getFilePath, "bill_" + orgId + "_" + cid + "_" + billDate + "_" + type + ".csv"));
            if (!diffs.isEmpty()) {
                todoService.createIfAbsent(orgId, cid, "PAY_RECONCILE_DIFF",
                        "支付对账有 " + diffs.size() + " 笔差异",
                        billDate + " " + channelLabel + "账单与本地流水存在 " + diffs.size() + " 笔差异，请到财务 → 支付对账处理。",
                        "PAY_BATCH", batch.getId(), financeOf(orgId), LocalDateTime.now().plusDays(2));
                BigDecimal diffAmount = diffs.stream().map(d -> nz(d.getWechatAmount()))
                        .reduce(BigDecimal.ZERO, BigDecimal::add);
                Map<String, String> vars = new LinkedHashMap<>();
                vars.put("billDate", String.valueOf(billDate));
                vars.put("diffCount", String.valueOf(diffs.size()));
                vars.put("diffAmount", diffAmount.toPlainString());
                messageService.sendByBiz("RECONCILE_DIFF", "PAY_BATCH", batch.getId(), "STAFF", 0L,
                        null, null, vars);
                createDiffTodos(orgId, cid, billDate, diffs);
            }
            return viewBatch(batchMapper.selectById(batch.getId()));
        } catch (Exception e) {
            batchMapper.update(null, new LambdaUpdateWrapper<PayReconcileBatch>()
                    .eq(PayReconcileBatch::getId, batch.getId())
                    .set(PayReconcileBatch::getStatus, STATUS_FAILED));
            if (e instanceof BizException biz) {
                throw biz;
            }
            throw new BizException(500, "对账失败：" + e.getMessage());
        }
    }

    /**
     * 拉账单：billType=ALIPAY 走支付宝交易账单（下载 zip 解出明细 CSV）；其余走微信交易账单。
     * mock 环境用本地支付单 + 注入行拼出 CSV 行集；每个校区用自己的商户 / 应用账单，不跨商户合并。
     */
    private BillData loadBill(Long orgId, Long campusId, LocalDate billDate, String billType) {
        if (BILL_TYPE_ALIPAY.equals(billType)) {
            AlipayConfigService.AlipayConfig acfg = alipayConfigService.config(orgId, campusId);
            if (acfg.mockEnabled()) {
                List<BillRow> rows = new ArrayList<>();
                for (PayOrder payOrder : localOrders(orgId, campusId, billDate, true)) {
                    boolean paid = PayOrderService.STATUS_SUCCESS.equals(payOrder.getStatus())
                            || alipayClient.isMockPaid(payOrder.getOutTradeNo());
                    if (!paid) {
                        continue;
                    }
                    BigDecimal amount = PayOrderService.STATUS_SUCCESS.equals(payOrder.getStatus())
                            ? EnrollmentService.nz(payOrder.getAmount())
                            : alipayClient.queryOrder(acfg, payOrder.getOutTradeNo()).amount();
                    rows.add(new BillRow(payOrder.getOutTradeNo(),
                            payOrder.getTransactionId() == null ? "MOCKALI" + payOrder.getOutTradeNo()
                                    : payOrder.getTransactionId(), "SUCCESS", amount, BigDecimal.ZERO,
                            payOrder.getOrderId()));
                }
                rows.addAll(MOCK_ROWS.getOrDefault(mockKey(orgId, campusId, billDate), List.of()));
                return new BillData(rows, mockRefundRows(orgId, campusId, billDate, true));
            }
            String csv = alipayClient.downloadBill(acfg, billDate);
            if (csv == null || csv.isBlank()) {
                throw new BizException(400, "支付宝账单尚未生成，请稍后再试（账单一般在次日 9 点后生成）");
            }
            return parseAlipayBill(csv, orgId);
        }
        PayConfigService.PayConfig cfg = payConfigService.config(orgId, campusId);
        if (cfg.mockEnabled()) {
            List<BillRow> rows = new ArrayList<>();
            for (PayOrder payOrder : localOrders(orgId, campusId, billDate, false)) {
                boolean paid = PayOrderService.STATUS_SUCCESS.equals(payOrder.getStatus())
                        || client.isMockPaid(payOrder.getOutTradeNo());
                if (!paid) {
                    continue;
                }
                BigDecimal amount = PayOrderService.STATUS_SUCCESS.equals(payOrder.getStatus())
                        ? EnrollmentService.nz(payOrder.getAmount())
                        : client.queryOrder(cfg, payOrder.getOutTradeNo()).amount();
                rows.add(new BillRow(payOrder.getOutTradeNo(),
                        payOrder.getTransactionId() == null ? "MOCKTXN" + payOrder.getOutTradeNo()
                                : payOrder.getTransactionId(), "SUCCESS", amount, BigDecimal.ZERO,
                        payOrder.getOrderId()));
            }
            rows.addAll(MOCK_ROWS.getOrDefault(mockKey(orgId, campusId, billDate), List.of()));
            return new BillData(rows, mockRefundRows(orgId, campusId, billDate, false));
        }
        String csv = client.downloadBill(cfg, billDate, billType);
        if (csv == null || csv.isBlank()) {
            throw new BizException(400, "微信账单尚未生成，请稍后再试");
        }
        return parseBill(csv, orgId);
    }

    private List<RefundBillRow> mockRefundRows(Long orgId, Long campusId, LocalDate billDate, boolean alipay) {
        List<RefundBillRow> refunds = new ArrayList<>();
        for (PayRefund refund : localRefunds(orgId, campusId, billDate, alipay)) {
            if (!PayRefundService.STATUS_SUCCESS.equals(refund.getStatus())) {
                continue;
            }
            PayOrder pay = payOrderMapper.selectById(refund.getPayOrderId());
            refunds.add(new RefundBillRow(refund.getOutRefundNo(),
                    pay == null ? null : pay.getOutTradeNo(), refund.getRefundIdWx(),
                    "SUCCESS", EnrollmentService.nz(refund.getAmount())));
        }
        return refunds;
    }

    /**
     * 解析微信账单 CSV：按表头定位列，金额单位元；支付行为交易状态 SUCCESS 且微信订单号非空，
     * 退款行为交易状态 REFUND 且商户退款单号 / 退款金额非空。
     */
    private BillData parseBill(String csv, Long orgId) {
        List<BillRow> rows = new ArrayList<>();
        List<RefundBillRow> refunds = new ArrayList<>();
        String[] lines = csv.split("\\r?\\n");
        if (lines.length == 0) {
            return new BillData(rows, refunds);
        }
        Map<String, Integer> index = new LinkedHashMap<>();
        int headerIndex = -1;
        for (int i = 0; i < Math.min(lines.length, 5); i++) {
            if (lines[i].contains("商户订单号")) {
                headerIndex = i;
                String[] headers = lines[i].split(",", -1);
                for (int j = 0; j < headers.length; j++) {
                    index.put(headers[j].replace("\uFEFF", "").replace("`", "").trim(), j);
                }
                break;
            }
        }
        if (headerIndex < 0) {
            log.warn("wechat bill header not found org={}", orgId);
            return new BillData(rows, refunds);
        }
        for (int i = headerIndex + 1; i < lines.length; i++) {
            String line = lines[i];
            if (line == null || line.isBlank() || line.startsWith("总交易单数")) {
                continue;
            }
            String[] cells = line.split(",", -1);
            String outTradeNo = cell(cells, index, "商户订单号");
            String transactionId = cell(cells, index, "微信订单号");
            String state = cell(cells, index, "交易状态");
            String outRefundNo = cell(cells, index, "商户退款单号");
            String refundIdWx = cell(cells, index, "微信退款单号");
            BigDecimal refundAmount = money(cell(cells, index, "退款金额"));
            if (refundAmount.compareTo(BigDecimal.ZERO) <= 0) {
                refundAmount = money(cell(cells, index, "申请退款金额"));
            }
            boolean refundRow = !outRefundNo.isBlank() && !"0".equals(outRefundNo)
                    && refundAmount.compareTo(BigDecimal.ZERO) > 0
                    && ("REFUND".equalsIgnoreCase(state) || state.toUpperCase().contains("REFUND"));
            if (refundRow) {
                String refundState = cell(cells, index, "退款状态");
                String finalState = refundState.isBlank() || refundState.toUpperCase().contains("SUCCESS")
                        ? "SUCCESS" : refundState.toUpperCase();
                refunds.add(new RefundBillRow(outRefundNo, outTradeNo.isBlank() ? null : outTradeNo,
                        refundIdWx.isBlank() || "0".equals(refundIdWx) ? null : refundIdWx, finalState, refundAmount));
                continue;
            }
            if (outTradeNo.isBlank() || transactionId.isBlank()) {
                continue;
            }
            BigDecimal amount = money(cell(cells, index, "订单金额"));
            if (amount.compareTo(BigDecimal.ZERO) <= 0) {
                amount = money(cell(cells, index, "应结订单金额"));
            }
            BigDecimal fee = money(cell(cells, index, "手续费"));
            rows.add(new BillRow(outTradeNo, transactionId, state, amount, fee, null));
        }
        return new BillData(rows, refunds);
    }

    /**
     * 解析支付宝交易账单 CSV（GBK 由客户端解码）：按表头定位列，取「交易付款」成功行与「交易退款」行；
     * 金额优先取订单金额，其次商家实收；手续费不参与 FEE 差异（支付宝服务费按产品签约后扣，不在此口径）。
     */
    private BillData parseAlipayBill(String csv, Long orgId) {
        List<BillRow> rows = new ArrayList<>();
        List<RefundBillRow> refunds = new ArrayList<>();
        if (csv == null) {
            return new BillData(rows, refunds);
        }
        String[] lines = csv.split("\\r?\\n");
        Map<String, Integer> index = new LinkedHashMap<>();
        int headerIndex = -1;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            if (line == null) {
                continue;
            }
            String clean = line.replace("\uFEFF", "").replace("`", "").trim();
            String unquoted = clean.startsWith("#") ? clean.substring(1).trim() : clean;
            if (unquoted.contains("商户订单号") && unquoted.contains("支付宝交易号")) {
                headerIndex = i;
                String[] headers = splitCsv(unquoted);
                for (int j = 0; j < headers.length; j++) {
                    String name = headers[j].replace("`", "").trim();
                    index.put(name, j);
                    index.putIfAbsent(name.replaceAll("\\s+", ""), j);
                }
                break;
            }
        }
        if (headerIndex < 0) {
            log.warn("alipay bill header not found org={}", orgId);
            return new BillData(rows, refunds);
        }
        for (int i = headerIndex + 1; i < lines.length; i++) {
            String line = lines[i];
            if (line == null || line.isBlank() || line.startsWith("#")) {
                continue;
            }
            String[] cells = splitCsv(line);
            String outTradeNo = alipayCell(cells, index, "商户订单号");
            String transactionId = alipayCell(cells, index, "支付宝交易号");
            if (outTradeNo.isBlank() || transactionId.isBlank()) {
                continue;
            }
            String bizType = alipayCell(cells, index, "业务类型");
            if (bizType.contains("退款")) {
                BigDecimal amount = money(alipayCell(cells, index, "订单金额（元）"));
                if (amount.compareTo(BigDecimal.ZERO) == 0) {
                    amount = money(alipayCell(cells, index, "订单金额(元)"));
                }
                if (amount.compareTo(BigDecimal.ZERO) == 0) {
                    amount = money(alipayCell(cells, index, "退款金额（元）"));
                }
                if (amount.compareTo(BigDecimal.ZERO) == 0) {
                    amount = money(alipayCell(cells, index, "商家实收（元）"));
                }
                amount = amount.abs();
                String outRefundNo = alipayCell(cells, index, "退款批次号/请求号");
                if (outRefundNo.isBlank()) {
                    outRefundNo = alipayCell(cells, index, "退款请求号");
                }
                if (outRefundNo.isBlank()) {
                    outRefundNo = alipayCell(cells, index, "退款单号");
                }
                if (amount.compareTo(BigDecimal.ZERO) > 0) {
                    refunds.add(new RefundBillRow(outRefundNo.isBlank() ? null : outRefundNo,
                            outTradeNo, transactionId, "SUCCESS", amount));
                }
                continue;
            }
            // 仅支付入账行参与支付对账；交易收费等服务费行忽略
            if (!bizType.isBlank() && !bizType.contains("交易付款")) {
                continue;
            }
            BigDecimal amount = money(alipayCell(cells, index, "订单金额（元）"));
            if (amount.compareTo(BigDecimal.ZERO) <= 0) {
                amount = money(alipayCell(cells, index, "订单金额(元)"));
            }
            if (amount.compareTo(BigDecimal.ZERO) <= 0) {
                amount = money(alipayCell(cells, index, "商家实收（元）"));
            }
            if (amount.compareTo(BigDecimal.ZERO) <= 0) {
                amount = money(alipayCell(cells, index, "商家实收(元)"));
            }
            rows.add(new BillRow(outTradeNo, transactionId, "SUCCESS", amount, BigDecimal.ZERO, null));
        }
        return new BillData(rows, refunds);
    }

    private static String[] splitCsv(String line) {
        List<String> cells = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean inQuote = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '"') {
                if (inQuote && i + 1 < line.length() && line.charAt(i + 1) == '"') {
                    cur.append('"');
                    i++;
                } else {
                    inQuote = !inQuote;
                }
            } else if (c == ',' && !inQuote) {
                cells.add(cur.toString().trim());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        cells.add(cur.toString().trim());
        return cells.toArray(new String[0]);
    }

    private static String alipayCell(String[] cells, Map<String, Integer> index, String column) {
        Integer at = index.get(column);
        if (at == null) {
            at = index.get(column.replaceAll("\\s+", ""));
        }
        if (at == null || at >= cells.length) {
            return "";
        }
        return cells[at].replace("`", "").trim();
    }

    /**
     * 五类差异比对（规格 1.8.2）
     */
    private List<PayReconcileDiff> compare(Long orgId, Long campusId, String mchId, Long batchId,
                                           List<BillRow> billRows, List<PayOrder> localOrders) {
        Map<String, PayOrder> local = new LinkedHashMap<>();
        for (PayOrder payOrder : localOrders) {
            local.put(payOrder.getOutTradeNo(), payOrder);
        }
        Set<String> seen = new HashSet<>();
        List<PayReconcileDiff> diffs = new ArrayList<>();
        for (BillRow row : billRows) {
            if (!"SUCCESS".equalsIgnoreCase(row.state())) {
                continue;
            }
            seen.add(row.outTradeNo());
            PayOrder payOrder = local.get(row.outTradeNo());
            if (payOrder == null) {
                diffs.add(diff(orgId, campusId, mchId, batchId, "LONG", row.outTradeNo(), row.transactionId(),
                        row.orderId(), row.amount(), null, "账单有、本地无：补单或挂无主收款待办"));
                continue;
            }
            if (!PayOrderService.STATUS_SUCCESS.equals(payOrder.getStatus())) {
                diffs.add(diff(orgId, campusId, mchId, batchId, "ONE_SIDE", row.outTradeNo(), row.transactionId(),
                        payOrder.getOrderId(), row.amount(), EnrollmentService.nz(payOrder.getAmount()),
                        "本地 " + payOrder.getStatus() + "、渠道账单已 SUCCESS，补单补齐业务状态"));
                continue;
            }
            if (row.amount().compareTo(EnrollmentService.nz(payOrder.getAmount())) != 0) {
                diffs.add(diff(orgId, campusId, mchId, batchId, "AMOUNT", row.outTradeNo(), row.transactionId(),
                        payOrder.getOrderId(), row.amount(), EnrollmentService.nz(payOrder.getAmount()),
                        "单号一致、金额不一致：必须人工核对，禁止自动改金额"));
            }
            // 手续费由渠道按费率另行扣取，不参与应收金额比对（避免真实账单每笔都误报 FEE 差异）
        }
        for (PayOrder payOrder : localOrders) {
            if (seen.contains(payOrder.getOutTradeNo())) {
                continue;
            }
            if (PayOrderService.STATUS_SUCCESS.equals(payOrder.getStatus())) {
                diffs.add(diff(orgId, campusId, mchId, batchId, "SHORT", payOrder.getOutTradeNo(),
                        payOrder.getTransactionId(), payOrder.getOrderId(), null,
                        EnrollmentService.nz(payOrder.getAmount()), "本地已成功、渠道账单无：先查单，确认无则冲正"));
            }
        }
        for (PayReconcileDiff item : diffs) {
            diffMapper.insert(item);
        }
        return diffs;
    }

    private PayReconcileDiff diff(Long orgId, Long campusId, String mchId, Long batchId, String type,
                                  String outTradeNo, String transactionId, Long orderId, BigDecimal wechatAmount,
                                  BigDecimal localAmount, String remark) {
        PayReconcileDiff diff = new PayReconcileDiff();
        diff.setBatchId(batchId);
        diff.setOrgId(orgId);
        diff.setCampusId(campusId);
        diff.setMchId(mchId);
        diff.setDiffType(type);
        diff.setOutTradeNo(outTradeNo);
        diff.setTransactionId(transactionId);
        diff.setOrderId(orderId);
        diff.setWechatAmount(wechatAmount);
        diff.setLocalAmount(localAmount);
        diff.setStatus("OPEN");
        diff.setRemark(remark);
        diff.setCreatedAt(LocalDateTime.now());
        return diff;
    }

    private List<PayOrder> localOrders(Long orgId, Long campusId, LocalDate billDate, boolean alipay) {
        LocalDateTime start = billDate.atStartOfDay();
        LocalDateTime end = billDate.plusDays(1).atStartOfDay();
        LambdaQueryWrapper<PayOrder> query = new LambdaQueryWrapper<PayOrder>()
                .eq(PayOrder::getOrgId, orgId)
                .eq(PayOrder::getCampusId, PayConfigService.normalizeCampus(campusId))
                .and(w -> w.between(PayOrder::getCreatedAt, start, end)
                        .or().between(PayOrder::getPaidAt, start, end));
        if (alipay) {
            query.eq(PayOrder::getProvider, PayOrderService.PROVIDER_ALIPAY);
        } else {
            query.and(w -> w.isNull(PayOrder::getProvider)
                    .or().ne(PayOrder::getProvider, PayOrderService.PROVIDER_ALIPAY));
        }
        List<PayOrder> rows = new ArrayList<>(payOrderMapper.selectList(query));
        rows.sort(Comparator.comparing(PayOrder::getId));
        return rows;
    }

    /** 本地退款流水：按退款单创建/成功时间落在账单日，并按原支付单渠道过滤 */
    private List<PayRefund> localRefunds(Long orgId, Long campusId, LocalDate billDate, boolean alipay) {
        LocalDateTime start = billDate.atStartOfDay();
        LocalDateTime end = billDate.plusDays(1).atStartOfDay();
        List<PayRefund> rows = payRefundMapper.selectList(new LambdaQueryWrapper<PayRefund>()
                .eq(PayRefund::getOrgId, orgId)
                .eq(PayRefund::getCampusId, PayConfigService.normalizeCampus(campusId))
                .and(w -> w.between(PayRefund::getCreatedAt, start, end)
                        .or().between(PayRefund::getSuccessAt, start, end))
                .orderByAsc(PayRefund::getId));
        List<PayRefund> filtered = new ArrayList<>();
        for (PayRefund row : rows) {
            PayOrder pay = payOrderMapper.selectById(row.getPayOrderId());
            if (pay == null) {
                continue;
            }
            boolean payAlipay = PayOrderService.PROVIDER_ALIPAY.equals(PayOrderService.providerOf(pay));
            if (payAlipay == alipay) {
                filtered.add(row);
            }
        }
        return filtered;
    }

    /**
     * 退款对账：渠道账单退款行 vs 本地 pay_refund。
     * REFUND_LONG（渠道有、本地无/未成功）、REFUND_AMOUNT（金额不一致）、REFUND_SHORT（本地成功、渠道无）。
     */
    private List<PayReconcileDiff> compareRefunds(Long orgId, Long campusId, String mchId, Long batchId,
                                                  List<RefundBillRow> billRefunds, List<PayRefund> localRefunds) {
        Map<String, PayRefund> byNo = new LinkedHashMap<>();
        for (PayRefund refund : localRefunds) {
            if (refund.getOutRefundNo() != null && !refund.getOutRefundNo().isBlank()) {
                byNo.put(refund.getOutRefundNo(), refund);
            }
        }
        Set<Long> seen = new HashSet<>();
        List<PayReconcileDiff> diffs = new ArrayList<>();
        for (RefundBillRow row : billRefunds) {
            if (row.state() != null && !row.state().isBlank() && !"SUCCESS".equalsIgnoreCase(row.state())) {
                continue;
            }
            PayRefund local = row.outRefundNo() == null ? null : byNo.get(row.outRefundNo());
            if (local == null && row.outTradeNo() != null) {
                for (PayRefund candidate : localRefunds) {
                    if (seen.contains(candidate.getId())) {
                        continue;
                    }
                    PayOrder pay = payOrderMapper.selectById(candidate.getPayOrderId());
                    if (pay != null && Objects.equals(pay.getOutTradeNo(), row.outTradeNo())
                            && EnrollmentService.nz(candidate.getAmount()).compareTo(nz(row.amount())) == 0) {
                        local = candidate;
                        break;
                    }
                }
            }
            String key = row.outRefundNo() == null || row.outRefundNo().isBlank() ? row.outTradeNo() : row.outRefundNo();
            if (local == null) {
                diffs.add(diff(orgId, campusId, mchId, batchId, "REFUND_LONG", key, row.outTradeNo(),
                        null, row.amount(), null,
                        "渠道账单有退款、本地无退款记录：核对后人工确认或线下补记"));
                continue;
            }
            seen.add(local.getId());
            Long orderId = orderIdOfPayOrder(local.getPayOrderId());
            if (!PayRefundService.STATUS_SUCCESS.equals(local.getStatus())) {
                diffs.add(diff(orgId, campusId, mchId, batchId, "REFUND_LONG", local.getOutRefundNo(),
                        row.outTradeNo(), orderId, row.amount(), EnrollmentService.nz(local.getAmount()),
                        "渠道已退款成功、本地退款单状态 " + local.getStatus() + "：可点「补记退款」"));
            } else if (local.getAmount() != null && row.amount().compareTo(local.getAmount()) != 0) {
                diffs.add(diff(orgId, campusId, mchId, batchId, "REFUND_AMOUNT", local.getOutRefundNo(),
                        row.outTradeNo(), orderId, row.amount(), local.getAmount(),
                        "退款金额不一致：必须人工核对，禁止自动改金额"));
            }
        }
        for (PayRefund local : localRefunds) {
            if (seen.contains(local.getId()) || !PayRefundService.STATUS_SUCCESS.equals(local.getStatus())) {
                continue;
            }
            diffs.add(diff(orgId, campusId, mchId, batchId, "REFUND_SHORT", local.getOutRefundNo(),
                    null, orderIdOfPayOrder(local.getPayOrderId()), null,
                    EnrollmentService.nz(local.getAmount()),
                    "本地退款成功、渠道账单无：请核实渠道退款状态并挂异常工单处理"));
        }
        for (PayReconcileDiff item : diffs) {
            diffMapper.insert(item);
        }
        return diffs;
    }

    private Long orderIdOfPayOrder(Long payOrderId) {
        if (payOrderId == null) {
            return null;
        }
        PayOrder pay = payOrderMapper.selectById(payOrderId);
        return pay == null ? null : pay.getOrderId();
    }

    /** 短款 / 金额不符 / 退款差异逐笔生成异常工单（待办），处理差异时自动关闭 */
    private void createDiffTodos(Long orgId, Long campusId, LocalDate billDate, List<PayReconcileDiff> diffs) {
        for (PayReconcileDiff d : diffs) {
            if (!List.of("SHORT", "AMOUNT", "REFUND_LONG", "REFUND_SHORT", "REFUND_AMOUNT").contains(d.getDiffType())) {
                continue;
            }
            String label = diffTypeLabel(d.getDiffType());
            BigDecimal amount = d.getWechatAmount() != null ? d.getWechatAmount() : d.getLocalAmount();
            todoService.createIfAbsent(orgId, campusId, "PAY_RECONCILE_ITEM",
                    "对账异常工单（" + label + "）：" + d.getOutTradeNo(),
                    billDate + " 对账发现" + label + "，单号 " + d.getOutTradeNo()
                            + (amount == null ? "" : "，金额 ￥" + amount.toPlainString())
                            + "。请到财务 → 支付对账处理。",
                    "PAY_DIFF", d.getId(), financeOf(orgId), LocalDateTime.now().plusDays(2));
        }
    }

    // ==================== 差异处理 ====================

    /**
     * 补单：LONG 按账单创建支付单并回填订单；ONE_SIDE 走与回调一致的入账链路（不会重复发课时）。
     * 锁定月补单记入调整期，锁定月快照不变（W14）。
     */
    @Transactional
    public Map<String, Object> supplement(Long diffId, Long orderId, String remark) {
        PayReconcileDiff diff = requireOpenDiff(diffId);
        if (!List.of("LONG", "ONE_SIDE").contains(diff.getDiffType())) {
            throw new BizException(400, diff.getDiffType() + " 差异不支持补单，请人工核对或冲正");
        }
        PayOrder payOrder = payOrderService.findByOutTradeNo(diff.getOutTradeNo());
        Long diffCampus = PayConfigService.normalizeCampus(diff.getCampusId());
        if (payOrder != null && PayConfigService.normalizeCampus(payOrder.getCampusId()) != diffCampus) {
            throw new BizException(400, "该差异与支付单不属于同一校区，禁止跨校区补单");
        }
        Long targetOrderId = orderId != null ? orderId : (payOrder != null ? payOrder.getOrderId() : diff.getOrderId());
        if (targetOrderId == null) {
            todoService.createIfAbsent(diff.getOrgId(), null, "PAY_UNCLAIMED",
                    "无主收款待认领：" + diff.getOutTradeNo(),
                    "对账发现微信侧收款 " + nz(diff.getWechatAmount()).toPlainString()
                            + " 元（单号 " + diff.getOutTradeNo() + "），本地找不到订单，请认领。",
                    "PAY_DIFF", diff.getId(), financeOf(diff.getOrgId()), LocalDateTime.now().plusDays(3));
            return Map.of("handled", false, "message", "未指定订单，已生成「无主收款」待办");
        }
        EduOrder order = orderMapper.selectOne(new LambdaQueryWrapper<EduOrder>()
                .eq(EduOrder::getId, targetOrderId).eq(EduOrder::getOrgId, diff.getOrgId()).last("limit 1"));
        if (order == null) {
            throw new BizException(404, "补单目标订单不存在");
        }
        if (order.getCampusId() != null && order.getCampusId() != diffCampus) {
            throw new BizException(400, "补单目标订单不属于该校区，禁止跨校区补单");
        }
        boolean lockedMonth = monthCloseService.isLocked(diff.getOrgId(),
                MonthCloseService.monthOf(order.getCreatedAt()));
        if (payOrder == null) {
            PayReconcileBatch batch = batchMapper.selectById(diff.getBatchId());
            boolean alipayDiff = batch != null && BILL_TYPE_ALIPAY.equals(batch.getBillType());
            PayOrder created = new PayOrder();
            created.setOrgId(diff.getOrgId());
            created.setCampusId(diffCampus);
            created.setProvider(alipayDiff ? PayOrderService.PROVIDER_ALIPAY : PayOrderService.PROVIDER_WECHAT);
            created.setMchId(diff.getMchId() == null
                    ? (alipayDiff ? alipayConfigService.config(diff.getOrgId(), diffCampus).appId()
                            : payConfigService.config(diff.getOrgId(), diffCampus).mchId())
                    : diff.getMchId());
            created.setOrderId(order.getId());
            created.setOutTradeNo(diff.getOutTradeNo());
            created.setTransactionId(diff.getTransactionId());
            created.setChannel(PayOrderService.CHANNEL_NATIVE);
            created.setScene("PC");
            created.setAmount(diff.getWechatAmount());
            // 先建 PREPAID 再走统一入账，保证状态条件更新与业务联动只执行一次
            created.setStatus(PayOrderService.STATUS_PREPAID);
            created.setPrepayId("RECONCILE");
            created.setPaidAt(LocalDateTime.now());
            created.setCreatedAt(LocalDateTime.now());
            created.setUpdatedAt(LocalDateTime.now());
            created.setRawNotify("{\"source\":\"RECONCILE_SUPPLEMENT\"}");
            payOrderMapper.insert(created);
            payOrder = created;
        }
        payOrderService.handlePaidSuccess(payOrder.getOutTradeNo(), diff.getTransactionId(),
                nz(diff.getWechatAmount()), null, "RECONCILE_SUPPLEMENT");
        markHandled(diff, "SUPPLEMENT", remark == null || remark.isBlank()
                ? "对账补单" + (lockedMonth ? "（调整期入账）" : "") : remark);
        writeActionLog(diff, "SUPPLEMENT", remark);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("handled", true);
        result.put("diffId", diff.getId());
        result.put("orderId", order.getId());
        result.put("adjustment", lockedMonth);
        result.put("adjustmentMonth", lockedMonth ? monthCloseService.openEntryMonth() : null);
        result.put("orderStatus", orderMapper.selectById(order.getId()).getStatus());
        return result;
    }

    /**
     * 冲正：本地成功但微信账单无（SHORT），反向撤销业务：撤课时、释放座位、订单回 UNPAID / CANCELLED。
     * 必须填原因，仅 BOSS / FINANCE 可操作（权限在控制器校验）。
     */
    @Transactional
    public Map<String, Object> reverse(Long diffId, String reason) {
        if (reason == null || reason.trim().length() < 5) {
            throw new BizException(400, "冲正必须填写原因（不少于 5 个字）");
        }
        PayReconcileDiff diff = requireOpenDiff(diffId);
        if (!"SHORT".equals(diff.getDiffType())) {
            throw new BizException(400, "只有短款（本地成功、微信无）才能冲正");
        }
        PayOrder payOrder = payOrderService.findByOutTradeNo(diff.getOutTradeNo());
        if (payOrder == null) {
            throw new BizException(404, "支付单不存在，无法冲正");
        }
        if (PayConfigService.normalizeCampus(payOrder.getCampusId())
                != PayConfigService.normalizeCampus(diff.getCampusId())) {
            throw new BizException(400, "该差异与支付单不属于同一校区，禁止跨校区冲正");
        }
        EduOrder order = orderMapper.selectOne(new LambdaQueryWrapper<EduOrder>()
                .eq(EduOrder::getId, payOrder.getOrderId())
                .eq(EduOrder::getOrgId, diff.getOrgId()).last("for update"));
        if (order == null) {
            throw new BizException(404, "订单不存在，无法冲正");
        }
        BigDecimal amount = EnrollmentService.nz(payOrder.getAmount());
        BigDecimal paidBefore = EnrollmentService.nz(order.getPaid());
        BigDecimal paidAfter = paidBefore.subtract(amount).max(BigDecimal.ZERO);
        int lessons = EnrollmentService.nz(order.getLessons());
        orderMapper.update(null, new LambdaUpdateWrapper<EduOrder>()
                .eq(EduOrder::getId, order.getId())
                .eq(EduOrder::getPaid, paidBefore)
                .set(EduOrder::getPaid, paidAfter)
                .set(EduOrder::getStatus, paidAfter.compareTo(BigDecimal.ZERO) == 0 ? "UNPAID" : "PARTIAL"));
        payOrderMapper.update(null, new LambdaUpdateWrapper<PayOrder>()
                .eq(PayOrder::getId, payOrder.getId())
                .set(PayOrder::getStatus, PayOrderService.STATUS_FAILED)
                .set(PayOrder::getCloseReason, "RECONCILE_REVERSE")
                .set(PayOrder::getUpdatedAt, LocalDateTime.now()));
        if (paidAfter.compareTo(BigDecimal.ZERO) == 0) {
            if (lessons > 0) {
                enrollmentService.revokeGrantedHours(order, lessons, "REVERSE",
                        "对账冲正回收课时：" + reason);
            }
            shopSeatServiceRelease(order);
        }
        markHandled(diff, "REVERSE", reason);
        writeActionLog(diff, "REVERSE", reason);
        return Map.of("handled", true, "diffId", diff.getId(), "orderStatus",
                orderMapper.selectById(order.getId()).getStatus(), "revokedLessons",
                paidAfter.compareTo(BigDecimal.ZERO) == 0 ? lessons : 0);
    }

    /**
     * 忽略：仅手续费差异，必须填原因
     */
    public Map<String, Object> ignore(Long diffId, String reason) {
        PayReconcileDiff diff = requireOpenDiff(diffId);
        if (!"FEE".equals(diff.getDiffType())) {
            throw new BizException(400, "只有手续费差异允许忽略");
        }
        if (reason == null || reason.trim().length() < 3) {
            throw new BizException(400, "忽略差异必须填写原因");
        }
        markHandled(diff, "IGNORE", reason);
        writeActionLog(diff, "IGNORE", reason);
        return Map.of("handled", true, "diffId", diff.getId());
    }

    /**
     * 人工核对确认：金额不符 / 退款差异无法自动补单或冲正时，财务核对渠道与本地流水后标记已处理（必须填原因）。
     */
    public Map<String, Object> resolve(Long diffId, String reason) {
        if (reason == null || reason.trim().length() < 3) {
            throw new BizException(400, "核对确认必须填写原因（不少于 3 个字）");
        }
        PayReconcileDiff diff = requireOpenDiff(diffId);
        if (!List.of("AMOUNT", "REFUND_LONG", "REFUND_ONE_SIDE", "REFUND_AMOUNT", "REFUND_SHORT").contains(diff.getDiffType())) {
            throw new BizException(400, diff.getDiffType() + " 差异不支持人工核对确认，请使用补单 / 冲正 / 忽略");
        }
        markHandled(diff, "RESOLVE", reason);
        writeActionLog(diff, "RESOLVE", reason);
        return Map.of("handled", true, "diffId", diff.getId());
    }

    /**
     * 对账补记退款成功：仅 REFUND_LONG（渠道账单已退款成功、本地退款单未成功）且本地存在对应退款单时可用。
     */
    public Map<String, Object> confirmRefund(Long diffId, String reason) {
        if (reason == null || reason.trim().length() < 3) {
            throw new BizException(400, "补记退款必须填写原因（不少于 3 个字）");
        }
        PayReconcileDiff diff = requireOpenDiff(diffId);
        if (!"REFUND_LONG".equals(diff.getDiffType())) {
            throw new BizException(400, "只有退款长款（渠道有退款、本地未成功）才能补记退款");
        }
        Map<String, Object> refund = payRefundService.confirmSuccessByOutRefundNo(diff.getOutTradeNo(), reason);
        markHandled(diff, "REFUND_CONFIRM", reason);
        writeActionLog(diff, "REFUND_CONFIRM", reason);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("handled", true);
        result.put("diffId", diff.getId());
        result.put("refund", refund);
        return result;
    }

    /**
     * 关批：OPEN 差异必须清零（规格 1.8.3）
     */
    public Map<String, Object> close(Long batchId) {
        PayReconcileBatch batch = batchMapper.selectById(batchId);
        if (batch == null || !Objects.equals(batch.getOrgId(), UserContext.orgId())) {
            throw new BizException(404, "对账批次不存在");
        }
        Long open = diffMapper.selectCount(new LambdaQueryWrapper<PayReconcileDiff>()
                .eq(PayReconcileDiff::getBatchId, batchId)
                .eq(PayReconcileDiff::getStatus, "OPEN"));
        if (open != null && open > 0) {
            throw new BizException(400, "还有 " + open + " 笔差异未处理，清零后才能关闭批次");
        }
        batchMapper.update(null, new LambdaUpdateWrapper<PayReconcileBatch>()
                .eq(PayReconcileBatch::getId, batchId)
                .set(PayReconcileBatch::getStatus, STATUS_CLOSED));
        return viewBatch(batchMapper.selectById(batchId));
    }

    // ==================== 查询 / 导出 ====================

    public List<Map<String, Object>> batches(Long orgId) {
        return batches(orgId, null);
    }

    /** 批次列表：传 campusId 只看该校区，不传看全部校区 */
    public List<Map<String, Object>> batches(Long orgId, Long campusId) {
        LambdaQueryWrapper<PayReconcileBatch> query = new LambdaQueryWrapper<PayReconcileBatch>()
                .eq(PayReconcileBatch::getOrgId, orgId)
                .orderByDesc(PayReconcileBatch::getBillDate)
                .orderByDesc(PayReconcileBatch::getId);
        if (campusId != null) {
            query.eq(PayReconcileBatch::getCampusId, campusId);
        }
        List<PayReconcileBatch> rows = batchMapper.selectList(query);
        List<Map<String, Object>> items = new ArrayList<>();
        rows.forEach(row -> items.add(viewBatch(row)));
        return items;
    }

    public List<Map<String, Object>> diffs(Long orgId, Long batchId, String status) {
        return diffs(orgId, null, batchId, status);
    }

    public List<Map<String, Object>> diffs(Long orgId, Long campusId, Long batchId, String status) {
        LambdaQueryWrapper<PayReconcileDiff> query = new LambdaQueryWrapper<PayReconcileDiff>()
                .eq(PayReconcileDiff::getOrgId, orgId)
                .orderByDesc(PayReconcileDiff::getId);
        if (campusId != null) {
            query.eq(PayReconcileDiff::getCampusId, campusId);
        }
        if (batchId != null) {
            query.eq(PayReconcileDiff::getBatchId, batchId);
        }
        if (status != null && !status.isBlank()) {
            query.eq(PayReconcileDiff::getStatus, status.trim().toUpperCase());
        }
        List<Map<String, Object>> items = new ArrayList<>();
        for (PayReconcileDiff diff : diffMapper.selectList(query.last("limit 500"))) {
            items.add(viewDiff(diff));
        }
        return items;
    }

    /**
     * 差异 CSV 导出：财务留档用，字段与页面一致（含校区与商户号）
     */
    public String exportCsv(Long orgId, Long batchId) {
        return exportCsv(orgId, null, batchId);
    }

    public String exportCsv(Long orgId, Long campusId, Long batchId) {
        StringBuilder sb = new StringBuilder("校区,商户号,差异类型,商户单号,微信单号,订单ID,微信金额,本地金额,状态,处理方式,备注,创建时间\n");
        for (Map<String, Object> item : diffs(orgId, campusId, batchId, null)) {
            sb.append(csv(item.get("campusName"))).append(',')
                    .append(csv(item.get("mchId"))).append(',')
                    .append(csv(item.get("diffType"))).append(',')
                    .append(csv(item.get("outTradeNo"))).append(',')
                    .append(csv(item.get("transactionId"))).append(',')
                    .append(csv(item.get("orderId"))).append(',')
                    .append(csv(item.get("wechatAmount"))).append(',')
                    .append(csv(item.get("localAmount"))).append(',')
                    .append(csv(item.get("status"))).append(',')
                    .append(csv(item.get("handleType"))).append(',')
                    .append(csv(item.get("remark"))).append(',')
                    .append(csv(item.get("createdAt"))).append('\n');
        }
        return sb.toString();
    }

    private Map<String, Object> viewBatch(PayReconcileBatch batch) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", batch.getId());
        view.put("campusId", batch.getCampusId());
        view.put("campusName", payConfigService.campusLabel(batch.getOrgId(), batch.getCampusId()));
        view.put("mchId", batch.getMchId());
        view.put("billDate", batch.getBillDate());
        view.put("billType", batch.getBillType());
        view.put("totalCount", batch.getTotalCount());
        view.put("totalAmount", nz(batch.getTotalAmount()));
        view.put("localCount", batch.getLocalCount());
        view.put("diffCount", batch.getDiffCount());
        view.put("status", batch.getStatus());
        view.put("statusLabel", switch (batch.getStatus() == null ? "" : batch.getStatus()) {
            case STATUS_DOWNLOADED -> "已下载";
            case STATUS_PARSED -> "已解析";
            case STATUS_CLOSED -> "已关闭";
            case STATUS_FAILED -> "失败";
            default -> batch.getStatus();
        });
        view.put("createdAt", batch.getCreatedAt());
        return view;
    }

    private Map<String, Object> viewDiff(PayReconcileDiff diff) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", diff.getId());
        view.put("batchId", diff.getBatchId());
        view.put("campusId", diff.getCampusId());
        view.put("campusName", payConfigService.campusLabel(diff.getOrgId(), diff.getCampusId()));
        view.put("mchId", diff.getMchId());
        view.put("diffType", diff.getDiffType());
        view.put("diffTypeLabel", diffTypeLabel(diff.getDiffType()));
        view.put("outTradeNo", diff.getOutTradeNo());
        view.put("transactionId", diff.getTransactionId());
        view.put("orderId", diff.getOrderId());
        view.put("orderNo", orderNo(diff.getOrderId()));
        view.put("wechatAmount", diff.getWechatAmount());
        view.put("localAmount", diff.getLocalAmount());
        view.put("status", diff.getStatus());
        view.put("handleType", diff.getHandleType());
        view.put("remark", diff.getRemark());
        view.put("handledAt", diff.getHandledAt());
        view.put("createdAt", diff.getCreatedAt());
        return view;
    }

    private static String diffTypeLabel(String type) {
        return switch (type == null ? "" : type) {
            case "LONG" -> "长款";
            case "SHORT" -> "短款";
            case "ONE_SIDE" -> "单边账";
            case "AMOUNT" -> "金额不符";
            case "FEE" -> "手续费差异";
            case "REFUND_LONG" -> "退款长款";
            case "REFUND_SHORT" -> "退款短款";
            case "REFUND_AMOUNT" -> "退款金额不符";
            case "REFUND_ONE_SIDE" -> "退款单边账";
            default -> type;
        };
    }

    private String orderNo(Long orderId) {
        if (orderId == null) {
            return null;
        }
        EduOrder order = orderMapper.selectById(orderId);
        return order == null ? null : order.getOrderNo();
    }

    // ==================== 内部工具 ====================

    private PayReconcileDiff requireOpenDiff(Long diffId) {
        PayReconcileDiff diff = diffId == null ? null : diffMapper.selectById(diffId);
        if (diff == null || !Objects.equals(diff.getOrgId(), UserContext.orgId())) {
            throw new BizException(404, "差异记录不存在");
        }
        if (!"OPEN".equals(diff.getStatus())) {
            throw new BizException(400, "该差异已处理，不能重复操作");
        }
        return diff;
    }

    private void markHandled(PayReconcileDiff diff, String handleType, String remark) {
        diffMapper.update(null, new LambdaUpdateWrapper<PayReconcileDiff>()
                .eq(PayReconcileDiff::getId, diff.getId())
                .eq(PayReconcileDiff::getStatus, "OPEN")
                .set(PayReconcileDiff::getStatus, "IGNORE".equals(handleType) ? "IGNORED" : "HANDLED")
                .set(PayReconcileDiff::getHandleType, handleType)
                .set(PayReconcileDiff::getHandleBy, UserContext.userId())
                .set(PayReconcileDiff::getHandledAt, LocalDateTime.now())
                .set(PayReconcileDiff::getRemark,
                        remark != null && remark.length() > 200 ? remark.substring(0, 200) : remark));
        Long open = diffMapper.selectCount(new LambdaQueryWrapper<PayReconcileDiff>()
                .eq(PayReconcileDiff::getBatchId, diff.getBatchId())
                .eq(PayReconcileDiff::getStatus, "OPEN"));
        batchMapper.update(null, new LambdaUpdateWrapper<PayReconcileBatch>()
                .eq(PayReconcileBatch::getId, diff.getBatchId())
                .set(PayReconcileBatch::getDiffCount, open == null ? 0 : open));
        todoService.closePendingByRef(diff.getOrgId(), "PAY_RECONCILE_ITEM", "PAY_DIFF",
                diff.getId(), UserContext.userId());
    }

    /**
     * 补单 / 冲正写动作日志（动作编码 pay.reconcile），便于审计追责
     */
    private void writeActionLog(PayReconcileDiff diff, String handleType, String reason) {
        try {
            String role = UserContext.get().role();
            jdbcTemplate.update("INSERT INTO sys_action_log (org_id, user_id, role, action_code, target_type, "
                            + "target_id, allowed, reason, detail_json, ip, created_at) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                    diff.getOrgId(), UserContext.userId(), role == null ? "" : role, "pay.reconcile",
                    "PAY_DIFF", diff.getId(), 1, clip(reason, 200),
                    "{\"handleType\":\"" + handleType + "\",\"diffType\":\"" + diff.getDiffType()
                            + "\",\"outTradeNo\":\"" + diff.getOutTradeNo() + "\"}", null, LocalDateTime.now());
        } catch (Exception e) {
            log.warn("pay reconcile action log failed: {}", e.getMessage());
        }
    }

    private void shopSeatServiceRelease(EduOrder order) {
        try {
            jdbcTemplate.update("UPDATE edu_shop_seat SET status = 'FREE', order_id = NULL, student_id = NULL, "
                    + "lock_expire_at = NULL, updated_at = CURRENT_TIMESTAMP WHERE order_id = ?", order.getId());
        } catch (Exception e) {
            log.warn("reconcile reverse release seat failed order={}: {}", order.getId(), e.getMessage());
        }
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

    private static String mockKey(Long orgId, Long campusId, LocalDate date) {
        return orgId + "|" + PayConfigService.normalizeCampus(campusId) + "|" + date;
    }

    /** mock：注入一条「微信侧才有的」账单行（仅本地测试） */
    public void injectMockBillRow(Long orgId, Long campusId, LocalDate date, BillRow row) {
        MOCK_ROWS.computeIfAbsent(mockKey(orgId, campusId, date), key -> new ArrayList<>()).add(row);
    }

    /** 兼容旧签名：默认总部校区 */
    public void injectMockBillRow(Long orgId, LocalDate date, BillRow row) {
        injectMockBillRow(orgId, PayConfigService.HQ_CAMPUS_ID, date, row);
    }

    private static String cell(String[] cells, Map<String, Integer> index, String column) {
        Integer at = index.get(column);
        if (at == null || at >= cells.length) {
            return "";
        }
        return cells[at].replace("`", "").trim();
    }

    private static BigDecimal money(String text) {
        if (text == null || text.isBlank()) {
            return BigDecimal.ZERO;
        }
        try {
            return new BigDecimal(text.replace("¥", "").replace(",", "").trim());
        } catch (Exception e) {
            return BigDecimal.ZERO;
        }
    }

    private static BigDecimal nz(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    private static int nz(Integer value) {
        return value == null ? 0 : value;
    }

    private static String csv(Object value) {
        if (value == null) {
            return "";
        }
        String text = String.valueOf(value);
        return text.contains(",") || text.contains("\"") || text.contains("\n")
                ? "\"" + text.replace("\"", "\"\"") + "\"" : text;
    }

    private static String clip(String text, int max) {
        if (text == null) {
            return null;
        }
        return text.length() <= max ? text : text.substring(0, max);
    }

    /** 供日结定时任务读取：最近一个可对账日期（T-1） */
    public LocalDate yesterday() {
        return LocalDate.now().minusDays(1);
    }

    /** 供看板展示：存在未处理差异的批次数 */
    public long openDiffCount(Long orgId) {
        return openDiffCount(orgId, null);
    }

    public long openDiffCount(Long orgId, Long campusId) {
        LambdaQueryWrapper<PayReconcileDiff> query = new LambdaQueryWrapper<PayReconcileDiff>()
                .eq(PayReconcileDiff::getOrgId, orgId).eq(PayReconcileDiff::getStatus, "OPEN");
        if (campusId != null) {
            query.eq(PayReconcileDiff::getCampusId, campusId);
        }
        Long count = diffMapper.selectCount(query);
        return count == null ? 0 : count;
    }

    /** 账单金额展示保留 2 位（导出与页面同一口径） */
    public static BigDecimal scale(BigDecimal value) {
        return nz(value).setScale(2, RoundingMode.HALF_UP);
    }
}
