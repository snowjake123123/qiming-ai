package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

@Data
@TableName("edu_student")
public class Student {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    /** 所属校区，null 表示未分配 */
    private Long campusId;
    private String name;
    private LocalDate birthday;
    private String gender;
    private Long classId;
    private String parentName;
    private String parentPhone;
    /** 分管人：负责该学员的顾问/校长，离职交接时按人整体切换 */
    private Long ownerId;
    private String status;
    private LocalDate enrollEndDate;
    private Integer totalLessons;
    private Integer usedLessons;
    /** 欠课时：课时用完后继续上课形成的欠账，续费发课时时自动抵扣 */
    private Integer owedLessons;
    private LocalDate lastStudyDate;
    private Integer continueSignDays;
    private String rankLevel;
    private String avatarColor;
    /** 老带新推荐码：家长分享给朋友，朋友报名时可用于归因 */
    private String referralCode;
    /** 家长绑定的企微微信客户 id，用于给家长推送提醒、查看聊天记录 */
    private String wecomExternalUserId;
    /** 家长微信绑定时间：家长端自助绑定或档案里老师关联时写入 */
    private LocalDateTime wecomBoundAt;
    /** 家长服务号 openid：微信模板消息（上课提醒 / 课评 / 满意度调查）按此推送 */
    private String wechatOpenid;
    private LocalDateTime createdAt;
}
