package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 企业微信接入中心：能力维度状态（通讯录、客户联系、微信客服）
 */
@Data
@TableName("wecom_capability_state")
public class WecomCapabilityState {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    /** ADDRESS_BOOK / CUSTOMER_CONTACT / WECOM_KF */
    private String capability;
    /** NOT_CONFIGURED / PENDING / OK / INVALID_SECRET / NO_PERMISSION / SCOPE_ERROR / CHECK_FAILED / UNREACHABLE / DISABLED */
    private String status;
    private Integer enabled;
    /** UNIFIED 统一自建应用 Secret / SEPARATE 分别配置 */
    private String secretMode;
    private LocalDateTime lastCheckAt;
    private LocalDateTime lastSyncAt;
    private String lastError;
    /** 最近一次检测成功/中性提示（非错误），如「微信客服接口连通正常，共 6 个客服账号」 */
    private String lastMessage;
    private LocalDateTime updatedAt;
}
