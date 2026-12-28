ALTER TABLE subscription_log
    ADD COLUMN notice char(32) CHARACTER SET ascii COLLATE ascii_bin NULL,
    ADD COLUMN target_id bigint unsigned NULL,
    ADD UNIQUE KEY uk_subscription_notice(notice);
