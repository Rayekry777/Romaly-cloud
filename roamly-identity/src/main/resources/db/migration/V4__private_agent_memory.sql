CREATE TABLE `user_agent_settings` (
  user_id BIGINT UNSIGNED NOT NULL PRIMARY KEY,
  learning_enabled BOOLEAN NOT NULL DEFAULT TRUE,
  memory_version BIGINT NOT NULL DEFAULT 0,
  cleared_at BIGINT NOT NULL DEFAULT 0 COMMENT '早于或等于此毫秒的事件不可学习'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='消费者私有记忆学习设置';

CREATE TABLE `user_agent_preference` (
  user_id BIGINT UNSIGNED NOT NULL,
  preference_key VARCHAR(32) NOT NULL,
  preference_value VARCHAR(32) NULL COMMENT '预定义值，删除后为空',
  source VARCHAR(16) NOT NULL,
  revision BIGINT NOT NULL,
  forget_before BIGINT NOT NULL DEFAULT 0,
  updated_at BIGINT NOT NULL,
  PRIMARY KEY (user_id, preference_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='本人编辑、长期表达及防回填标记';

CREATE TABLE `user_agent_signal` (
  user_id BIGINT UNSIGNED NOT NULL,
  source VARCHAR(16) NOT NULL,
  event_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  feature_key VARCHAR(32) NULL COMMENT '清除后仅保留去重标识',
  occurred_at BIGINT NOT NULL,
  expires_at BIGINT NOT NULL,
  PRIMARY KEY (user_id, source, event_id),
  INDEX idx_agent_signal_recent (user_id, feature_key, occurred_at),
  INDEX idx_agent_signal_expiry (expires_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='有限期浏览与收藏证据，不存转写和位置';

CREATE TABLE `user_shop_favorite` (
  user_id BIGINT UNSIGNED NOT NULL,
  shop_id BIGINT UNSIGNED NOT NULL,
  created_at BIGINT NOT NULL,
  PRIMARY KEY (user_id, shop_id),
  INDEX idx_shop_favorite_latest (user_id, created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='消费者收藏的门店';
