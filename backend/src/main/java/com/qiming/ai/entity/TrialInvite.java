package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 试听邀约链接：对外分享给家长的免登录预约页，提交后自动生成试听记录
 */
@Data
@TableName("edu_trial_invite")
public class TrialInvite {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long campusId;
    /** 链接随机串，家长侧凭 token 打开预约页 */
    private String token;
    private String title;
    private Long courseId;
    private Long teacherId;
    /** 渠道码：邀约链接来自哪个投放渠道，预约后回写线索，保证渠道归因不断 */
    private String channelCode;
    /** 有效期，为空表示长期有效 */
    private LocalDateTime expireAt;
    /** 1 启用 / 0 停用 */
    private Integer enabled;
    private Integer usedCount;
    private Long createdBy;
    private LocalDateTime createdAt;
}
