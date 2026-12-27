CREATE TABLE `agent_conversation` (
  conversation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
  user_id BIGINT UNSIGNED NOT NULL,
  create_request_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  city_code VARCHAR(32) NOT NULL,
  title VARCHAR(60) NOT NULL,
  revision BIGINT NOT NULL DEFAULT 0,
  active_turn_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
  generation BIGINT NOT NULL DEFAULT 0,
  created_at BIGINT NOT NULL,
  updated_at BIGINT NOT NULL,
  expires_at BIGINT NOT NULL,
  deleted_at BIGINT NULL,
  UNIQUE KEY uk_conversation_create (user_id, create_request_id),
  INDEX idx_conversation_recent (user_id, deleted_at, updated_at, conversation_id),
  INDEX idx_conversation_expiry (expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='本人对话，时间均为毫秒；删除后短暂保留空白标记';

CREATE TABLE `agent_conversation_message` (
  message_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
  conversation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  turn_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  `role` VARCHAR(16) NOT NULL,
  ordinal BIGINT NOT NULL,
  generation BIGINT NOT NULL,
  status VARCHAR(16) NOT NULL,
  content_json TEXT NOT NULL COMMENT '脱敏展示快照，不保存凭证或原始模型输出',
  last_seq BIGINT NOT NULL DEFAULT 0,
  created_at BIGINT NOT NULL,
  updated_at BIGINT NOT NULL,
  UNIQUE KEY uk_conversation_turn (conversation_id, turn_id, `role`),
  UNIQUE KEY uk_conversation_ordinal (conversation_id, ordinal)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='每轮问题与回答的最新可信片段';
