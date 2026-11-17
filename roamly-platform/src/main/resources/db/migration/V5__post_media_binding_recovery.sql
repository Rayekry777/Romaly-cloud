-- Durable coordination for content post media. No cross-database key or destructive statement.
CREATE TABLE media_post_binding_state (
  post_id BIGINT UNSIGNED NOT NULL,
  operation_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  owner_user_id BIGINT UNSIGNED NOT NULL,
  previous_media_ids JSON NOT NULL,
  target_media_ids JSON NOT NULL,
  state VARCHAR(16) NOT NULL,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  PRIMARY KEY (post_id),
  UNIQUE KEY uk_post_media_operation (operation_id),
  CONSTRAINT chk_post_media_binding_state CHECK (state IN ('PREPARED','COMMITTED','ROLLED_BACK'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='动态媒体跨服务绑定恢复状态';
