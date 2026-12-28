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
@TableName(value = "chat_record", autoResultMap = true)
public class ChatRecordEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String sessionId;
    private Long userId;
    private String role;

    @TableField(value = "content_encrypted", typeHandler = AesStringTypeHandler.class)
    private String content;

    private String intent;
    private String emotionLabel;
    private BigDecimal fusionScore;
    private Integer ttftMs;
    private LocalDateTime createdAt;
}
