-- ============================================================
-- 智能客服平台 初始化脚本（幂等，可重复执行）
-- 用法：mysql -uroot -p < sql/init.sql
-- ============================================================
CREATE DATABASE IF NOT EXISTS smart_cs DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_general_ci;
USE smart_cs;

-- 应用账号（已存在则跳过，权限每次补齐）
CREATE USER IF NOT EXISTS 'boot'@'%' IDENTIFIED BY '123456';
CREATE USER IF NOT EXISTS 'boot'@'localhost' IDENTIFIED BY '123456';
GRANT ALL PRIVILEGES ON smart_cs.* TO 'boot'@'%';
GRANT ALL PRIVILEGES ON smart_cs.* TO 'boot'@'localhost';
FLUSH PRIVILEGES;

-- ------------------------------------------------------------
-- 用户：USER=普通用户 AGENT=人工坐席 ADMIN=管理员
-- 密码统一 123456（BCrypt）
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS sys_user (
    id         BIGINT       NOT NULL AUTO_INCREMENT,
    username   VARCHAR(50)  NOT NULL,
    password   VARCHAR(100) NOT NULL,
    nickname   VARCHAR(50)  NOT NULL,
    role       VARCHAR(20)  NOT NULL DEFAULT 'USER',
    created_at DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_username (username)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

INSERT IGNORE INTO sys_user (id, username, password, nickname, role) VALUES
 (1, 'user1',  '$2a$10$DSYECGc/hrREbrPUIEL7h.pBAuY0SWSQTVNk8YNpo0.COKKEYjwNq', '测试用户', 'USER'),
 (2, 'agent1', '$2a$10$DSYECGc/hrREbrPUIEL7h.pBAuY0SWSQTVNk8YNpo0.COKKEYjwNq', '坐席小王', 'AGENT'),
 (3, 'admin',  '$2a$10$DSYECGc/hrREbrPUIEL7h.pBAuY0SWSQTVNk8YNpo0.COKKEYjwNq', '管理员',   'ADMIN');

-- ------------------------------------------------------------
-- 会话
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS chat_session (
    id         VARCHAR(40)  NOT NULL,
    user_id    BIGINT       NOT NULL,
    title      VARCHAR(100) DEFAULT NULL,
    status     VARCHAR(20)  NOT NULL DEFAULT 'BOT',   -- BOT / WAITING / HUMAN / CLOSED
    agent_id   BIGINT       DEFAULT NULL,
    created_at DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_user (user_id),
    KEY idx_status (status)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

-- ------------------------------------------------------------
-- 消息
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS chat_message (
    id         BIGINT       NOT NULL AUTO_INCREMENT,
    session_id VARCHAR(40)  NOT NULL,
    role       VARCHAR(20)  NOT NULL,                 -- user / assistant / agent / system
    content    TEXT         NOT NULL,
    created_at DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_session (session_id, id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

-- ------------------------------------------------------------
-- 工单：待处理 -> 处理中 -> 已解决 -> 已关闭
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS ticket (
    id          BIGINT       NOT NULL AUTO_INCREMENT,
    session_id  VARCHAR(40)  NOT NULL,
    user_id     BIGINT       NOT NULL,
    agent_id    BIGINT       DEFAULT NULL,
    type        VARCHAR(50)  NOT NULL DEFAULT 'OTHER',
    summary     TEXT         NOT NULL,
    status      VARCHAR(20)  NOT NULL DEFAULT 'PENDING',
    created_at  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_status (status),
    KEY idx_session (session_id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

-- ------------------------------------------------------------
-- 演示订单：订单查询工具型意图的数据源（生产应接订单中心 RPC）
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS demo_order (
    id            BIGINT       NOT NULL AUTO_INCREMENT,
    order_no      VARCHAR(20)  NOT NULL,
    user_id       BIGINT       NOT NULL,
    status        VARCHAR(20)  NOT NULL,              -- PAID / SHIPPED / SIGNED
    refund_status VARCHAR(20)  DEFAULT NULL,          -- NULL / REVIEWING / REFUNDING / REFUNDED
    created_at    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_order_no (order_no)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

INSERT IGNORE INTO demo_order (id, order_no, user_id, status, refund_status) VALUES
 (1, '1234567890123', 1, 'SIGNED',  'REFUNDING'),
 (2, '9876543210123', 1, 'SIGNED',  NULL),
 (3, '1111222233334', 1, 'SHIPPED', NULL);
