-- Mock On-Call Roster Initialization (SAFE FOR GITHUB - Replace placeholders via local test config)
USE hearyou;

INSERT INTO on_call_roster (counselor_code, display_name, escalation_level, specialty, campus, channel_type, webhook_or_addr, is_on_duty)
VALUES
    ('MOCK_L1_PRIMARY', '测试主值班咨询师(L1)', 1, 'CRISIS_INTERVENTION,ANXIETY', 'MAIN', 'FEISHU_WEBHOOK', 'https://open.feishu.cn/open-apis/bot/v2/hook/YOUR_L1_TEST_WEBHOOK', 1),
    ('MOCK_L2_BACKUP',  '测试备岗值班群(L2)',   2, 'CRISIS_INTERVENTION',         'MAIN', 'FEISHU_WEBHOOK', 'https://open.feishu.cn/open-apis/bot/v2/hook/YOUR_L2_TEST_WEBHOOK', 1),
    ('MOCK_L3_ADMIN',   '测试值班主管兜底(L3)', 3, 'ADMIN_ESCALATION',            'MAIN', 'EMAIL',          'mock_admin_escalation@example.com', 1)
ON DUPLICATE KEY UPDATE is_on_duty = VALUES(is_on_duty);
