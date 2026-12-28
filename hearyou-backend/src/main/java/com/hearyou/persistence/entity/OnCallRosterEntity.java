package com.hearyou.persistence.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("on_call_roster")
public class OnCallRosterEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String counselorCode;
    private String displayName;
    private Integer escalationLevel;
    private String specialty;
    private String campus;
    private String channelType;
    private String webhookOrAddr;
    private Boolean isOnDuty;
    private LocalDateTime createdAt;
}
