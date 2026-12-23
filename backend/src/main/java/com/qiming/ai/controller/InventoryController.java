package com.qiming.ai.controller;

import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.service.InventoryService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 教具 / 物料库存：按校区建卡、出入库、跨校区调拨
 */
@RestController
@RequestMapping("/api/inventory")
@RequiredArgsConstructor
public class InventoryController {

    private final InventoryService inventoryService;
    private final ScopeService scopeService;

    @GetMapping("/items")
    public Result<List<Map<String, Object>>> items(@RequestParam(required = false) String keyword,
                                                   @RequestParam(required = false) Long campusId) {
        requireView();
        return Result.ok(inventoryService.items(keyword, campusId));
    }

    @PostMapping("/items")
    public Result<Map<String, Object>> createItem(@RequestBody InventoryService.ItemRequest request) {
        requireItemWrite();
        return Result.ok(inventoryService.saveItem(null, request));
    }

    @PutMapping("/items/{id}")
    public Result<Map<String, Object>> updateItem(@PathVariable Long id,
                                                  @RequestBody InventoryService.ItemRequest request) {
        requireItemWrite();
        return Result.ok(inventoryService.saveItem(id, request));
    }

    @DeleteMapping("/items/{id}")
    public Result<Void> deleteItem(@PathVariable Long id) {
        requireTransfer();
        inventoryService.deleteItem(id);
        return Result.ok();
    }

    public record InOutRequest(String type, Integer qty, String remark) {
    }

    @PostMapping("/items/{id}/in-out")
    public Result<Map<String, Object>> inOut(@PathVariable Long id, @RequestBody InOutRequest request) {
        requireItemWrite();
        return Result.ok(inventoryService.inOut(id, request.type(), request.qty(), request.remark()));
    }

    @GetMapping("/records")
    public Result<List<Map<String, Object>>> records(@RequestParam(required = false) Long itemId,
                                                     @RequestParam(required = false) Integer limit) {
        requireView();
        return Result.ok(inventoryService.records(itemId, limit));
    }

    @GetMapping("/transfers")
    public Result<List<Map<String, Object>>> transfers(@RequestParam(required = false) String status) {
        requireView();
        return Result.ok(inventoryService.transfers(status));
    }

    public record TransferRequest(Long fromCampusId, Long toCampusId, Long itemId, Integer qty, String remark) {
    }

    @PostMapping("/transfers")
    public Result<Map<String, Object>> createTransfer(@RequestBody TransferRequest request) {
        requireTransfer();
        return Result.ok(inventoryService.createTransfer(request.fromCampusId(), request.toCampusId(),
                request.itemId(), request.qty(), request.remark()));
    }

    @PostMapping("/transfers/{id}/ship")
    public Result<Map<String, Object>> shipTransfer(@PathVariable Long id) {
        requireTransfer();
        return Result.ok(inventoryService.shipTransfer(id));
    }

    @PostMapping("/transfers/{id}/done")
    public Result<Map<String, Object>> doneTransfer(@PathVariable Long id) {
        requireTransfer();
        return Result.ok(inventoryService.confirmTransfer(id));
    }

    @PostMapping("/transfers/{id}/cancel")
    public Result<Map<String, Object>> cancelTransfer(@PathVariable Long id) {
        requireTransfer();
        return Result.ok(inventoryService.cancelTransfer(id));
    }

    @GetMapping("/stats")
    public Result<Map<String, Object>> stats() {
        requireView();
        return Result.ok(inventoryService.stats());
    }

    /**
     * 校长、平台管理员、老师可看库存；招生顾问与家长没有教具盘点业务
     */
    private void requireView() {
        if (!scopeService.isBoss() && !scopeService.isPlatformAdmin() && !scopeService.hasMenu("/pc/inventory")) {
            throw new BizException(403, "当前角色未开通教具库存菜单权限，请联系校长在「系统设置 · 角色与权限」中开启");
        }
    }

    /**
     * 老师需要现场领用与登记入库，物品建档与出入库都放行
     */
    private void requireItemWrite() {
        requireView();
    }

    /**
     * 删除物品、跨校区调拨会动到别的校区的账，只给校长与平台管理员
     */
    private void requireTransfer() {
        if (!scopeService.isBoss() && !scopeService.isPlatformAdmin()) {
            throw new BizException(403, "仅校长或平台管理员可删除物品与调拨");
        }
    }
}
