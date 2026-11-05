-- One immutable operation history; a rollback tombstone fences a delayed prepare.
CREATE TABLE media_user_avatar_binding (
  operation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  owner_user_id BIGINT UNSIGNED NOT NULL,
  media_id BIGINT UNSIGNED NOT NULL,
  previous_media_id BIGINT UNSIGNED NULL,
  storage_path VARCHAR(512) NULL,
  original_expire_time DATETIME(6) NULL,
  state VARCHAR(16) NOT NULL,
  active_owner_id BIGINT UNSIGNED GENERATED ALWAYS AS
    (CASE WHEN state='PREPARED' THEN owner_user_id ELSE NULL END) STORED,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  PRIMARY KEY (operation_id),
  UNIQUE KEY uk_user_avatar_active_owner (active_owner_id),
  KEY idx_user_avatar_owner (owner_user_id,created_at),
  CONSTRAINT chk_user_avatar_binding_state CHECK (state IN ('PREPARED','COMMITTED','ROLLED_BACK'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='消费者头像绑定及取消恢复状态';
