CREATE TABLE IF NOT EXISTS ai_evaluation_report (
    env_code VARCHAR(16) NOT NULL,
    job_id VARCHAR(36) NOT NULL,
    actor_id BIGINT NOT NULL,
    started_ms BIGINT NOT NULL,
    expires_ms BIGINT NOT NULL,
    gate_key VARCHAR(64) NOT NULL,
    verdict VARCHAR(16) NOT NULL,
    payload LONGTEXT NOT NULL,
    PRIMARY KEY (env_code,job_id),
    INDEX idx_eval_owner (env_code,actor_id,started_ms),
    INDEX idx_eval_gate (env_code,gate_key,started_ms),
    INDEX idx_eval_expiry (env_code,expires_ms)
);
