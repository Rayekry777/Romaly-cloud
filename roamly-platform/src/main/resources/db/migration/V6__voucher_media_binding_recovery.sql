-- Durable coordination for product voucher media. No cross-database key or destructive statement.
CREATE TABLE business_media_voucher_binding_state (
  product_id BIGINT UNSIGNED NOT NULL,
  operation_id VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  merchant_account_id BIGINT UNSIGNED NOT NULL,
  previous_cover_media_id BIGINT UNSIGNED NULL,
  previous_detail_media_ids JSON NOT NULL,
  target_cover_media_id BIGINT UNSIGNED NULL,
  target_detail_media_ids JSON NOT NULL,
  state VARCHAR(16) NOT NULL,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  PRIMARY KEY (product_id),
  UNIQUE KEY uk_voucher_media_operation (operation_id),
  CONSTRAINT chk_voucher_media_binding_state CHECK (state IN ('PREPARED','COMMITTED','ROLLED_BACK'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='团购商品媒体跨服务绑定恢复状态';
