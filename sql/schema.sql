-- HearYou (听见你) Enterprise Database Schema
-- MySQL 8.0+ | UTF8MB4 | Sensitive fields stored with AES-256-GCM application-layer encryption

CREATE DATABASE IF NOT EXISTS hearyou DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
USE hearyou;

-- 1. 用户表 (RBAC: USER / COUNSELOR / ADMIN)
CREATE TABLE IF NOT EXISTS sys_user (
    id              BIGINT PRIMARY KEY AUTO_INCREMENT,
    user_code       VARCHAR(64)  NOT NULL UNIQUE COMMENT '脱敏业务用户编号',
    username        VARCHAR(64)  NOT NULL UNIQUE,
    password_hash   VARCHAR(255) NOT NULL,
    role            VARCHAR(32)  NOT NULL DEFAULT 'USER' COMMENT 'USER / COUNSELOR / ADMIN',
    campus          VARCHAR(64)  DEFAULT 'MAIN' COMMENT '校区标识',
    created_at      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
) ENGINE=InnoDB COMMENT='系统用户与角色表';

-- 2. 会话表
CREATE TABLE IF NOT EXISTS chat_session (
    id              BIGINT PRIMARY KEY AUTO_INCREMENT,
    session_id      VARCHAR(64)  NOT NULL UNIQUE,
    user_id         BIGINT       NOT NULL,
    title           VARCHAR(128) DEFAULT '新对话',
    last_risk_level VARCHAR(16)  DEFAULT 'LOW' COMMENT 'LOW / MIDDLE / HIGH',
    created_at      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    INDEX idx_user_updated (user_id, updated_at DESC)
) ENGINE=InnoDB COMMENT='对话会话表';

-- 3. 对话归档表 (Kafka 异步落库，敏感对话正文 AES-256-GCM 加密存储)
CREATE TABLE IF NOT EXISTS chat_record (
    id                  BIGINT PRIMARY KEY AUTO_INCREMENT,
    session_id          VARCHAR(64)  NOT NULL,
    user_id             BIGINT       NOT NULL,
    role                VARCHAR(16)  NOT NULL COMMENT 'USER / ASSISTANT',
    content_encrypted   TEXT         NOT NULL COMMENT 'AES-256-GCM 加密后的对话文本',
    intent              VARCHAR(16)  DEFAULT 'CHAT' COMMENT 'CHAT / CONSULT / RISK',
    emotion_label       VARCHAR(16)  DEFAULT 'NORMAL' COMMENT 'NORMAL / ANXIETY / DEPRESSION / HIGH_RISK',
    fusion_score        DECIMAL(4,2) DEFAULT 0.00 COMMENT '动态归一化融合得分',
    ttft_ms             INT          DEFAULT NULL COMMENT '首字响应耗时(ms)',
    created_at          DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_session_created (session_id, created_at),
    INDEX idx_user_intent (user_id, intent, created_at)
) ENGINE=InnoDB COMMENT='加密对话记录表';

-- 4. 危机干预工单表 (替代明文 Excel，task_id 唯一键保证重试幂等)
CREATE TABLE IF NOT EXISTS crisis_ticket (
    id                      BIGINT PRIMARY KEY AUTO_INCREMENT,
    ticket_no               VARCHAR(64)  NOT NULL UNIQUE COMMENT '工单号',
    task_id                 VARCHAR(64)  NOT NULL UNIQUE COMMENT '全局唯一幂等任务ID',
    session_id              VARCHAR(64)  NOT NULL,
    user_id                 BIGINT       NOT NULL,
    risk_level              VARCHAR(16)  NOT NULL COMMENT 'MIDDLE / HIGH',
    risk_score              DECIMAL(4,2) NOT NULL,
    trigger_source          VARCHAR(32)  NOT NULL COMMENT 'L1_HARD_RULE / L2_SEMANTIC / FUSION',
    summary_encrypted       TEXT         NOT NULL COMMENT 'AES-256-GCM 加密后的脱敏风险摘要',
    status                  VARCHAR(32)  NOT NULL DEFAULT 'PENDING_ACK' COMMENT 'PENDING_ACK / ACKED / ESCALATED_CRITICAL / RESOLVED',
    escalation_level        TINYINT      NOT NULL DEFAULT 1 COMMENT '1=主值班, 2=备岗/值班群, 3=主管兜底',
    assigned_counselor_id   BIGINT       DEFAULT NULL,
    acked_by                VARCHAR(64)  DEFAULT NULL,
    acked_at                DATETIME     DEFAULT NULL,
    created_at              DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at              DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    INDEX idx_status_escalation (status, escalation_level, created_at),
    INDEX idx_user_created (user_id, created_at DESC)
) ENGINE=InnoDB COMMENT='心理危机干预工单与ACK状态机表';

-- 5. 值班排班表 (配置化解耦：测试环境用 Mock Webhook，生产环境直接导入真实排班)
CREATE TABLE IF NOT EXISTS on_call_roster (
    id              BIGINT PRIMARY KEY AUTO_INCREMENT,
    counselor_code  VARCHAR(64)  NOT NULL UNIQUE,
    display_name    VARCHAR(64)  NOT NULL,
    escalation_level TINYINT     NOT NULL COMMENT '1=主值班, 2=备岗/值班群, 3=主管兜底',
    specialty       VARCHAR(128) DEFAULT 'CRISIS_INTERVENTION',
    campus          VARCHAR(64)  DEFAULT 'MAIN',
    channel_type    VARCHAR(32)  NOT NULL DEFAULT 'FEISHU_WEBHOOK' COMMENT 'FEISHU_WEBHOOK / WECOM_WEBHOOK / EMAIL',
    webhook_or_addr VARCHAR(512) NOT NULL COMMENT '通知目标地址(测试环境使用环境变量或Mock占位)',
    is_on_duty      TINYINT(1)   NOT NULL DEFAULT 1,
    created_at      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_duty_level (is_on_duty, escalation_level, campus)
) ENGINE=InnoDB COMMENT='三级On-Call值班排班表';

-- 6. 敏感数据访问与导出审计日志表
CREATE TABLE IF NOT EXISTS audit_log (
    id              BIGINT PRIMARY KEY AUTO_INCREMENT,
    operator_id     BIGINT       NOT NULL,
    operator_role   VARCHAR(32)  NOT NULL,
    action          VARCHAR(64)  NOT NULL COMMENT 'VIEW_TICKET / ACK_TICKET / EXPORT_DESENSITIZED_REPORT',
    target_id       VARCHAR(64)  NOT NULL,
    client_ip       VARCHAR(64)  DEFAULT NULL,
    detail          VARCHAR(255) DEFAULT NULL,
    created_at      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_operator_time (operator_id, created_at DESC)
) ENGINE=InnoDB COMMENT='隐私访问与操作审计日志表';

-- 7. 告警推送死信表 (阶梯重试耗尽后落库供人工督办)
CREATE TABLE IF NOT EXISTS alert_dead_letter (
    id              BIGINT PRIMARY KEY AUTO_INCREMENT,
    ticket_no       VARCHAR(64)  NOT NULL,
    escalation_level TINYINT     NOT NULL,
    target_channel  VARCHAR(32)  NOT NULL,
    payload_json    TEXT         NOT NULL,
    error_message   VARCHAR(512) DEFAULT NULL,
    retry_count     INT          NOT NULL DEFAULT 0,
    resolved        TINYINT(1)   NOT NULL DEFAULT 0,
    created_at      DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_resolved_time (resolved, created_at DESC)
) ENGINE=InnoDB COMMENT='告警推送死信表';
