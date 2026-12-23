package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

@Data
@TableName("ai_quota")
public class AiQuota {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Integer total;
    private Integer used;
    /** 生成前预估冻结中的积分（结算或退回后释放） */
    private Integer frozen;
    /** 充值 / 赠送积分余额：不随月度重置清零 */
    private Integer bonus;
    /** 余额预警阶段：0 正常 / 1 低于 20% / 2 低于 10% 或已用完 */
    private Integer alertStage;
    private LocalDate resetDate;
    private LocalDateTime updatedAt;
}
