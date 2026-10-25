-- Refund eligibility is fixed when a voucher is issued; finance never reads product tables.
ALTER TABLE `user_voucher`
  ADD COLUMN `refund_anytime` tinyint(1) UNSIGNED NOT NULL DEFAULT 0
    COMMENT '发券时是否支持随时退' AFTER `customer_paid_amount`,
  ADD COLUMN `refund_expired` tinyint(1) UNSIGNED NOT NULL DEFAULT 0
    COMMENT '发券时是否支持过期退' AFTER `refund_anytime`;
