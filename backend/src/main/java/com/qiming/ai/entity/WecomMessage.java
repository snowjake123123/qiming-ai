package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("wecom_message")
public class WecomMessage {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    /** 所属企微主体 CorpID；LEGACY 表示历史主体消息 */
    private String corpId;
    private String accessMode;
    private String externalUserId;
    private String openKfId;
    private String direction;
    private String msgType;
    private String content;
    private String mediaPath;
    private String mediaId;
    private String fileName;
    private String msgId;
    private Integer autoReply;
    private Integer autoTurn;
    /** 发送/消息状态：SENT 正常 / FAILED 发送失败（msg_send_fail） / RECALLED 已撤回（user_recall_msg） */
    private String sendStatus;
    /** 发送失败类型：10 用户拒收 / 11 企业无成员登录过企微 App / 13 安全限制 */
    private Integer failType;
    /** 发送人标记：联合版接待人员在企业微信客户端发出的消息记录接待人员姓名 */
    private String senderName;
    private LocalDateTime sendTime;
    private LocalDateTime createdAt;
}
