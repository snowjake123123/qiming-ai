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
    /** 来源标记：AI_KF 表示由企微 AI 自动生成并发送；为空是人工邀约 */
    private String source;
    /** 使用次数上限：为空表示不限制（人工邀约沿用旧行为） */
    private Integer usedLimit;
    /** AI 链接对应的企微客户，预约后写回试听单与线索 */
    private String wecomExternalUserId;
    /** AI 链接的归属顾问，预约后作为线索负责人 */
    private Long ownerId;
    private Long createdBy;
    private LocalDateTime createdAt;
}
