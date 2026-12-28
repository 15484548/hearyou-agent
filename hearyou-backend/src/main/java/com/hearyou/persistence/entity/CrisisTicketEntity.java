package com.hearyou.persistence.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.hearyou.persistence.AesStringTypeHandler;
import lombok.Data;

import java.math.BigDecimal;
import java.time.LocalDateTime;

@Data
@TableName(value = "crisis_ticket", autoResultMap = true)
public class CrisisTicketEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String ticketNo;
    private String taskId;
    private String sessionId;
    private Long userId;
    private String riskLevel;
    private BigDecimal riskScore;
    private String triggerSource;

    @TableField(value = "summary_encrypted", typeHandler = AesStringTypeHandler.class)
    private String summary;

    private String status;
    private Integer escalationLevel;
    private Long assignedCounselorId;
    private String ackedBy;
    private LocalDateTime ackedAt;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
