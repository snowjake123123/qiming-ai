package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 企业套餐：基础 / 标准 / 旗舰
 */
@Data
@TableName("org_package")
public class OrgPackage {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private String packageCode;
    private String status;
    private LocalDateTime startAt;
    private LocalDateTime endAt;
    private LocalDateTime updatedAt;
}
