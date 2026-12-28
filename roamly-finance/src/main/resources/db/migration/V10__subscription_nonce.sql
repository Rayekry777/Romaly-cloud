CREATE TABLE subscription_nonce (
    nonce varchar(40) CHARACTER SET ascii PRIMARY KEY,
    seen_at timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
    INDEX ix_subscription_nonce_time(seen_at)
);
