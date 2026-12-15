package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDate;
import java.time.LocalDateTime;

@Data
@TableName("crm_call_log")
public class CallLog {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long leadId;
    private Long userId;
    private LocalDateTime callAt;
    private String result;
    private LocalDate nextFollow;
    private String remarkRaw;
    private String objection;
    private String intentLevel;
    private String aiNextAction;
    private LocalDateTime filledAt;
    private LocalDateTime createdAt;
    private Integer deleted;
}
