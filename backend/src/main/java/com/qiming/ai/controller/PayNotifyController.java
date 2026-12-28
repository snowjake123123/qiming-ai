package com.qiming.ai.controller;

import com.qiming.ai.common.BizException;
import com.qiming.ai.service.AlipayClient;
import com.qiming.ai.service.AlipayConfigService;
import com.qiming.ai.service.PayConfigService;
import com.qiming.ai.service.PayOrderService;
import com.qiming.ai.service.PayRefundService;
import com.qiming.ai.service.WechatPayV3Client;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 微信支付回调（无登录态，靠验签保证安全）。
 *
 * <p>固定顺序：取签名头 → 时间戳偏差 ≤ 5 分钟 → 平台证书验签 → APIv3 解密
 * → 校验 mchid/appid → 查单幂等 → 状态条件更新 → 金额校验 → 业务联动。
 * 任何一步失败都不改变业务状态；成功必须返回 200 + {"code":"SUCCESS"}，否则微信会重推。</p>
 */
@Slf4j
@RestController
@RequestMapping("/api/pay/notify")
@RequiredArgsConstructor
public class PayNotifyController {

    private final PayConfigService payConfigService;
    private final AlipayConfigService alipayConfigService;
    private final PayOrderService payOrderService;
    private final PayRefundService payRefundService;
    private final WechatPayV3Client client;
    private final AlipayClient alipayClient;

    /**
     * 支付成功回调：多机构部署时按「验签能否通过」匹配机构配置（平台证书 / APIv3 密钥各不相同）
     */
    @PostMapping("/wechat")
    public ResponseEntity<Map<String, String>> wechatNotify(
            @RequestHeader(value = "Wechatpay-Timestamp", required = false) String timestamp,
            @RequestHeader(value = "Wechatpay-Nonce", required = false) String nonce,
            @RequestHeader(value = "Wechatpay-Signature", required = false) String signature,
            @RequestHeader(value = "Wechatpay-Serial", required = false) String serial,
            @RequestBody(required = false) String body) {
        try {
            Matched matched = verify(timestamp, nonce, signature, serial, body);
            payOrderService.handleNotify(matched.config(), matched.payload().plainJson(), matched.payload().json());
            return ResponseEntity.ok(success());
        } catch (WechatPayV3Client.PayApiException e) {
            return failure(e.getMessage(), e.getCode().startsWith("SIGN") ? HttpStatus.UNAUTHORIZED
                    : HttpStatus.BAD_REQUEST, e.getCode());
        } catch (BizException e) {
            return failure(e.getMessage(), e.getCode() >= 500 ? HttpStatus.INTERNAL_SERVER_ERROR
                    : HttpStatus.BAD_REQUEST, String.valueOf(e.getCode()));
        } catch (Exception e) {
            log.error("wechat pay notify failed", e);
            return failure("回调处理失败", HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR");
        }
    }

    /**
     * 退款结果回调：验签解密同支付回调，SUCCESS 才执行业务回滚
     */
    @PostMapping("/wechat/refund")
    public ResponseEntity<Map<String, String>> refundNotify(
            @RequestHeader(value = "Wechatpay-Timestamp", required = false) String timestamp,
            @RequestHeader(value = "Wechatpay-Nonce", required = false) String nonce,
            @RequestHeader(value = "Wechatpay-Signature", required = false) String signature,
            @RequestHeader(value = "Wechatpay-Serial", required = false) String serial,
            @RequestBody(required = false) String body) {
        try {
            Matched matched = verify(timestamp, nonce, signature, serial, body);
            payRefundService.handleNotify(matched.config(), matched.payload().plainJson(),
                    matched.payload().json());
            return ResponseEntity.ok(success());
        } catch (WechatPayV3Client.PayApiException e) {
            return failure(e.getMessage(), e.getCode().startsWith("SIGN") ? HttpStatus.UNAUTHORIZED
                    : HttpStatus.BAD_REQUEST, e.getCode());
        } catch (BizException e) {
            return failure(e.getMessage(), e.getCode() >= 500 ? HttpStatus.INTERNAL_SERVER_ERROR
                    : HttpStatus.BAD_REQUEST, String.valueOf(e.getCode()));
        } catch (Exception e) {
            log.error("wechat refund notify failed", e);
            return failure("回调处理失败", HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR");
        }
    }

    /**
     * 支付宝异步通知（form 表单 POST，无登录态，靠 RSA2 验签保证安全）。
     * 处理成功必须返回纯文本 success，否则支付宝会重推；失败返回 failure。
     */
    @PostMapping(value = "/alipay", produces = "text/plain;charset=UTF-8")
    public ResponseEntity<String> alipayNotify(@RequestParam java.util.Map<String, String> params) {
        try {
            if (params == null || params.isEmpty()) {
                return ResponseEntity.ok("failure");
            }
            AlipayConfigService.AlipayConfig matched = verifyAlipay(params);
            payOrderService.handleAlipayNotify(matched, params);
            return ResponseEntity.ok("success");
        } catch (AlipayClient.AlipayApiException e) {
            log.warn("alipay notify rejected: code={} msg={}", e.getCode(), e.getMessage());
            return ResponseEntity.ok("failure");
        } catch (BizException e) {
            log.warn("alipay notify business rejected: {}", e.getMessage());
            return ResponseEntity.ok("failure");
        } catch (Exception e) {
            log.error("alipay notify failed", e);
            return ResponseEntity.ok("failure");
        }
    }

    /**
     * 多校区多应用：逐个启用校区尝试验签（公钥不同），验签通过且 app_id 与校区配置一致才认领。
     */
    private AlipayConfigService.AlipayConfig verifyAlipay(java.util.Map<String, String> params) {
        for (AlipayConfigService.AlipayConfig cfg : alipayConfigService.enabledCampusConfigs()) {
            if (!cfg.ready() && !cfg.mockEnabled()) {
                continue;
            }
            if (cfg.publicKey() == null || cfg.publicKey().isBlank()) {
                continue;
            }
            boolean valid;
            try {
                valid = alipayClient.verifyNotify(cfg, params);
            } catch (Exception e) {
                log.debug("alipay verify skip campus={}: {}", cfg.campusId(), e.getMessage());
                continue;
            }
            if (!valid) {
                continue;
            }
            String appId = params.getOrDefault("app_id", "");
            if (appId.isBlank() || (cfg.appId() != null && cfg.appId().equals(appId))) {
                return cfg;
            }
        }
        throw new AlipayClient.AlipayApiException("SIGN_INVALID", "支付宝回调验签失败，业务状态未变更");
    }

    private record Matched(PayConfigService.PayConfig config, WechatPayV3Client.NotifyPayload payload) {
    }

    /**
     * 多校区多商户：逐个校区配置尝试验签解密，解密后的 mchid 必须与该校区配置一致才认领。
     * 验签都不通过返回 401；能解密但 mchid 不属于任何校区配置返回 400（直接拒绝）。
     */
    private Matched verify(String timestamp, String nonce, String signature, String serial, String body) {
        boolean decryptedButMchMismatch = false;
        for (PayConfigService.PayConfig cfg : payConfigService.enabledCampusConfigs()) {
            if (!cfg.ready() && !cfg.mockEnabled()) {
                continue;
            }
            try {
                WechatPayV3Client.NotifyPayload payload = client.verifyAndDecrypt(cfg, timestamp, nonce,
                        signature, serial, body);
                String mchId = payload.json().path("mchid").asText("");
                if (!mchId.isBlank() && cfg.mchId() != null && !mchId.equals(cfg.mchId())) {
                    // 证书 / 密钥可能来自「从总部复制」，以解密后的 mchid 为准继续找
                    decryptedButMchMismatch = true;
                    continue;
                }
                return new Matched(cfg, payload);
            } catch (WechatPayV3Client.PayApiException e) {
                if (e.getCode().startsWith("SIGN") || "PLATFORM_CERT_MISSING".equals(e.getCode())) {
                    // 不是这家校区的回调，继续尝试下一家
                    continue;
                }
                // 非签名类错误（证书缺失 / 解密失败）直接抛出，避免误吞
                throw e;
            }
        }
        if (decryptedButMchMismatch) {
            throw new BizException(400, "回调商户号与任何校区配置不一致，已拒绝");
        }
        log.warn("wechat notify signature rejected: timestamp={} serial={}", timestamp, serial);
        throw new WechatPayV3Client.PayApiException("SIGN_INVALID", "回调验签失败，业务状态未变更");
    }

    private Map<String, String> success() {
        Map<String, String> body = new LinkedHashMap<>();
        body.put("code", "SUCCESS");
        body.put("message", "成功");
        return body;
    }

    private ResponseEntity<Map<String, String>> failure(String message, HttpStatus status, String code) {
        Map<String, String> body = new LinkedHashMap<>();
        body.put("code", "FAIL");
        body.put("message", message == null ? "处理失败" : message);
        body.put("detail", code);
        return ResponseEntity.status(status).body(body);
    }
}
