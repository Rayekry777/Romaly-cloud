-- A preview token is a one-shot authorization. The hash is retained so Redis loss or a retry
-- cannot create a second redemption for the same preview.
ALTER TABLE `voucher_redemption`
  ADD COLUMN `preview_token_hash` char(64) NULL COMMENT '核销预览令牌SHA-256摘要' AFTER `idempotency_key`,
  ADD UNIQUE INDEX `uk_voucher_redemption_preview_token` (`preview_token_hash`);
