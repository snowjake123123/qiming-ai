package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("wecom_config")
public class WecomConfig {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    /** 微信客服版本：WECOM 联合版（企业微信内使用）/ STANDALONE 独立版（kf.weixin.qq.com） */
    private String mode;
    /** 接入方式：SELF 自营（企业自己的独立版/联合版凭证）/ PROVIDER 服务商代管（帮助其他企业管理微信客服） */
    private String accessMode;
    /** 独立版 Secret：与联合版 secret 分开存储，避免切换版本保存时互相覆盖 */
    private String standaloneSecret;
    /** 独立版平台转人工自动分配策略：LEAST_ACTIVE 当前人工接待中会话最少（默认）/ ROUND_ROBIN 轮询 */
    private String handoffStrategy;
    /** 轮询游标：上一次自动分配到的坐席 id（也用于最少接待中数量相同时的平局轮转） */
    private Long handoffLastAgentId;
    /** 联合版转接（service_state/trans）返回 msg_code 时给家长发送一条提示语：1 开启（默认），0 关闭 */
    private Integer handoffPrompt;
    /** 独立版转人工后自动发送顾问企微名片（引导语 + 名片/二维码兜底）：1 开启，0 关闭（默认 0） */
    private Integer cardOnHandoff;
    /** 名片引导语模板，可含 {staffName} 占位符 */
    private String cardGuideText;
    /** 名片不可用或发送失败时自动使用员工二维码兜底：1 开启（默认），0 关闭 */
    private Integer cardQrFallback;
    private String corpId;
    private String secret;
    private String appSecret;
    private String openKfId;
    private String token;
    private String encodingAesKey;
    private String agentId;
    /** 自定义回调 URL：留空时使用系统按当前访问域名自动生成的地址 */
    private String callbackUrl;
    private String syncCursor;
    private LocalDateTime lastSyncAt;
    private Integer enabled;
    private Integer autoReply;
    private String autoReplyPrompt;
    private Integer autoReplyMax;
    /** 仅对多少分钟内的家长消息做 AI 自动回复：避免首次授权/清游标同步历史消息时误回复旧客户，默认 10 分钟 */
    private Integer autoReplyFreshMinutes;
    /** 拟人化延迟开关：1 开启（默认），0 关闭回滚为固定间隔 */
    private Integer humanDelay;
    /** AI 建议回复开关：仅在本平台聊天界面展示，1 开启（默认），0 关闭 */
    private Integer aiSuggest;
    private String welcomeMessage;
    private LocalDateTime updatedAt;
}
