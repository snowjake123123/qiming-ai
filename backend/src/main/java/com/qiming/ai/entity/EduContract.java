package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 电子合同：按订单生成 HTML 合同，家长在线签署后记录签署人、时间与 IP
 */
@Data
@TableName("edu_contract")
public class EduContract {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long orderId;
    private Long studentId;
    private String title;
    private String contentHtml;
    /** UNSIGNED 待签署 / SIGNED 已签署 / VOID 已作废 */
    private String status;
    private String signedBy;
    private LocalDateTime signedAt;
    private String signIp;
    private String pdfUrl;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
