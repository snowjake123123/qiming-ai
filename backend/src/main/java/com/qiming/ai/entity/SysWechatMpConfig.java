package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 微信服务号（公众号）模板消息配置：上课提醒、课后反馈、满意度调查各一个模板
 */
@Data
@TableName("sys_wechat_mp_config")
public class SysWechatMpConfig {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private String appId;
    private String appSecret;
    private Integer enabled;
    private String lessonTemplateId;
    private String feedbackTemplateId;
    private String surveyTemplateId;
    /** 配置页测试发送用的 openid */
    private String testOpenid;
    /** 公众号类型：SERVICE 服务号 / SUBSCRIPTION 订阅号，仅用于展示与发送策略提示 */
    private String mpType;
    /** 模板消息不可用时，是否改用公众号客服消息（订阅号主要靠这个，48 小时内互动过才可发） */
    private Integer kfFallback;
    /** 短信触达：开启后按配置发送，未配置服务商时自动跳过 */
    private Integer smsEnabled;
    private String smsProvider;
    private String smsAccessKey;
    private String smsAccessSecret;
    private String smsSignName;
    private String smsTemplateCode;
    /** 短信模板变量名，默认 content，短信模板里写 ${content} */
    private String smsParamKey;
    /** 1 表示只在微信通道没送达时才发短信，避免重复打扰与浪费短信费 */
    private Integer smsFallbackOnly;
    private String testPhone;
    private LocalDateTime updatedAt;
}
