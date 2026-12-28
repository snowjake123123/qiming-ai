package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 校区级支付宝配置（新版校区级支付体系）：每个校区一套应用与密钥，
 * {@code campusId = 0} 表示总部；唯一键 {@code (org_id, campus_id)}。
 *
 * <p>应用私钥以 AES-GCM 密文（ENC1: 前缀）保存，接口只回显掩码；
 * 支付宝公钥用于回调与同步响应验签。</p>
 */
@Data
@TableName("pay_alipay_config")
public class PayAlipayConfig {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    /** 0 = 总部；其他为 sys_campus.id */
    private Long campusId;
    /** 1 启用 / 0 关闭 */
    private String enabled;
    private String appId;
    /** AES-GCM 密文（ENC1: 前缀），只写不读 */
    private String privateKey;
    /** 支付宝公钥（验签用） */
    private String publicKey;
    private String notifyUrl;
    private String brandName;
    private String reconcileEnabled;
    private String reconcileCron;
    /** 非规格项：仅本地 profile 生效的模拟支付开关 */
    private String mockEnabled;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
