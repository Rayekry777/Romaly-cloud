-- Service-local infrastructure only. No shared entity, business table or cross-database access.
CREATE TABLE undo_log (
  branch_id BIGINT NOT NULL,
  xid VARCHAR(128) NOT NULL,
  context VARCHAR(128) NOT NULL,
  rollback_info LONGBLOB NOT NULL,
  log_status INT NOT NULL,
  log_created DATETIME(6) NOT NULL,
  log_modified DATETIME(6) NOT NULL,
  UNIQUE KEY ux_undo_log (xid, branch_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE event_outbox (
  event_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
  event_type VARCHAR(96) NOT NULL,
  aggregate_type VARCHAR(64) NOT NULL,
  aggregate_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  aggregate_version BIGINT NOT NULL,
  occurred_at DATETIME(6) NOT NULL,
  trace_id VARCHAR(128) NOT NULL,
  producer_service VARCHAR(64) NOT NULL,
  topic VARCHAR(96) NOT NULL,
  payload JSON NOT NULL,
  global_xid VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NULL,
  global_outcome VARCHAR(16) NOT NULL,
  outcome_evidence VARCHAR(255) NULL,
  delivery_state VARCHAR(16) NOT NULL DEFAULT 'PENDING',
  attempts INT NOT NULL DEFAULT 0,
  available_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  lease_token VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
  lease_until DATETIME(6) NULL,
  confirmed_at DATETIME(6) NULL,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  CONSTRAINT ck_outbox_version CHECK (aggregate_version >= 0),
  CONSTRAINT ck_outbox_outcome CHECK (global_outcome IN ('COMMITTED','UNKNOWN','ROLLED_BACK')),
  CONSTRAINT ck_outbox_delivery CHECK (delivery_state IN ('PENDING','SENT','CONFIRMED','CANCELLED')),
  KEY ix_outbox_delivery (global_outcome, delivery_state, available_at, lease_until),
  KEY ix_outbox_xid (global_xid, global_outcome),
  KEY ix_outbox_aggregate (aggregate_type, aggregate_id, aggregate_version)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE event_consumption (
  consumer_name VARCHAR(96) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  event_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  aggregate_type VARCHAR(64) NOT NULL,
  aggregate_id VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  aggregate_version BIGINT NOT NULL,
  consumed_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  PRIMARY KEY (consumer_name, event_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE command_deduplication (
  caller_service VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  command_type VARCHAR(96) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  idempotency_key VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  request_fingerprint CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
  response_json JSON NULL,
  completed_at DATETIME(6) NULL,
  created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  PRIMARY KEY (caller_service, command_type, idempotency_key)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
