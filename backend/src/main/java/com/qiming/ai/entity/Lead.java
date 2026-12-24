package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

@Data
@TableName("crm_lead")
public class Lead {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    /** 所属校区 */
    private Long campusId;
    private String childName;
    private String parentName;
    private String phone;
    /** 历史手机号 JSON 列表：最新号码在 phone，被替换的旧号码保存在这里 */
    private String phoneHistory;
    private String source;
    private String stage;
    private String intentLevel;
    private Long ownerId;
    private LocalDate nextFollowDate;
    private String remark;
    private Long studentId;
    private String externalUserId;
    private String channelCode;
    private LocalDateTime claimedAt;
    private Integer intentScore;
    private String profileJson;
    private LocalDateTime lastFollowAt;
    /** 是否沉睡：1 沉睡、0 正常，由沉睡识别任务维护 */
    private Integer dormantFlag;
    /** 沉睡类型：INACTIVE 长期未跟进 / TRIAL 试听未转化 */
    private String dormantType;
    private LocalDateTime dormantAt;
    /** 最近一次唤醒时间：唤醒后重新计时，避免第二天又被判定沉睡 */
    private LocalDateTime wakeAt;
    private Integer wakeCount;
    private String wakeChannel;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    private Integer deleted;
}
