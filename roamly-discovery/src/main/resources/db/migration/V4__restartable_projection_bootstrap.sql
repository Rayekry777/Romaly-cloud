ALTER TABLE shop_discovery_projection
  ADD COLUMN bootstrap_run_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL AFTER projected_at,
  ADD KEY idx_shop_discovery_bootstrap (bootstrap_run_id,projected_at,shop_id);

ALTER TABLE product_discovery_projection
  ADD COLUMN bootstrap_run_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL AFTER projected_at,
  ADD KEY idx_product_discovery_bootstrap (bootstrap_run_id,projected_at,product_id);

ALTER TABLE discovery_projection_checkpoint
  ADD COLUMN run_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
  ADD COLUMN cursor_id BIGINT UNSIGNED NOT NULL DEFAULT 0,
  ADD COLUMN run_state VARCHAR(16) NOT NULL DEFAULT 'COMPLETE',
  ADD COLUMN started_at DATETIME(6) NULL,
  ADD COLUMN completed_at DATETIME(6) NULL,
  ADD CONSTRAINT chk_discovery_checkpoint_state
    CHECK (run_state IN ('RUNNING','COMPLETE'));
