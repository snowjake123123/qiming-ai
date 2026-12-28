package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("wecom_kf")
public class WecomKf {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    /** 所属企微主体 CorpID；LEGACY 表示历史主体客服账号 */
    private String corpId;
    private String accessMode;
    private String openKfId;
    private String name;
    /**
     * 该客服是否开启 AI 自动回复：1 开启，0 关闭（关闭后回落到人工接待）
     */
    private Integer aiEnabled;
    /**
     * AI 回复的补充要求 / 业务话术，可为空（为空时使用全局配置）
     */
    private String aiPrompt;
    /**
     * 该客服的 AI 每日回复上限，为空时使用全局配置
     */
    private Integer aiMax;
    /**
     * AI 回复可参考的数据范围，逗号分隔：ORG / COURSE / CLASS / TRIAL / GIFT / FAQ / STUDENT / MEMORY
     */
    private String aiScope;
    /**
     * 扩展接待策略 JSON：语气、欢迎语、字数、分段、服务时间、转人工关键词、禁答范围等
     */
    private String aiConfigJson;
    /**
     * 客服绑定校区：AI 识别试听意向时优先用该校区承接，为空时回落到机构默认校区
     */
    private Long campusId;
    /** 独立版平台内转人工默认坐席：指定后该客服账号转人工优先分配给此坐席，为空按负责人→顾问→校长 */
    private Long handoffAgentId;
    private String syncCursor;
    private LocalDateTime lastSyncAt;
    /** 服务商同步时账号已不在授权企业有效列表：1 停用（保留 AI 等配置与历史，不再参与同步与路由），0 正常 */
    private Integer disabled;
}
