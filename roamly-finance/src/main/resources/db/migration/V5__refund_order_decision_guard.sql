-- Serializes review decisions for refunds that belong to the same immutable order snapshot.
-- The row contains no business state and is never deleted during normal operation.
CREATE TABLE `refund_order_decision_guard` (
  `order_id` bigint NOT NULL COMMENT '订单ID，与voucher_refund.order_id一致',
  `created_time` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`order_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='同订单退款审核串行协调';
