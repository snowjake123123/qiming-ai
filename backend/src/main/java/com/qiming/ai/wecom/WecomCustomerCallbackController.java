package com.qiming.ai.wecom;

import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

/**
 * 企业微信「客户联系」回调入口：GET 验证回调 URL，POST 接收 change_external_contact 事件
 * 路径在 WebConfig 中免登录，靠企微签名校验保证安全
 */
@RestController
@RequestMapping("/api/wecom/customer-callback")
@RequiredArgsConstructor
public class WecomCustomerCallbackController {

    private final WecomCustomerService service;

    @GetMapping(value = "", produces = "text/plain;charset=UTF-8")
    public String verify(@RequestParam(value = "msg_signature", required = false) String signature,
                         @RequestParam(value = "timestamp", required = false) String timestamp,
                         @RequestParam(value = "nonce", required = false) String nonce,
                         @RequestParam(value = "echostr", required = false) String echostr) {
        return service.verifyCallback(null, signature, timestamp, nonce, echostr);
    }

    @GetMapping(value = "/{orgId}", produces = "text/plain;charset=UTF-8")
    public String verifyOf(@PathVariable Long orgId,
                           @RequestParam(value = "msg_signature", required = false) String signature,
                           @RequestParam(value = "timestamp", required = false) String timestamp,
                           @RequestParam(value = "nonce", required = false) String nonce,
                           @RequestParam(value = "echostr", required = false) String echostr) {
        return service.verifyCallback(orgId, signature, timestamp, nonce, echostr);
    }

    @PostMapping(value = "", produces = "text/plain;charset=UTF-8")
    public String callback(@RequestParam(value = "msg_signature", required = false) String signature,
                           @RequestParam(value = "timestamp", required = false) String timestamp,
                           @RequestParam(value = "nonce", required = false) String nonce,
                           @RequestBody String body) {
        return service.handleCallback(null, signature, timestamp, nonce, body);
    }

    @PostMapping(value = "/{orgId}", produces = "text/plain;charset=UTF-8")
    public String callbackOf(@PathVariable Long orgId,
                             @RequestParam(value = "msg_signature", required = false) String signature,
                             @RequestParam(value = "timestamp", required = false) String timestamp,
                             @RequestParam(value = "nonce", required = false) String nonce,
                             @RequestBody String body) {
        return service.handleCallback(orgId, signature, timestamp, nonce, body);
    }
}
