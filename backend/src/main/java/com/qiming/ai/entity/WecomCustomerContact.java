package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 企业微信客户联系关系：某个员工（staff_user_id 企微成员 userid）名下添加的外部客户
 */
@Data
@TableName("wecom_customer_contact")
public class WecomCustomerContact {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    /** 所属企微主体 CorpID：更换主体后旧主体关系需要隔离/归档 */
    private String corpId;
    /** 接入方式：SELF 自营 / PROVIDER 服务商代管；external_userid 不可跨调用方复用，唯一键带模式 */
    private String accessMode;
    /** 外部联系人 external_userid */
    private String externalUserId;
    /** 添加该客户的企微成员 userid */
    private String staffUserId;
    /** 映射到的平台员工 sys_user.id */
    private Long staffId;
    /** 关联的线索池 crm_lead.id */
    private Long leadId;
    /** 来源渠道物料 id */
    private Long channelId;
    private String channelCode;
    /** 渠道活码 state 参数 */
    private String state;
    private Integer addWay;
    private String name;
    /** 客户手机号：加好友不返回手机号，由欢迎语 H5 表单补全后合并写入 */
    private String phone;
    /** 欢迎语 H5 匿名令牌，用于把 H5 表单手机号回填到当前客户关系 */
    private String publicToken;
    /** 欢迎语发送状态：SUCCESS / FAILED / SKIPPED */
    private String welcomeStatus;
    private String welcomeError;
    private LocalDateTime welcomeAt;
    private LocalDateTime lastInteractionAt;
    private LocalDateTime addTime;
    /** ACTIVE 已添加 / PENDING_VERIFY 待验证 / DELETED 已删除 */
    private String status;
    private String tagsJson;
    private LocalDateTime lastGroupSendAt;
    private LocalDateTime lastSyncAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
