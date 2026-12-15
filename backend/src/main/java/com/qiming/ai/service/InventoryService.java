package com.qiming.ai.service;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.qiming.ai.common.BizException;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.entity.Campus;
import com.qiming.ai.entity.InventoryItem;
import com.qiming.ai.entity.InventoryRecord;
import com.qiming.ai.entity.InventoryTransfer;
import com.qiming.ai.entity.SysUser;
import com.qiming.ai.mapper.InventoryItemMapper;
import com.qiming.ai.mapper.InventoryRecordMapper;
import com.qiming.ai.mapper.InventoryTransferMapper;
import com.qiming.ai.mapper.SysUserMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 教具 / 物料库存：按校区建卡，出入库留流水，跨校区走调拨单（发货扣减、到货增加）
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class InventoryService {

    private final InventoryItemMapper itemMapper;
    private final InventoryRecordMapper recordMapper;
    private final InventoryTransferMapper transferMapper;
    private final SysUserMapper userMapper;
    private final CampusService campusService;
    private final ScopeService scopeService;

    /**
     * 物品表单：新增时 stock 生效，修改时忽略 stock（改库存必须走出入库）
     */
    public record ItemRequest(Long campusId, String name, String category, String unit,
                              Integer stock, Integer minStock, String remark) {
    }

    public List<Map<String, Object>> items(String keyword, Long campusId) {
        Long orgId = UserContext.orgId();
        LambdaQueryWrapper<InventoryItem> query = new LambdaQueryWrapper<InventoryItem>()
                .eq(InventoryItem::getOrgId, orgId)
                .eq(InventoryItem::getStatus, 1)
                .orderByAsc(InventoryItem::getCampusId)
                .orderByDesc(InventoryItem::getId);
        if (keyword != null && !keyword.isBlank()) {
            String word = keyword.trim();
            query.and(w -> w.like(InventoryItem::getName, word).or().like(InventoryItem::getCategory, word));
        }
        Long scopeCampus = scopeService.campusFilter();
        Long target = scopeCampus != null ? scopeCampus : campusId;
        if (target != null && target > 0) {
            query.eq(InventoryItem::getCampusId, target);
        }
        Map<Long, String> campusNames = campusNames(orgId);
        return itemMapper.selectList(query.last("limit 500")).stream()
                .map(item -> view(item, campusNames))
                .toList();
    }

    @Transactional
    public Map<String, Object> saveItem(Long id, ItemRequest request) {
        Long orgId = UserContext.orgId();
        if (request == null || request.name() == null || request.name().isBlank()) {
            throw new BizException("请填写物品名称");
        }
        InventoryItem item;
        if (id == null) {
            item = new InventoryItem();
            item.setOrgId(orgId);
            item.setCampusId(resolveCampus(orgId, request.campusId()));
            item.setStock(Math.max(nz(request.stock()), 0));
            item.setMinStock(Math.max(nz(request.minStock()), 0));
            item.setStatus(1);
            item.setCreatedAt(LocalDateTime.now());
        } else {
            // 编辑档案也使用行锁，避免 updateById 把并发入库后的 stock 旧值写回
            item = lockItem(id);
            checkCampus(item.getCampusId());
            if (request.campusId() != null && !Objects.equals(request.campusId(), item.getCampusId())) {
                // 有库存的物品换校区等于把库存搬走，应该走调拨，避免两个校区的账对不上
                if (nz(item.getStock()) > 0) {
                    throw new BizException("库存不为 0 的物品不能直接切换校区，请先调拨清零");
                }
                item.setCampusId(resolveCampus(orgId, request.campusId()));
            }
        }
        item.setName(request.name().trim());
        if (request.category() != null) {
            item.setCategory(request.category().trim());
        }
        if (request.unit() != null) {
            item.setUnit(request.unit().trim());
        }
        if (request.minStock() != null) {
            item.setMinStock(Math.max(request.minStock(), 0));
        }
        if (request.remark() != null) {
            item.setRemark(request.remark());
        }
        if (id == null) {
            itemMapper.insert(item);
        } else {
            itemMapper.updateById(item);
        }
        return view(item, campusNames(orgId));
    }

    @Transactional
    public void deleteItem(Long id) {
        InventoryItem item = lockItem(id);
        checkCampus(item.getCampusId());
        item.setStatus(0);
        itemMapper.updateById(item);
    }

    /**
     * 出入库：IN 入库、OUT 出库、ADJUST 盘点（直接把库存校正为 qty）
     */
    @Transactional
    public Map<String, Object> inOut(Long itemId, String type, Integer qty, String remark) {
        String kind = type == null ? "" : type.trim().toUpperCase();
        if (!List.of("IN", "OUT", "ADJUST").contains(kind)) {
            throw new BizException("出入库类型不合法");
        }
        if (qty == null || qty < 0 || (!"ADJUST".equals(kind) && qty <= 0)) {
            throw new BizException("ADJUST".equals(kind) ? "盘点后的库存不能小于 0" : "出入库数量必须大于 0");
        }
        InventoryItem item = lockItem(itemId);
        checkCampus(item.getCampusId());
        int before = nz(item.getStock());
        int after;
        if ("IN".equals(kind)) {
            after = before + qty;
        } else if ("OUT".equals(kind)) {
            if (qty > before) {
                throw new BizException("出库数量超过当前库存（" + before + "）");
            }
            after = before - qty;
        } else {
            after = qty;
        }
        item.setStock(after);
        itemMapper.updateById(item);
        writeRecord(item, kind, "ADJUST".equals(kind) ? Math.abs(after - before) : qty,
                before, after, "MANUAL", null, remark);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("itemId", item.getId());
        result.put("name", item.getName());
        result.put("type", kind);
        result.put("beforeStock", before);
        result.put("afterStock", after);
        result.put("stock", after);
        return result;
    }

    public List<Map<String, Object>> records(Long itemId, Integer limit) {
        Long orgId = UserContext.orgId();
        int size = limit == null || limit <= 0 ? 100 : Math.min(limit, 200);
        LambdaQueryWrapper<InventoryRecord> query = new LambdaQueryWrapper<InventoryRecord>()
                .eq(InventoryRecord::getOrgId, orgId)
                .orderByDesc(InventoryRecord::getId);
        if (itemId != null) {
            query.eq(InventoryRecord::getItemId, itemId);
        }
        Long scopeCampus = scopeService.campusFilter();
        if (scopeCampus != null) {
            query.eq(InventoryRecord::getCampusId, scopeCampus);
        }
        List<InventoryRecord> list = recordMapper.selectList(query.last("limit " + size));
        if (list.isEmpty()) {
            return List.of();
        }
        Map<Long, InventoryItem> items = itemMapper.selectList(new LambdaQueryWrapper<InventoryItem>()
                        .eq(InventoryItem::getOrgId, orgId)).stream()
                .collect(Collectors.toMap(InventoryItem::getId, Function.identity(), (a, b) -> a));
        Map<Long, SysUser> users = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getOrgId, orgId)).stream()
                .collect(Collectors.toMap(SysUser::getId, Function.identity(), (a, b) -> a));
        Map<Long, String> campusNames = campusNames(orgId);
        return list.stream().map(record -> {
            InventoryItem item = items.get(record.getItemId());
            SysUser operator = users.get(record.getOperatorId());
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("id", record.getId());
            view.put("itemId", record.getItemId());
            view.put("itemName", item == null ? "已删除物品" : item.getName());
            view.put("unit", item == null ? "" : item.getUnit());
            view.put("campusId", record.getCampusId());
            view.put("campusName", record.getCampusId() == null ? "总部"
                    : campusNames.getOrDefault(record.getCampusId(), "总部"));
            view.put("type", record.getType());
            view.put("qty", record.getQty());
            view.put("beforeStock", record.getBeforeStock());
            view.put("afterStock", record.getAfterStock());
            view.put("refType", record.getRefType());
            view.put("refId", record.getRefId());
            view.put("operatorId", record.getOperatorId());
            view.put("operatorName", operator == null ? "" : operator.getName());
            view.put("remark", record.getRemark());
            view.put("createdAt", record.getCreatedAt());
            return view;
        }).toList();
    }

    public List<Map<String, Object>> transfers(String status) {
        Long orgId = UserContext.orgId();
        LambdaQueryWrapper<InventoryTransfer> query = new LambdaQueryWrapper<InventoryTransfer>()
                .eq(InventoryTransfer::getOrgId, orgId)
                .orderByDesc(InventoryTransfer::getId);
        if (status != null && !status.isBlank() && !"ALL".equalsIgnoreCase(status)) {
            query.eq(InventoryTransfer::getStatus, status.trim().toUpperCase());
        }
        Long scopeCampus = scopeService.campusFilter();
        if (scopeCampus != null) {
            query.and(w -> w.eq(InventoryTransfer::getFromCampusId, scopeCampus)
                    .or().eq(InventoryTransfer::getToCampusId, scopeCampus));
        }
        List<InventoryTransfer> list = transferMapper.selectList(query.last("limit 200"));
        if (list.isEmpty()) {
            return List.of();
        }
        Map<Long, InventoryItem> items = itemMapper.selectList(new LambdaQueryWrapper<InventoryItem>()
                        .eq(InventoryItem::getOrgId, orgId)).stream()
                .collect(Collectors.toMap(InventoryItem::getId, Function.identity(), (a, b) -> a));
        Map<Long, SysUser> users = userMapper.selectList(new LambdaQueryWrapper<SysUser>()
                        .eq(SysUser::getOrgId, orgId)).stream()
                .collect(Collectors.toMap(SysUser::getId, Function.identity(), (a, b) -> a));
        Map<Long, String> campusNames = campusNames(orgId);
        return list.stream().map(transfer -> transferView(transfer, campusNames, items, users)).toList();
    }

    @Transactional
    public Map<String, Object> createTransfer(Long fromCampusId, Long toCampusId, Long itemId, Integer qty,
                                              String remark) {
        Long orgId = UserContext.orgId();
        if (fromCampusId == null || toCampusId == null) {
            throw new BizException("请选择调出与调入校区");
        }
        if (Objects.equals(fromCampusId, toCampusId)) {
            throw new BizException("调出与调入校区不能相同");
        }
        if (qty == null || qty <= 0) {
            throw new BizException("调拨数量必须大于 0");
        }
        if (!campusService.belongs(orgId, fromCampusId)) {
            throw new BizException("调出校区不存在");
        }
        if (!campusService.belongs(orgId, toCampusId)) {
            throw new BizException("调入校区不存在");
        }
        InventoryItem item = requireItem(itemId);
        if (!Objects.equals(item.getCampusId(), fromCampusId)) {
            throw new BizException("该物品不属于调出校区");
        }
        checkCampus(fromCampusId);
        if (nz(item.getStock()) < qty) {
            throw new BizException("调出校区库存不足（当前 " + nz(item.getStock()) + "）");
        }
        InventoryTransfer transfer = new InventoryTransfer();
        transfer.setOrgId(orgId);
        transfer.setFromCampusId(fromCampusId);
        transfer.setToCampusId(toCampusId);
        transfer.setItemId(item.getId());
        transfer.setQty(qty);
        transfer.setStatus("PENDING");
        transfer.setRemark(remark);
        transfer.setCreatedBy(UserContext.userId());
        transfer.setCreatedAt(LocalDateTime.now());
        transferMapper.insert(transfer);
        return transferView(transfer);
    }

    /**
     * 发货：扣减调出校区库存并记 TRANSFER_OUT，调入校区暂不增加，处于在途状态
     */
    @Transactional
    public Map<String, Object> shipTransfer(Long id) {
        InventoryTransfer transfer = requireTransfer(id);
        if ("SHIPPED".equals(transfer.getStatus())) {
            return transferView(transfer);
        }
        if (!"PENDING".equals(transfer.getStatus())) {
            throw new BizException("该调拨单已" + transferLabel(transfer.getStatus()) + "，不能发货");
        }
        InventoryItem item = lockItem(transfer.getItemId());
        int before = nz(item.getStock());
        int qty = nz(transfer.getQty());
        if (before < qty) {
            throw new BizException("调出校区库存不足（当前 " + before + "）");
        }
        int after = before - qty;
        item.setStock(after);
        itemMapper.updateById(item);
        writeRecord(item, "TRANSFER_OUT", qty, before, after, "TRANSFER", transfer.getId(), transfer.getRemark());
        transfer.setStatus("SHIPPED");
        transfer.setShippedAt(LocalDateTime.now());
        transferMapper.updateById(transfer);
        return transferView(transfer);
    }

    /**
     * 确认到货：增加调入校区库存并记 TRANSFER_IN；调入校区没有同名物品时自动补一张卡
     */
    @Transactional
    public Map<String, Object> confirmTransfer(Long id) {
        InventoryTransfer transfer = requireTransfer(id);
        if ("DONE".equals(transfer.getStatus())) {
            return transferView(transfer);
        }
        if (!"SHIPPED".equals(transfer.getStatus())) {
            throw new BizException("PENDING".equals(transfer.getStatus())
                    ? "调拨单还没发货，不能确认到货" : "该调拨单已取消，不能确认到货");
        }
        InventoryItem source = requireItem(transfer.getItemId());
        InventoryItem target = targetItem(source, transfer.getToCampusId());
        int before = nz(target.getStock());
        int qty = nz(transfer.getQty());
        int after = before + qty;
        target.setStock(after);
        itemMapper.updateById(target);
        writeRecord(target, "TRANSFER_IN", qty, before, after, "TRANSFER", transfer.getId(), transfer.getRemark());
        transfer.setStatus("DONE");
        transfer.setDoneAt(LocalDateTime.now());
        transferMapper.updateById(transfer);
        return transferView(transfer);
    }

    /**
     * 取消：只在待发货状态可撤；已发货的货已经出库，必须走确认到货或再发起反向调拨
     */
    @Transactional
    public Map<String, Object> cancelTransfer(Long id) {
        InventoryTransfer transfer = requireTransfer(id);
        if (!"PENDING".equals(transfer.getStatus())) {
            throw new BizException("已" + transferLabel(transfer.getStatus()) + "的调拨单不能取消");
        }
        transfer.setStatus("CANCELED");
        transferMapper.updateById(transfer);
        return transferView(transfer);
    }

    public Map<String, Object> stats() {
        Long orgId = UserContext.orgId();
        Long scopeCampus = scopeService.campusFilter();
        LambdaQueryWrapper<InventoryItem> itemQuery = new LambdaQueryWrapper<InventoryItem>()
                .eq(InventoryItem::getOrgId, orgId)
                .eq(InventoryItem::getStatus, 1);
        if (scopeCampus != null) {
            itemQuery.eq(InventoryItem::getCampusId, scopeCampus);
        }
        List<InventoryItem> items = itemMapper.selectList(itemQuery);
        long lowStock = items.stream().filter(item -> nz(item.getStock()) <= nz(item.getMinStock())).count();

        LambdaQueryWrapper<InventoryTransfer> transferQuery = new LambdaQueryWrapper<InventoryTransfer>()
                .eq(InventoryTransfer::getOrgId, orgId)
                .in(InventoryTransfer::getStatus, List.of("PENDING", "SHIPPED"));
        if (scopeCampus != null) {
            transferQuery.and(w -> w.eq(InventoryTransfer::getFromCampusId, scopeCampus)
                    .or().eq(InventoryTransfer::getToCampusId, scopeCampus));
        }
        Map<String, Object> stats = new LinkedHashMap<>();
        stats.put("itemCount", items.size());
        stats.put("lowStockCount", lowStock);
        stats.put("pendingTransferCount", transferMapper.selectCount(transferQuery));
        return stats;
    }

    /**
     * 调入校区的同名物品；没有就新建一张 0 库存的卡，保证收货有地方落账
     */
    private InventoryItem targetItem(InventoryItem source, Long campusId) {
        InventoryItem target = itemMapper.selectOne(new LambdaQueryWrapper<InventoryItem>()
                .eq(InventoryItem::getOrgId, source.getOrgId())
                .eq(InventoryItem::getCampusId, campusId)
                .eq(InventoryItem::getName, source.getName())
                .eq(InventoryItem::getStatus, 1)
                .last("limit 1"));
        if (target != null) {
            return lockItem(target.getId());
        }
        InventoryItem created = new InventoryItem();
        created.setOrgId(source.getOrgId());
        created.setCampusId(campusId);
        created.setName(source.getName());
        created.setCategory(source.getCategory());
        created.setUnit(source.getUnit());
        created.setStock(0);
        created.setMinStock(nz(source.getMinStock()));
        created.setRemark("调拨自动建档");
        created.setStatus(1);
        created.setCreatedAt(LocalDateTime.now());
        itemMapper.insert(created);
        return created;
    }

    private void writeRecord(InventoryItem item, String type, int qty, int before, int after,
                             String refType, Long refId, String remark) {
        InventoryRecord record = new InventoryRecord();
        record.setOrgId(item.getOrgId());
        record.setItemId(item.getId());
        record.setCampusId(item.getCampusId());
        record.setType(type);
        record.setQty(qty);
        record.setBeforeStock(before);
        record.setAfterStock(after);
        record.setRefType(refType);
        record.setRefId(refId);
        record.setOperatorId(UserContext.userId());
        record.setRemark(trimTo(remark, 200));
        record.setCreatedAt(LocalDateTime.now());
        recordMapper.insert(record);
    }

    private Map<String, Object> view(InventoryItem item, Map<Long, String> campusNames) {
        int stock = nz(item.getStock());
        int minStock = nz(item.getMinStock());
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", item.getId());
        view.put("campusId", item.getCampusId());
        view.put("campusName", campusName(campusNames, item.getCampusId()));
        view.put("name", item.getName());
        view.put("category", item.getCategory());
        view.put("unit", item.getUnit());
        view.put("stock", stock);
        view.put("minStock", minStock);
        view.put("lowStock", stock <= minStock);
        view.put("remark", item.getRemark());
        view.put("createdAt", item.getCreatedAt());
        return view;
    }

    private Map<String, Object> transferView(InventoryTransfer transfer) {
        InventoryItem item = transfer.getItemId() == null ? null : itemMapper.selectById(transfer.getItemId());
        SysUser creator = transfer.getCreatedBy() == null ? null : userMapper.selectById(transfer.getCreatedBy());
        Map<Long, InventoryItem> items = new LinkedHashMap<>();
        if (item != null) {
            items.put(item.getId(), item);
        }
        Map<Long, SysUser> users = new LinkedHashMap<>();
        if (creator != null) {
            users.put(creator.getId(), creator);
        }
        return transferView(transfer, campusNames(transfer.getOrgId()), items, users);
    }

    private Map<String, Object> transferView(InventoryTransfer transfer, Map<Long, String> campusNames,
                                             Map<Long, InventoryItem> items, Map<Long, SysUser> users) {
        InventoryItem item = items.get(transfer.getItemId());
        SysUser creator = users.get(transfer.getCreatedBy());
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", transfer.getId());
        view.put("fromCampusId", transfer.getFromCampusId());
        view.put("fromCampusName", campusName(campusNames, transfer.getFromCampusId()));
        view.put("toCampusId", transfer.getToCampusId());
        view.put("toCampusName", campusName(campusNames, transfer.getToCampusId()));
        view.put("itemId", transfer.getItemId());
        view.put("itemName", item == null ? "已删除物品" : item.getName());
        view.put("unit", item == null ? "" : item.getUnit());
        view.put("qty", transfer.getQty());
        view.put("status", transfer.getStatus());
        view.put("remark", transfer.getRemark());
        view.put("createdBy", transfer.getCreatedBy());
        view.put("creatorName", creator == null ? "" : creator.getName());
        view.put("createdAt", transfer.getCreatedAt());
        view.put("shippedAt", transfer.getShippedAt());
        view.put("doneAt", transfer.getDoneAt());
        return view;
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

    private Long resolveCampus(Long orgId, Long campusId) {
        if (campusId != null && campusId > 0) {
            if (!campusService.belongs(orgId, campusId)) {
                throw new BizException("校区不存在");
            }
            return campusId;
        }
        return campusService.currentCampusId();
    }

    private InventoryItem requireItem(Long id) {
        InventoryItem item = id == null ? null : itemMapper.selectById(id);
        if (item == null || !Objects.equals(item.getOrgId(), UserContext.orgId()) || nz(item.getStatus()) != 1) {
            throw new BizException("物品不存在");
        }
        return item;
    }

    /** 所有会写库存的入口统一锁物品行，流水 before/after 均取锁内值 */
    private InventoryItem lockItem(Long id) {
        Long orgId = UserContext.orgId();
        InventoryItem item = id == null ? null : itemMapper.selectOne(new LambdaQueryWrapper<InventoryItem>()
                .eq(InventoryItem::getId, id)
                .eq(InventoryItem::getOrgId, orgId)
                .last("FOR UPDATE"));
        if (item == null || nz(item.getStatus()) != 1) {
            throw new BizException("物品不存在");
        }
        return item;
    }

    private InventoryTransfer requireTransfer(Long id) {
        InventoryTransfer transfer = id == null ? null : transferMapper.selectById(id);
        if (transfer == null || !Objects.equals(transfer.getOrgId(), UserContext.orgId())) {
            throw new BizException("调拨单不存在");
        }
        return transfer;
    }

    /**
     * 校长切换校区后只看当前校区的库存；老师角色在现有数据权限里不按校区收窄
     */
    private void checkCampus(Long campusId) {
        Long scopeCampus = scopeService.campusFilter();
        if (scopeCampus != null && !Objects.equals(scopeCampus, campusId)) {
            throw new BizException(403, "该物品不在当前校区的库存里");
        }
    }

    private String transferLabel(String status) {
        return switch (status == null ? "" : status) {
            case "PENDING" -> "待发货";
            case "SHIPPED" -> "在途";
            case "DONE" -> "到货";
            case "CANCELED" -> "取消";
            default -> status;
        };
    }

    private String trimTo(String text, int max) {
        return text == null || text.length() <= max ? text : text.substring(0, max);
    }

    private int nz(Integer value) {
        return value == null ? 0 : value;
    }
}
