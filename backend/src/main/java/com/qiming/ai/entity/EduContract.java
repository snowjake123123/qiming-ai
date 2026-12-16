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
    /** 合同编号：HT-{机构简码}-{yyyyMM}-{0001}，重签 -V{n}，补充协议 -BC{n} */
    private String contractNo;
    /** 族号：主合同号（不含 -V/-BC 后缀），把重签与补充协议归到同一族 */
    private String familyNo;
    /** DRAFT 草稿 / PENDING_SIGN 待签署 / SIGNED 已签署 / EXPIRED 已过期 / VOID 已作废 / SUPERSEDED 已被重签替代 */
    private String status;
    /** MAIN 主合同 / SUPPLEMENT 补充协议 */
    private String contractType;
    /** 补充协议 / 重签版本指向的主合同（版本链根） */
    private Long parentContractId;
    /** 版本号，主合同 v1，重签递增 */
    private Integer version;
    /** 待签署截止时间，超时置 EXPIRED */
    private LocalDateTime expireAt;
    private LocalDateTime voidedAt;
    private String voidReason;
    /** 被重签后的新版本替代 */
    private Long supersededById;
    private String signedBy;
    private LocalDateTime signedAt;
    private String signIp;
    private String pdfUrl;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
