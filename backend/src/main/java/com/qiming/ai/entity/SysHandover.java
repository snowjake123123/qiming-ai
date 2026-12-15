package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 离职交接记录：谁把哪些数据交给了谁，便于事后追溯
 */
@Data
@TableName("sys_handover")
public class SysHandover {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long fromUserId;
    private String fromUserName;
    private Long toUserId;
    private String toUserName;
    /** 交接范围：LEAD,STUDENT,CLASS,TRIAL,TODO */
    private String scopes;
    /** 各范围数量，JSON 字符串 */
    private String countsJson;
    private String reason;
    private Long createdBy;
    private LocalDateTime createdAt;
}
