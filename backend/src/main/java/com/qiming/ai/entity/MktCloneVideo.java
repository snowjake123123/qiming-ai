package com.qiming.ai.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 克隆人视频任务：上传一张照片 + 选模板 + 口播文案，合成竖屏数字人口播视频
 */
@Data
@TableName("mkt_clone_video")
public class MktCloneVideo {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orgId;
    private Long campusId;
    private Long userId;
    private String title;
    private String templateCode;
    private String templateName;
    private String script;
    private String presenterName;
    /** 预置音色编码与名称（如 female_warm 女声·亲切） */
    private String voiceCode;
    private String voiceName;
    private String photoUrl;
    /** 照片质量检测：评分与等级 PASS / WARN / FAIL */
    private Integer photoScore;
    private String photoLevel;
    /** 生成前按文案预估的成片秒数与预计扣费 */
    private Integer estimatedSeconds;
    private Integer estimatedCredits;
    /** 成片完成后按实际时长结算的实际扣费 */
    private Integer actualCredits;
    private String audioUrl;
    private String videoUrl;
    private String coverUrl;
    private Integer durationSeconds;
    /** 生成引擎：omni 口型同步（OmniHuman 2.0） / local 极速模板 */
    private String engine;
    /** 外部服务任务编号（OmniHuman 2.0 task_id） */
    private String providerTaskId;
    /** PENDING / GENERATING / DONE / FAILED */
    private String status;
    private String errorMsg;
    /** 生成前冻结的额度流水 id，成功后按成片时长结算，失败自动退回 */
    private Long holdId;
    private LocalDateTime createdAt;
    private LocalDateTime finishedAt;
}
