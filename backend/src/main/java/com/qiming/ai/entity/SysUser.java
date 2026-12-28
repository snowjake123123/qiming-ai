package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("sys_user")
public class SysUser {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    /** 员工所属校区：非校长角色只能看到本校区的数据 */
    private Long campusId;
    /** 员工主部门 id（sys_department.id） */
    private Long departmentId;
    private String name;
    private String username;
    private String password;
    private String role;
    /** 家长账号绑定的学员 id，仅 PARENT 角色使用 */
    private Long studentId;
    private String phone;
    private String title;
    /** 企业微信成员账号（userid），用于独立版发送 business_card 名片 */
    @TableField("wecom_userid")
    private String wecomUserId;
    /** 当前企微绑定所属主体 CorpID，用于更换主体后识别失效绑定 */
    @TableField("wecom_corp_id")
    private String wecomCorpId;
    /** 企业微信名片二维码图片地址（/api/files/... 或 https://...），名片不可用时兜底发送 */
    private String wecomQrUrl;
    private String status;
    /** 令牌版本：改密 / 解绑 / 停用时递增，使旧 JWT 立即失效 */
    private Integer tokenVersion;
    /** 离职交接去向：交接后账号停用，数据归接收人 */
    private Long handoverToId;
    private LocalDateTime handoverAt;
    private LocalDateTime lastLoginAt;
    private LocalDateTime createdAt;
}
