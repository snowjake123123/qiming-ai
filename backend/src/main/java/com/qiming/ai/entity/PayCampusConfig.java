package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 校区级微信支付 APIv3 配置：每个校区一套商户号与密钥，避免多校区收款落到同一商户形成二清。
 *
 * <p>{@code campusId = 0} 表示总部配置（历史机构级配置迁移到这里）；
 * 唯一键 {@code (org_id, campus_id)}。私钥与 APIv3 密钥以 AES-GCM 密文保存，
 * 接口只回显掩码。其他校区没有记录即视为未配置，在线支付关闭。</p>
 */
@Data
@TableName("pay_campus_config")
public class PayCampusConfig {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    /** 0 = 总部；其他为 sys_campus.id */
    private Long campusId;
    /** 1 启用 / 0 关闭 */
    private String enabled;
    private String appId;
    private String mchId;
    private String serialNo;
    /** AES-GCM 密文（ENC1: 前缀），只写不读 */
    private String privateKey;
    /** AES-GCM 密文（ENC1: 前缀），只写不读 */
    private String apiV3Key;
    /** 微信支付公钥 / 平台证书（PEM，验签用）：新商户号推荐填微信支付公钥 pub_key.pem，老系统兼容平台证书 */
    private String platformCert;
    /** 微信支付公钥 ID（PUB_KEY_ID_...，公钥模式回调头 Wechatpay-Serial 会带此值） */
    private String publicKeyId;
    private String notifyUrl;
    private String refundNotifyUrl;
    private String h5Domain;
    private String brandName;
    private String reconcileEnabled;
    private String reconcileCron;
    private String offlineEnabled;
    /** 非规格项：仅本地 profile 生效的模拟支付开关 */
    private String mockEnabled;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
