package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 机构级配置：公海认领上限、释放冷却天数等
 */
@Data
@TableName("org_setting")
public class OrgSetting {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    @TableField("setting_key")
    private String settingKey;
    @TableField("setting_value")
    private String settingValue;
    private LocalDateTime updatedAt;
}
