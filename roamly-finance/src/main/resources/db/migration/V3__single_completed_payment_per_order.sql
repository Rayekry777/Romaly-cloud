-- A valid order owns at most one completed payment lifecycle, even if callers use different keys.
ALTER TABLE payment_transaction
  ADD COLUMN completed_order_id BIGINT GENERATED ALWAYS AS (
    CASE WHEN status IN ('SUCCEEDED', 'PARTIALLY_REFUNDED', 'REFUNDED') THEN order_id ELSE NULL END
  ) STORED COMMENT '完成支付生命周期的订单唯一键',
  ADD UNIQUE INDEX uk_payment_transaction_completed_order (completed_order_id);
