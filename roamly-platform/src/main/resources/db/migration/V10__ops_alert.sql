CREATE TABLE IF NOT EXISTS ops_alert (
  id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
  env_code VARCHAR(12) NOT NULL,
  source_name VARCHAR(32) NOT NULL,
  fingerprint VARCHAR(120) NOT NULL,
  active_key VARCHAR(120) NULL,
  title VARCHAR(160) NOT NULL,
  severity VARCHAR(12) NOT NULL,
  first_ms BIGINT NOT NULL,
  last_ms BIGINT NOT NULL,
  recovered_ms BIGINT NULL,
  ack_by BIGINT NULL,
  ack_ms BIGINT NULL,
  UNIQUE KEY uk_ops_active (env_code, source_name, active_key),
  KEY idx_ops_recent (env_code, last_ms)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE IF NOT EXISTS ops_alert_read (
  alert_id BIGINT NOT NULL,
  admin_id BIGINT NOT NULL,
  read_ms BIGINT NOT NULL,
  PRIMARY KEY (alert_id,admin_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
