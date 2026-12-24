package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 服务商模式：被授权企业 → 平台机构绑定与授权凭证
 */
@Data
@TableName("wecom_provider_auth")
public class WecomProviderAuth {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    /** 被授权企业 corpId */
    private String authorizedCorpId;
    private String corpName;
    private String permanentCode;
    private String corpAccessToken;
    private LocalDateTime corpTokenExpireAt;
    /** ACTIVE 已授权 / CANCELED 已取消授权 / DISABLED 本地停用 / PENDING 待绑定机构 / REAUTH_REQUIRED 权限被收回需重新授权 */
    private String status;
    /** 机构切回自营后标记：企业侧仍需在微信客服后台取消第三方授权、重新开启内部接入并核对自营回调 */
    private Integer enterpriseSidePending;
    /** 取消授权/停用后的数据处理策略：REDACT（默认）/ DELETE / RETAIN */
    private String dataPolicy;
    /** 清理任务状态：NONE / PENDING / DONE / FAILED */
    private String cleanupStatus;
    private LocalDateTime cleanupAt;
    /** 最近一次授权刷新/同步异常（如权限被收回） */
    private String lastError;
    private LocalDateTime authTime;
    private LocalDateTime lastRefreshAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
