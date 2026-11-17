ALTER TABLE shop
  ADD COLUMN discovery_version BIGINT UNSIGNED NOT NULL DEFAULT 0
    COMMENT '发现投影聚合版本，独立于门店治理乐观锁' AFTER version;

UPDATE shop SET discovery_version=version, update_time=update_time;
