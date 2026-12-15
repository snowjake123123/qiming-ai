package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 校区：一个机构可以有多家校区，学员 / 班级 / 线索 / 订单都归属到校区
 */
@Data
@TableName("sys_campus")
public class Campus {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private String name;
    private String address;
    private String phone;
    /** 校区负责人（本校长的账号 id） */
    private Long principalId;
    /** ACTIVE 启用 / DISABLED 停用 */
    private String status;
    private Integer sortNo;
    private LocalDateTime createdAt;
}
