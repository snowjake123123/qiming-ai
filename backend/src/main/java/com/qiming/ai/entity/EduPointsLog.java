package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 学员积分流水：加分 / 扣分都留痕，余额按流水求和得出
 */
@Data
@TableName("edu_points_log")
public class EduPointsLog {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long studentId;
    /** EARN 打卡 / 作业自动加分，REDEEM 兑换扣分，ADJUST 老师手工加减 */
    private String type;
    /** 正数加分，负数扣分 */
    private Integer points;
    private String reason;
    /** 业务来源：CHECKIN 打卡 / HOMEWORK 作业 / GOODS 兑换礼品，手工调整为 null */
    private String refType;
    private Long refId;
    /** 自动加分业务幂等键，如 CHECKIN:123；手动调整 / 兑换为 NULL */
    private String bizKey;
    private Long operatorId;
    private LocalDateTime createdAt;
}
