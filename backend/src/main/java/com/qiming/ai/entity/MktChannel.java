package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("mkt_channel")
public class MktChannel {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    /** 所属校区：每个校区维护自己的渠道码与转化数据 */
    private Long campusId;
    private String name;
    private String code;
    private String type;
    private String scene;
    /** 绑定的微信客服账号 open_kfid，为空时使用企微对接配置里的默认客服 */
    private String openKfId;
    /** 渠道类型：KF 微信客服 / CUSTOMER_CONTACT 加企业微信客户（客户联系） */
    private String contactType;
    /** 企业微信「联系我」配置 id（仅 CUSTOMER_CONTACT） */
    private String contactWayConfigId;
    /** 加企微好友渠道接待员工：企微成员 userid 逗号分隔 */
    private String staffUserIds;
    /** 加好友欢迎语（覆盖机构级客户联系欢迎语，可选） */
    private String welcomeText;
    /** 加好友欢迎语链接（可选） */
    private String welcomeLink;
    private Long ownerId;
    private String qrUrl;
    private Integer scanCount;
    private Integer leadCount;
    private Integer signedCount;
    /** 投放成本（元）：渠道 ROI 报表按此计算投入产出 */
    private java.math.BigDecimal cost;
    private String status;
    private LocalDateTime createdAt;
}
