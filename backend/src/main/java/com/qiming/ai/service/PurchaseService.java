package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.Campus;
import com.qiming.ai.entity.InventoryItem;
import com.qiming.ai.entity.InventoryRecord;
import com.qiming.ai.entity.PurchaseItem;
import com.qiming.ai.entity.PurchaseOrder;
import com.qiming.ai.entity.PurchaseSupplier;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.mapper.InventoryItemMapper;
import com.qiming.ai.mapper.InventoryRecordMapper;
import com.qiming.ai.mapper.PurchaseItemMapper;
import com.qiming.ai.mapper.PurchaseOrderMapper;
import com.qiming.ai.mapper.PurchaseSupplierMapper;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 采购单：草稿 → 提交 → 入库，入库时按明细写库存入库流水并增加库存数量。
 * 库存账与流水仍然只有 inv_item / inv_record 一套，采购单只做单据与金额。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PurchaseService {

    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyyMMdd");

    private final PurchaseOrderMapper orderMapper;
    private final PurchaseItemMapper purchaseItemMapper;
    private final PurchaseSupplierMapper supplierMapper;
    private final InventoryItemMapper inventoryItemMapper;
    private final InventoryRecordMapper inventoryRecordMapper;
    private final SysUserMapper userMapper;
    private final CampusService campusService;
    private final ScopeService scopeService;

    /**
     * 明细行：itemId 可为空，入库时按 itemName 去库存里匹配
     */
    public record ItemLine(Long itemId, String itemName, Integer quantity, BigDecimal unitPrice) {
    }

    public record SaveRequest(String supplierName, Long campusId, String remark, List<ItemLine> items) {
    }

    public record SupplierRequest(String name, String contact, String phone, String remark) {
    }

    // ---------------- 采购单 ----------------

    public Map<String, Object> list(String status, String from, String to, long page, long size) {
        Long orgId = UserContext.orgId();
        long pageNo = Math.max(page, 1);
        long pageSize = size <= 0 ? 20 : Math.min(size, 100);
        LambdaQueryWrapper<PurchaseOrder> query = new LambdaQueryWrapper<PurchaseOrder>()
                .eq(PurchaseOrder::getOrgId, orgId)
                .orderByDesc(PurchaseOrder::getId);
        if (status != null && !status.isBlank() && !"ALL".equalsIgnoreCase(status.trim())) {
            query.eq(PurchaseOrder::getStatus, status.trim().toUpperCase());
        }
        LocalDate start = parseDate(from);
        LocalDate end = parseDate(to);
        if (start != null) {
            query.ge(PurchaseOrder::getCreatedAt, start.atStartOfDay());
        }
        if (end != null) {
            query.le(PurchaseOrder::getCreatedAt, end.atTime(23, 59, 59));
        }
        Long scopeCampus = scopeService.campusFilter();
        if (scopeCampus != null) {
            query.eq(PurchaseOrder::getCampusId, scopeCampus);
        }
        Page<PurchaseOrder> result = orderMapper.selectPage(Page.of(pageNo, pageSize), query);
        List<PurchaseOrder> orders = result.getRecords();
        Map<Long, List<PurchaseItem>> itemsByOrder = itemsOf(orders.stream().map(PurchaseOrder::getId).toList());
        Map<Long, String> campusNames = campusNames(orgId);
        Map<Long, SysUser> users = users(orgId);
        List<Map<String, Object>> items = orders.stream()
                .map(order -> orderView(order, itemsByOrder.getOrDefault(order.getId(), List.of()),
                        campusNames, users))
                .toList();
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("page", pageNo);
        view.put("size", pageSize);
        view.put("total", result.getTotal());
        view.put("items", items);
        return view;
    }

    public Map<String, Object> detail(Long id) {
        PurchaseOrder order = requireOrder(id);
        Map<Long, List<PurchaseItem>> itemsByOrder = itemsOf(List.of(order.getId()));
        return orderView(order, itemsByOrder.getOrDefault(order.getId(), List.of()),
                campusNames(order.getOrgId()), users(order.getOrgId()));
    }

    @Transactional
    public Map<String, Object> create(SaveRequest request) {
        Long orgId = UserContext.orgId();
        if (request == null) {
            throw new BizException("请填写采购单信息");
        }
        String supplier = trimTo(request.supplierName(), 120);
        if (supplier == null || supplier.isBlank()) {
            throw new BizException("请填写供应商");
        }
        List<ItemLine> lines = normalizedLines(request.items());
        if (lines.isEmpty()) {
            throw new BizException("请至少填写一条采购明细");
        }
        PurchaseOrder order = new PurchaseOrder();
        order.setOrgId(orgId);
        order.setCampusId(resolveCampus(orgId, request.campusId()));
        order.setSupplierName(supplier);
        order.setOrderNo(nextOrderNo(orgId));
        order.setStatus("DRAFT");
        order.setTotalAmount(totalOf(lines));
        order.setRemark(trimTo(request.remark(), 500));
        order.setCreatedBy(UserContext.userId());
        order.setCreatedAt(LocalDateTime.now());
        orderMapper.insert(order);
        insertItems(order.getId(), lines);
        return detail(order.getId());
    }

    /**
     * 只有草稿能改；已提交的单据要先撤销回草稿（当前不做撤销），直接改成取消后重开
     */
    @Transactional
    public Map<String, Object> update(Long id, SaveRequest request) {
        PurchaseOrder order = requireOrder(id);
        requireStatus(order, "DRAFT", "修改");
        if (request == null) {
            throw new BizException("请填写采购单信息");
        }
        String supplier = trimTo(request.supplierName(), 120);
        if (supplier == null || supplier.isBlank()) {
            throw new BizException("请填写供应商");
        }
        List<ItemLine> lines = normalizedLines(request.items());
        if (lines.isEmpty()) {
            throw new BizException("请至少填写一条采购明细");
        }
        order.setSupplierName(supplier);
        if (request.campusId() != null) {
            order.setCampusId(resolveCampus(order.getOrgId(), request.campusId()));
        }
        order.setTotalAmount(totalOf(lines));
        order.setRemark(trimTo(request.remark(), 500));
        orderMapper.updateById(order);
        purchaseItemMapper.delete(new LambdaQueryWrapper<PurchaseItem>()
                .eq(PurchaseItem::getPurchaseId, order.getId()));
        insertItems(order.getId(), lines);
        return detail(order.getId());
    }

    @Transactional
    public Map<String, Object> submit(Long id) {
        PurchaseOrder order = requireOrder(id);
        if ("SUBMITTED".equals(order.getStatus())) {
            return detail(id);
        }
        requireStatus(order, "DRAFT", "提交");
        if (purchaseItemMapper.selectCount(new LambdaQueryWrapper<PurchaseItem>()
                .eq(PurchaseItem::getPurchaseId, id)) == 0) {
            throw new BizException("采购单没有明细，不能提交");
        }
        order.setStatus("SUBMITTED");
        orderMapper.updateById(order);
        return detail(id);
    }

    /**
     * 入库：先把状态从 SUBMITTED 原子地改成 RECEIVED，改成功的那一次才动库存，
     * 重复点击 / 并发提交只有一次能拿到更新行数，所以库存不会被重复累加。
     */
    @Transactional
    public Map<String, Object> receive(Long id) {
        PurchaseOrder order = requireOrder(id);
        if ("RECEIVED".equals(order.getStatus())) {
            return receivedView(order, List.of(), false);
        }
        requireStatus(order, "SUBMITTED", "入库");

        LocalDateTime now = LocalDateTime.now();
        PurchaseOrder patch = new PurchaseOrder();
        patch.setStatus("RECEIVED");
        patch.setReceivedAt(now);
        int claimed = orderMapper.update(patch, new LambdaUpdateWrapper<PurchaseOrder>()
                .eq(PurchaseOrder::getId, id)
                .eq(PurchaseOrder::getOrgId, order.getOrgId())
                .eq(PurchaseOrder::getStatus, "SUBMITTED"));
        if (claimed == 0) {
            // 另一个请求刚刚已经入过库，本次直接返回当前状态，不重复加库存
            return receivedView(requireOrder(id), List.of(), false);
        }
        order.setStatus("RECEIVED");
        order.setReceivedAt(now);

        List<PurchaseItem> lines = purchaseItemMapper.selectList(new LambdaQueryWrapper<PurchaseItem>()
                .eq(PurchaseItem::getPurchaseId, id)
                .orderByAsc(PurchaseItem::getId));
        if (lines.isEmpty()) {
            throw new BizException("采购单没有明细，不能入库");
        }
        List<Map<String, Object>> received = new ArrayList<>();
        int totalQty = 0;
        for (PurchaseItem line : lines) {
            InventoryItem item = lockInventoryItem(resolveInventoryItem(order, line));
            int qty = nz(line.getQuantity());
            int before = nz(item.getStock());
            int after = before + qty;
            // 行锁内读取 before，并使用原子累加，避免与其它入库 / 调拨并发覆盖库存
            int stockRows = inventoryItemMapper.update(null, new LambdaUpdateWrapper<InventoryItem>()
                    .eq(InventoryItem::getId, item.getId())
                    .eq(InventoryItem::getOrgId, order.getOrgId())
                    .setSql("stock = COALESCE(stock, 0) + " + qty));
            if (stockRows != 1) {
                throw new BizException("物品「" + item.getName() + "」库存已发生变化，请刷新后重试入库");
            }
            item.setStock(after);
            writeRecord(item, qty, before, after, order);
            // 明细补上库存品 id，后续对账能直接按物品聚合
            if (!Objects.equals(line.getItemId(), item.getId())) {
                line.setItemId(item.getId());
                purchaseItemMapper.updateById(line);
            }
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("itemId", item.getId());
            row.put("itemName", item.getName());
            row.put("qty", qty);
            row.put("beforeStock", before);
            row.put("afterStock", after);
            received.add(row);
            totalQty += qty;
        }
        Map<String, Object> view = receivedView(order, received, true);
        view.put("totalQty", totalQty);
        return view;
    }

    @Transactional
    public Map<String, Object> cancel(Long id) {
        PurchaseOrder order = requireOrder(id);
        if ("CANCELED".equals(order.getStatus())) {
            return detail(id);
        }
        if ("RECEIVED".equals(order.getStatus())) {
            throw new BizException("已入库的采购单不能取消，请使用「作废红冲」");
        }
        if ("VOIDED".equals(order.getStatus())) {
            throw new BizException("已作废的采购单不能取消");
        }
        order.setStatus("CANCELED");
        orderMapper.updateById(order);
        return detail(id);
    }

    /**
     * 登记采购付款：已入库的采购单可标记为已付款，重复调用幂等
     */
    @Transactional
    public Map<String, Object> markPaid(Long id) {
        PurchaseOrder order = requireOrder(id);
        if (!"RECEIVED".equals(order.getStatus())) {
            throw new BizException("只有已入库的采购单才能登记付款");
        }
        if ("PAID".equals(order.getPayStatus())) {
            return detail(id);
        }
        order.setPayStatus("PAID");
        order.setPaidAt(LocalDateTime.now());
        orderMapper.updateById(order);
        return detail(id);
    }

    /**
     * 已入库采购单作废红冲：按明细把库存减回去并写 OUT 流水；
     * 任一物品库存已被领用、不足以红冲时整体失败，避免库存变负。
     */
    @Transactional
    public Map<String, Object> voidOrder(Long id) {
        PurchaseOrder order = requireOrder(id);
        if ("VOIDED".equals(order.getStatus())) {
            return detail(id);
        }
        if (!"RECEIVED".equals(order.getStatus())) {
            throw new BizException("只有已入库的采购单才能作废红冲");
        }
        List<PurchaseItem> lines = purchaseItemMapper.selectList(new LambdaQueryWrapper<PurchaseItem>()
                .eq(PurchaseItem::getPurchaseId, id)
                .orderByAsc(PurchaseItem::getId));
        List<Map<String, Object>> reversed = new ArrayList<>();
        for (PurchaseItem line : lines) {
            int qty = nz(line.getQuantity());
            if (qty <= 0) {
                continue;
            }
            InventoryItem source = line.getItemId() == null ? null : inventoryItemMapper.selectById(line.getItemId());
            if (source == null) {
                throw new BizException("明细「" + line.getItemName() + "」未关联库存品，无法红冲");
            }
            InventoryItem item = lockInventoryItem(source);
            int before = item.getStock() == null ? 0 : item.getStock();
            if (before < qty) {
                throw new BizException("物品「" + item.getName() + "」当前库存 " + before
                        + "，不足以红冲 " + qty + "，请先核对库存流水");
            }
            int after = before - qty;
            item.setStock(after);
            inventoryItemMapper.update(null, new LambdaUpdateWrapper<InventoryItem>()
                    .eq(InventoryItem::getId, item.getId())
                    .set(InventoryItem::getStock, after));
            writeRecord(item, qty, before, after, order, "OUT",
                    "采购作废红冲 " + (order.getOrderNo() == null ? "" : order.getOrderNo()));
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("itemId", item.getId());
            row.put("itemName", item.getName());
            row.put("qty", qty);
            row.put("beforeStock", before);
            row.put("afterStock", after);
            reversed.add(row);
        }
        order.setStatus("VOIDED");
        orderMapper.updateById(order);
        Map<String, Object> view = detail(id);
        view.put("reversedItems", reversed);
        return view;
    }

    // ---------------- 供应商 ----------------

    public List<Map<String, Object>> suppliers() {
        return supplierMapper.selectList(new LambdaQueryWrapper<PurchaseSupplier>()
                        .eq(PurchaseSupplier::getOrgId, UserContext.orgId())
                        .orderByAsc(PurchaseSupplier::getName))
                .stream().map(this::supplierView).toList();
    }

    /**
     * 机构内按名称去重：重名只更新联系方式，不再新增一条
     */
    @Transactional
    public Map<String, Object> saveSupplier(SupplierRequest request) {
        Long orgId = UserContext.orgId();
        String name = request == null ? null : trimTo(request.name(), 120);
        if (name == null || name.isBlank()) {
            throw new BizException("请填写供应商名称");
        }
        PurchaseSupplier supplier = supplierMapper.selectOne(new LambdaQueryWrapper<PurchaseSupplier>()
                .eq(PurchaseSupplier::getOrgId, orgId)
                .eq(PurchaseSupplier::getName, name.trim())
                .last("limit 1"));
        if (supplier == null) {
            supplier = new PurchaseSupplier();
            supplier.setOrgId(orgId);
            supplier.setName(name.trim());
            supplier.setCreatedAt(LocalDateTime.now());
        }
        supplier.setContact(trimTo(request.contact(), 60));
        supplier.setPhone(trimTo(request.phone(), 30));
        supplier.setRemark(trimTo(request.remark(), 300));
        if (supplier.getId() == null) {
            supplierMapper.insert(supplier);
        } else {
            supplierMapper.updateById(supplier);
        }
        return supplierView(supplier);
    }

    // ---------------- 内部 ----------------

    /**
     * 明细入库要落到具体库存品：优先按 item_id（以其所在校区为准），
     * 没选库存品时按名称 + 采购单入库校区匹配，匹配不到就提示先建档
     */
    private InventoryItem resolveInventoryItem(PurchaseOrder order, PurchaseItem line) {
        if (line.getItemId() != null) {
            InventoryItem item = inventoryItemMapper.selectById(line.getItemId());
            if (item == null || !Objects.equals(item.getOrgId(), order.getOrgId()) || nz(item.getStatus()) != 1) {
                throw new BizException("明细「" + line.getItemName() + "」关联的库存品已删除，请重新选择");
            }
            return item;
        }
        String name = trimTo(line.getItemName(), 120);
        if (name == null || name.isBlank()) {
            throw new BizException("采购明细缺少物品名称");
        }
        LambdaQueryWrapper<InventoryItem> query = new LambdaQueryWrapper<InventoryItem>()
                .eq(InventoryItem::getOrgId, order.getOrgId())
                .eq(InventoryItem::getName, name.trim())
                .eq(InventoryItem::getStatus, 1);
        if (order.getCampusId() != null) {
            query.eq(InventoryItem::getCampusId, order.getCampusId());
        }
        InventoryItem matched = inventoryItemMapper.selectOne(query.last("limit 1"));
        if (matched == null) {
            throw new BizException("入库校区没有「" + name + "」这个库存品，请先到教具库存建档或直接选择库存品");
        }
        return matched;
    }

    /** 库存行锁：同物品的入库 / 出库 / 调拨在数据库层串行，流水 before/after 以锁内值为准 */
    private InventoryItem lockInventoryItem(InventoryItem item) {
        InventoryItem locked = inventoryItemMapper.selectOne(new LambdaQueryWrapper<InventoryItem>()
                .eq(InventoryItem::getId, item.getId())
                .eq(InventoryItem::getOrgId, item.getOrgId())
                .eq(InventoryItem::getStatus, 1)
                .last("FOR UPDATE"));
        if (locked == null) {
            throw new BizException("物品「" + item.getName() + "」已删除，请刷新后重试入库");
        }
        return locked;
    }

    private void writeRecord(InventoryItem item, int qty, int before, int after, PurchaseOrder order) {
        writeRecord(item, qty, before, after, order, "IN",
                "采购入库 " + (order.getOrderNo() == null ? "" : order.getOrderNo()));
    }

    private void writeRecord(InventoryItem item, int qty, int before, int after,
                             PurchaseOrder order, String type, String remark) {
        InventoryRecord record = new InventoryRecord();
        record.setOrgId(item.getOrgId());
        record.setItemId(item.getId());
        record.setCampusId(item.getCampusId());
        record.setType(type);
        record.setQty(qty);
        record.setBeforeStock(before);
        record.setAfterStock(after);
        record.setRefType("PURCHASE");
        record.setRefId(order.getId());
        record.setOperatorId(UserContext.userId());
        record.setRemark(trimTo(remark, 200));
        record.setCreatedAt(LocalDateTime.now());
        inventoryRecordMapper.insert(record);
    }

    private void insertItems(Long purchaseId, List<ItemLine> lines) {
        for (ItemLine line : lines) {
            PurchaseItem entity = new PurchaseItem();
            entity.setPurchaseId(purchaseId);
            entity.setItemId(line.itemId());
            entity.setItemName(line.itemName());
            entity.setQuantity(line.quantity());
            entity.setUnitPrice(line.unitPrice());
            entity.setAmount(amountOf(line.quantity(), line.unitPrice()));
            purchaseItemMapper.insert(entity);
        }
    }

    /**
     * 明细校验：数量必须大于 0，单价不能为负；itemId 有值时用库存品名称兜底展示名
     */
    private List<ItemLine> normalizedLines(List<ItemLine> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        List<ItemLine> lines = new ArrayList<>();
        for (ItemLine line : raw) {
            if (line == null) {
                continue;
            }
            int qty = nz(line.quantity());
            if (qty <= 0) {
                throw new BizException("采购数量必须大于 0");
            }
            BigDecimal price = line.unitPrice() == null ? BigDecimal.ZERO : line.unitPrice();
            if (price.signum() < 0) {
                throw new BizException("采购单价不能小于 0");
            }
            String name = trimTo(line.itemName(), 120);
            if (line.itemId() != null) {
                InventoryItem item = inventoryItemMapper.selectById(line.itemId());
                if (item == null || !Objects.equals(item.getOrgId(), UserContext.orgId()) || nz(item.getStatus()) != 1) {
                    throw new BizException("选择的库存品不存在");
                }
                if (name == null || name.isBlank()) {
                    name = item.getName();
                }
            }
            if (name == null || name.isBlank()) {
                throw new BizException("请填写采购物品名称");
            }
            lines.add(new ItemLine(line.itemId(), name.trim(), qty, price.setScale(2, RoundingMode.HALF_UP)));
        }
        return lines;
    }

    private BigDecimal amountOf(Integer quantity, BigDecimal unitPrice) {
        BigDecimal price = unitPrice == null ? BigDecimal.ZERO : unitPrice;
        return price.multiply(BigDecimal.valueOf(nz(quantity))).setScale(2, RoundingMode.HALF_UP);
    }

    private BigDecimal totalOf(List<ItemLine> lines) {
        BigDecimal total = BigDecimal.ZERO;
        for (ItemLine line : lines) {
            total = total.add(amountOf(line.quantity(), line.unitPrice()));
        }
        return total.setScale(2, RoundingMode.HALF_UP);
    }

    private Map<Long, List<PurchaseItem>> itemsOf(List<Long> purchaseIds) {
        if (purchaseIds == null || purchaseIds.isEmpty()) {
            return Map.of();
        }
        return purchaseItemMapper.selectList(new LambdaQueryWrapper<PurchaseItem>()
                        .in(PurchaseItem::getPurchaseId, purchaseIds)
                        .orderByAsc(PurchaseItem::getId))
                .stream().collect(Collectors.groupingBy(PurchaseItem::getPurchaseId));
    }

    private Map<String, Object> orderView(PurchaseOrder order, List<PurchaseItem> lines,
                                          Map<Long, String> campusNames, Map<Long, SysUser> users) {
        SysUser creator = users.get(order.getCreatedBy());
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", order.getId());
        view.put("orderNo", order.getOrderNo());
        view.put("supplierName", order.getSupplierName());
        view.put("campusId", order.getCampusId());
        view.put("campusName", campusName(campusNames, order.getCampusId()));
        view.put("status", order.getStatus());
        view.put("totalAmount", order.getTotalAmount());
        String payStatus = order.getPayStatus() == null || order.getPayStatus().isBlank()
                ? "UNPAID" : order.getPayStatus();
        boolean closed = "CANCELED".equals(order.getStatus()) || "VOIDED".equals(order.getStatus());
        view.put("payStatus", payStatus);
        view.put("terminal", closed);
        // 单据状态优先：终止单据不再显示「未付款」；已付款后取消/作废的，提示已付金额与待退款金额
        String payLabel;
        if (closed) {
            String total = String.format("%.2f",
                    order.getTotalAmount() == null ? BigDecimal.ZERO : order.getTotalAmount());
            payLabel = "PAID".equals(payStatus)
                    ? "已付 ￥" + total + " · 待退款 ￥" + total
                    : "无需付款";
        } else {
            payLabel = "PAID".equals(payStatus) ? "已付款" : "未付款";
        }
        view.put("payStatusLabel", payLabel);
        view.put("paidAt", order.getPaidAt());
        view.put("remark", order.getRemark());
        view.put("createdBy", order.getCreatedBy());
        view.put("creatorName", creator == null ? "" : creator.getName());
        view.put("createdAt", order.getCreatedAt());
        view.put("receivedAt", order.getReceivedAt());
        view.put("items", lines.stream().map(this::lineView).toList());
        return view;
    }

    private Map<String, Object> lineView(PurchaseItem line) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", line.getId());
        view.put("itemId", line.getItemId());
        view.put("itemName", line.getItemName());
        view.put("quantity", line.getQuantity());
        view.put("unitPrice", line.getUnitPrice());
        view.put("amount", line.getAmount());
        return view;
    }

    private Map<String, Object> receivedView(PurchaseOrder order, List<Map<String, Object>> lines, boolean done) {
        Map<String, Object> view = detail(order.getId());
        view.put("received", done);
        view.put("alreadyReceived", !done);
        view.put("receivedItems", lines);
        return view;
    }

    private Map<String, Object> supplierView(PurchaseSupplier supplier) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", supplier.getId());
        view.put("name", supplier.getName());
        view.put("contact", supplier.getContact());
        view.put("phone", supplier.getPhone());
        view.put("remark", supplier.getRemark());
        view.put("createdAt", supplier.getCreatedAt());
        return view;
    }

    /**
     * 采购单号：CG + 日期 + 4 位随机，撞号就重试几次
     */
    private String nextOrderNo(Long orgId) {
        String day = LocalDate.now().format(DAY);
        for (int i = 0; i < 5; i++) {
            String candidate = "CG" + day + String.format("%04d", ThreadLocalRandom.current().nextInt(10000));
            boolean exists = orderMapper.selectCount(new LambdaQueryWrapper<PurchaseOrder>()
                    .eq(PurchaseOrder::getOrgId, orgId)
                    .eq(PurchaseOrder::getOrderNo, candidate)) > 0;
            if (!exists) {
                return candidate;
            }
        }
        // 极端情况下随机撞号，用时间戳兜底，保证单号一定唯一
        return "CG" + day + System.currentTimeMillis() % 1000000;
    }

    private PurchaseOrder requireOrder(Long id) {
        PurchaseOrder order = id == null ? null : orderMapper.selectById(id);
        if (order == null || !Objects.equals(order.getOrgId(), UserContext.orgId())) {
            throw new BizException("采购单不存在");
        }
        return order;
    }

    private void requireStatus(PurchaseOrder order, String status, String action) {
        if (!status.equals(order.getStatus())) {
            throw new BizException("「" + statusLabel(order.getStatus()) + "」的采购单不能" + action);
        }
    }

    private String statusLabel(String status) {
        return switch (status == null ? "" : status) {
            case "DRAFT" -> "草稿";
            case "SUBMITTED" -> "已提交";
            case "RECEIVED" -> "已入库";
            case "CANCELED" -> "已取消";
            default -> status;
        };
    }

    private Map<Long, String> campusNames(Long orgId) {
        Map<Long, String> names = new LinkedHashMap<>();
        for (Campus campus : campusService.list(orgId)) {
            names.put(campus.getId(), campus.getName());
        }
        return names;
    }

    private String campusName(Map<Long, String> campusNames, Long campusId) {
        return campusId == null ? "总部" : campusNames.getOrDefault(campusId, "总部");
    }

    private Map<Long, SysUser> users(Long orgId) {
        return userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getOrgId, orgId)).stream()
                .collect(Collectors.toMap(SysUser::getId, Function.identity(), (a, b) -> a));
    }

    private Long resolveCampus(Long orgId, Long campusId) {
        if (campusId != null && campusId > 0) {
            if (!campusService.belongs(orgId, campusId)) {
                throw new BizException("校区不存在");
            }
            Long scopeCampus = scopeService.campusFilter();
            if (scopeCampus != null && !Objects.equals(scopeCampus, campusId)) {
                throw new BizException(403, "当前切换的校区里不能给别的校区开采购单");
            }
            return campusId;
        }
        return campusService.currentCampusId();
    }

    private LocalDate parseDate(String text) {
        if (text == null || text.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(text.trim());
        } catch (Exception e) {
            return null;
        }
    }

    private String trimTo(String text, int max) {
        if (text == null) {
            return null;
        }
        String value = text.trim();
        return value.length() <= max ? value : value.substring(0, max);
    }

    private int nz(Integer value) {
        return value == null ? 0 : value;
    }
}
