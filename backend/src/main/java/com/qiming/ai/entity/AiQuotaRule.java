package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * AI 额度规则：四级额度中的校区 / 岗位角色 / 个人 / 机构总上限，按日或按月生效
 */
@Data
@TableName("ai_quota_rule")
public class AiQuotaRule {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    /** ORG 机构总 / CAMPUS 校区部门 / ROLE 岗位角色 / USER 个人 */
    private String scopeType;
    /** ORG 固定为 ORG；CAMPUS 为校区 id；ROLE 为角色标识；USER 为用户 id */
    private String scopeKey;
    /** DAY 日额度 / MONTH 月额度 */
    private String period;
    /** 周期内可用积分上限 */
    private Integer limitCredits;
    private Integer enabled;
    private String note;
    private Long updatedBy;
    private LocalDateTime updatedAt;
}
