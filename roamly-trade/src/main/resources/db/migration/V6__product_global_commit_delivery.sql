-- Durable, service-local delivery of the explicit post-Seata commit proof to product.
CREATE TABLE product_global_commit_delivery (
  global_xid VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
  source_event_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  delivery_state VARCHAR(16) NOT NULL DEFAULT 'PENDING',
  attempts INT NOT NULL DEFAULT 0,
  available_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  lease_token VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
  lease_until DATETIME(6) NULL,
  last_failure_type VARCHAR(128) NULL,
  confirmed_at DATETIME(6) NULL,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
  CONSTRAINT ck_product_global_commit_delivery_state
    CHECK (delivery_state IN ('PENDING','PROCESSING','CONFIRMED')),
  CONSTRAINT ck_product_global_commit_delivery_attempts CHECK (attempts >= 0),
  UNIQUE KEY ux_product_global_commit_source_event (source_event_id),
  KEY ix_product_global_commit_due (delivery_state, available_at, lease_until)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
