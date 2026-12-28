package com.hearyou.persistence.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("alert_dead_letter")
public class AlertDeadLetterEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String ticketNo;
    private Integer escalationLevel;
    private String targetChannel;
    private String payloadJson;
    private String errorMessage;
    private Integer retryCount;
    private Boolean resolved;
    private LocalDateTime createdAt;
}
