package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 老带新转介绍：在读家长推荐朋友，朋友报名后给推荐人发课时 / 礼金
 */
@Data
@TableName("crm_referral")
public class Referral {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long campusId;
    /** STUDENT 在校学员 / PARENT 家长 / OTHER 其他 */
    private String referrerType;
    private Long referrerStudentId;
    private String referrerName;
    private String referrerPhone;
    private String friendName;
    private String friendPhone;
    /** 推荐自动建的线索 */
    private Long leadId;
    /** 好友签约后生成的学员 */
    private Long studentId;
    /** PENDING 待跟进 / ARRIVED 已到访 / SIGNED 已签约 / REWARDED 已发奖励 / INVALID 已失效 */
    private String status;
    /** HOURS 赠课时 / CASH 现金红包 / GIFT 礼品 */
    private String rewardType;
    private Integer rewardHours;
    private BigDecimal rewardAmount;
    private String rewardRemark;
    private LocalDateTime rewardedAt;
    /** 奖励到账通知推送给推荐人的时间 */
    private LocalDateTime rewardNoticeAt;
    private String remark;
    private Long createdBy;
    private LocalDateTime createdAt;
}
