CREATE TABLE IF NOT EXISTS ai_usage_event (
    env_code VARCHAR(12) NOT NULL,
    call_id CHAR(36) NOT NULL,
    model VARCHAR(80) NOT NULL,
    model_role VARCHAR(8) NOT NULL,
    revision_id BIGINT NOT NULL,
    started_ms BIGINT NOT NULL,
    elapsed_ms BIGINT NOT NULL,
    total_tokens BIGINT NULL,
    outcome VARCHAR(16) NOT NULL,
    PRIMARY KEY(env_code, call_id),
    KEY idx_usage_day(env_code, started_ms)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
