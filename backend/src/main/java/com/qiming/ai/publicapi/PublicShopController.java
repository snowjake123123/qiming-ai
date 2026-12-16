package com.qiming.ai.publicapi;

import com.qiming.ai.common.Result;
import com.qiming.ai.entity.Org;
import com.qiming.ai.service.QrCodeService;
import com.qiming.ai.service.ShopService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * P0-6 网报 / 在线商城（免登录）：课程目录、自助选班报名、公开订单查询与分享二维码。
 * <p>
 * 全部走 /api/public/** 免登录通道，因此每个接口都先按商城编码识别机构，
 * 班级、课程、订单都再校验一次机构归属，越权访问其它机构数据一律 404 / 403 中文提示；
 * 列表只返回课程与班级余位，不返回任何家长手机号等档案信息。
 */
@Slf4j
@RestController
@RequestMapping("/api/public/shop")
@RequiredArgsConstructor
public class PublicShopController {

    private final ShopService shopService;
    private final QrCodeService qrCodeService;

    /**
     * 课程目录：上架课程 + 可报班级（班级名 / 老师 / 上课时间 / 余位 / 已满）+ 可用优惠提示
     */
    @GetMapping("/{orgCode}/courses")
    public Result<Map<String, Object>> courses(@PathVariable String orgCode) {
        Org org = shopService.resolveOrg(orgCode);
        return Result.ok(shopService.catalog(org));
    }

    /**
     * 自助报名：校验余位后开报名单（未收款）→ 应用优惠 → 发起在线支付
     * 支付通道未配置时不返回失败，而是登记线下收款并给出指引
     */
    @PostMapping("/{orgCode}/enroll")
    public Result<Map<String, Object>> enroll(@PathVariable String orgCode,
                                             @RequestBody(required = false) ShopService.EnrollRequest request) {
        Org org = shopService.resolveOrg(orgCode);
        return Result.ok(shopService.enroll(org, request));
    }

    /**
     * 班期与座位图：班期余位 + 座位号状态（选座模式），供家长端选座页使用
     */
    @GetMapping("/{orgCode}/sessions")
    public Result<Map<String, Object>> sessions(@PathVariable String orgCode,
                                                @RequestParam(required = false) Long classId) {
        Org org = shopService.resolveOrg(orgCode);
        return Result.ok(shopService.sessions(org, classId));
    }

    /**
     * 选座报名：锁座 + 开单 + 发起支付；座位被抢时返回 409
     */
    @PostMapping("/{orgCode}/seat-enroll")
    public Result<Map<String, Object>> seatEnroll(@PathVariable String orgCode,
                                                  @RequestBody(required = false) ShopService.SeatEnrollRequest request) {
        Org org = shopService.resolveOrg(orgCode);
        return Result.ok(shopService.seatEnroll(org, request));
    }

    /**
     * 订单查询：订单号或支付单号 + 报名手机号后 4 位，防止订单号被枚举
     */
    @GetMapping("/{orgCode}/orders/{tradeNo}")
    public Result<Map<String, Object>> order(@PathVariable String orgCode,
                                             @PathVariable String tradeNo,
                                             @RequestParam(required = false) String phone) {
        Org org = shopService.resolveOrg(orgCode);
        return Result.ok(shopService.orderStatus(org, tradeNo, phone));
    }

    /**
     * 商城二维码：校方物料与分享页下载用，内容就是本商城报名页地址
     */
    @GetMapping(value = "/{orgCode}/qr.png", produces = MediaType.IMAGE_PNG_VALUE)
    public ResponseEntity<byte[]> qr(@PathVariable String orgCode) {
        Org org = shopService.resolveOrg(orgCode);
        byte[] png = qrCodeService.png(shopService.shopUrl(org.getId()), 720);
        return ResponseEntity.ok()
                .cacheControl(CacheControl.maxAge(30, TimeUnit.MINUTES))
                .contentType(MediaType.IMAGE_PNG)
                .body(png);
    }
}
