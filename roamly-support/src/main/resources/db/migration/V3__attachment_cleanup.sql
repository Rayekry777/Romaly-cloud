ALTER TABLE customer_service_attachment
    ADD COLUMN cleanup_after datetime NULL COMMENT '物理回收下次尝试时间',
    ADD COLUMN cleanup_attempts int NOT NULL DEFAULT 0 COMMENT '物理回收尝试次数',
    ADD INDEX idx_support_cleanup(status,cleanup_after,id);
