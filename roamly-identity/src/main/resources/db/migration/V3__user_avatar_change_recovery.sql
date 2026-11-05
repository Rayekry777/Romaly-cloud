-- Durable intent is committed before remote prepare; no foreign database reference.
CREATE TABLE user_avatar_change (
  operation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  user_id BIGINT UNSIGNED NOT NULL,
  media_id BIGINT UNSIGNED NOT NULL,
  previous_media_id BIGINT UNSIGNED NULL,
  previous_icon VARCHAR(512) NOT NULL,
  storage_path VARCHAR(512) NULL,
  stage VARCHAR(20) NOT NULL,
  lease_token CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  lease_until DATETIME(6) NOT NULL,
  active_user_id BIGINT UNSIGNED GENERATED ALWAYS AS
    (CASE WHEN stage IN ('INTENT','LOCAL_COMMITTED','ABORTING') THEN user_id ELSE NULL END) STORED,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  PRIMARY KEY (operation_id),
  UNIQUE KEY uk_user_avatar_active_user (active_user_id),
  KEY idx_user_avatar_recovery (stage,lease_until,operation_id),
  CONSTRAINT chk_user_avatar_change_stage CHECK
    (stage IN ('INTENT','LOCAL_COMMITTED','ABORTING','DONE','ABORTED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='消费者头像跨服务提交意图及租约恢复';
