package com.qiming.ai.controller;

import com.qiming.ai.common.BizException;
import com.qiming.ai.common.Result;
import com.qiming.ai.common.ScopeService;
import com.qiming.ai.common.UserContext;
import com.qiming.ai.config.OperationLogInterceptor;
import com.qiming.ai.service.ShopService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * P0-6 网报 / 在线商城（校方侧）：分享链接与上架配置。
 * <p>
 * 家长侧公开接口在 /api/public/shop/**，这里只负责校长 / 平台管理员维护
 * 「展示哪些课程与班级、展示文案、商城编号」，写 org_setting 的 shop_code 与 shop_courses。
 */
@RestController
@RequestMapping("/api/shop")
@RequiredArgsConstructor
public class ShopController {

    private final ShopService shopService;
    private final ScopeService scopeService;

    /**
     * 商城配置视图：商城编号 / 分享链接 / 展示文案 + 可选课程与班级（配置页勾选用）
     */
    @GetMapping("/config")
    public Result<Map<String, Object>> config() {
        requireManager();
        return Result.ok(shopService.adminView(UserContext.orgId()));
    }

    /**
     * 保存商城配置：课程 / 班级白名单、价格与展示文案，课程与班级必须属于本机构
     */
    @PutMapping("/config")
    public Result<Map<String, Object>> saveConfig(@RequestBody Map<String, Object> body, HttpServletRequest http) {
        requireManager();
        Map<String, Object> view = shopService.saveAdmin(UserContext.orgId(), body);
        http.setAttribute(OperationLogInterceptor.AUDIT_DETAIL_ATTR,
                "配置网报商城：商城编号「" + view.get("shopCode") + "」，上架课程 "
                        + (view.get("courses") instanceof java.util.List<?> list ? list.size() : 0) + " 门");
        return Result.ok(view);
    }

    private void requireManager() {
        if (!scopeService.isBoss() && !scopeService.isPlatformAdmin()) {
            throw new BizException(403, "仅校长或平台管理员可配置网报商城");
        }
    }
}
