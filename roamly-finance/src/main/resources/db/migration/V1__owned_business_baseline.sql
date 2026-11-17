-- Business structure from monolith 61530c8. No seed data, DROP or cross-database SQL.
-- Each service must execute this migration using its own database account.

CREATE TABLE `payment_transaction` (
  `id` bigint UNSIGNED NOT NULL COMMENT '支付交易ID',
  `order_id` bigint NOT NULL COMMENT '订单ID',
  `user_id` bigint UNSIGNED NOT NULL COMMENT '消费者ID',
  `idempotency_key` varchar(128) NOT NULL COMMENT '支付幂等键',
  `provider` varchar(16) NOT NULL COMMENT '支付渠道：MOCK模拟、WECHAT微信',
  `status` varchar(32) NOT NULL COMMENT '支付状态：PENDING待支付、SUCCEEDED支付成功、FAILED支付失败、CLOSED已关闭、PARTIALLY_REFUNDED部分退款、REFUNDED已退款',
  `amount` bigint UNSIGNED NOT NULL COMMENT '支付金额，单位分',
  `failure_reason` varchar(255) NULL COMMENT '失败原因',
  `created_time` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_time` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE INDEX `uk_payment_transaction_order_key` (`order_id`,`idempotency_key`),
  INDEX `idx_payment_transaction_order_status` (`order_id`,`status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='订单支付交易';

CREATE TABLE `voucher_refund` (
  `id` bigint UNSIGNED NOT NULL COMMENT '退款ID',
  `voucher_id` bigint UNSIGNED NOT NULL COMMENT '兼容字段：本次申请第一张用户券ID，业务集合以明细表为准',
  `order_id` bigint NOT NULL COMMENT '订单ID',
  `user_id` bigint UNSIGNED NOT NULL COMMENT '消费者ID',
  `shop_id` bigint UNSIGNED NULL COMMENT '门店快照',
  `source` varchar(16) NOT NULL DEFAULT 'CONSUMER' COMMENT '申请来源：CONSUMER消费者、MERCHANT商户、ADMIN管理员',
  `applicant_id` bigint UNSIGNED NULL COMMENT '申请人账号ID',
  `amount` bigint UNSIGNED NOT NULL COMMENT '退款金额，单位分',
  `status` varchar(16) NOT NULL COMMENT 'REQUESTED已申请、PROCESSING处理中、SUCCEEDED退款成功、FAILED退款失败、REJECTED退款被拒',
  `reason` varchar(255) NULL,
  `description` varchar(100) NULL COMMENT '消费者退款说明',
  `reject_reason` varchar(500) NULL COMMENT '平台驳回原因',
  `failure_code` varchar(64) NULL COMMENT '渠道失败编码',
  `failure_message` varchar(500) NULL COMMENT '渠道失败说明',
  `provider_refund_no` varchar(128) NULL COMMENT '渠道退款单号',
  `decision_status` varchar(24) NOT NULL DEFAULT 'PENDING_REVIEW' COMMENT '审核状态：PENDING_REVIEW、AUTO_APPROVED、MANUAL_APPROVED、REJECTED',
  `execution_status` varchar(24) NOT NULL DEFAULT 'WAITING_EXECUTION' COMMENT '渠道执行：WAITING_EXECUTION、PROCESSING、SUCCESS、PARTIAL_SUCCESS、FAILED、RETRY_WAITING、MANUAL_REQUIRED；拒绝兼容NOT_STARTED',
  `ticket_id` bigint UNSIGNED NULL COMMENT '关联客服工单ID',
  `execution_started_time` timestamp NULL COMMENT '渠道开始处理时间',
  `last_failure_time` timestamp NULL COMMENT '最近渠道失败时间',
  `retry_count` int UNSIGNED NOT NULL DEFAULT 0 COMMENT '渠道重试次数',
  `approved_amount` bigint UNSIGNED NULL COMMENT '最终批准金额，单位分',
  `payment_provider` varchar(32) NULL COMMENT '原支付渠道',
  `current_handler_id` bigint UNSIGNED NULL COMMENT '当前平台处理人ID',
  `reviewer_admin_id` bigint UNSIGNED NULL COMMENT '人工审核管理员ID',
  `review_note` varchar(500) NULL COMMENT '人工审核说明',
  `version` int UNSIGNED NOT NULL DEFAULT 0 COMMENT '状态版本',
  `idempotency_key` varchar(128) NOT NULL,
  `requested_time` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `approved_time` timestamp NULL,
  `processed_time` timestamp NULL,
  `created_time` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_time` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE INDEX `uk_voucher_refund_idempotency` (`idempotency_key`),
  INDEX `idx_voucher_refund_order_status` (`order_id`,`status`),
  INDEX `idx_voucher_refund_user_time` (`user_id`,`created_time`),
  INDEX `idx_voucher_refund_workbench` (`decision_status`,`execution_status`,`requested_time`,`id`),
  INDEX `idx_voucher_refund_handler` (`current_handler_id`,`execution_status`,`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='退款申请主表';

CREATE TABLE `voucher_refund_item` (
  `id` bigint UNSIGNED NOT NULL COMMENT '退款明细ID',
  `refund_id` bigint UNSIGNED NOT NULL COMMENT '退款申请ID',
  `voucher_id` bigint UNSIGNED NOT NULL COMMENT '用户券ID',
  `order_item_id` bigint UNSIGNED NULL COMMENT '订单明细ID，逻辑关联',
  `redeemed` tinyint UNSIGNED NOT NULL DEFAULT 0 COMMENT '是否已核销：0否、1是',
  `sale_amount` bigint UNSIGNED NOT NULL DEFAULT 0 COMMENT '商品售价分摊，单位分',
  `customer_paid_amount` bigint UNSIGNED NOT NULL DEFAULT 0 COMMENT '顾客实付分摊，单位分',
  `platform_subsidy_amount` bigint UNSIGNED NOT NULL DEFAULT 0 COMMENT '平台补贴分摊，单位分',
  `merchant_subsidy_amount` bigint UNSIGNED NOT NULL DEFAULT 0 COMMENT '商家补贴分摊，单位分',
  `service_fee_amount` bigint UNSIGNED NOT NULL DEFAULT 0 COMMENT '服务费快照，单位分',
  `refundable_amount` bigint UNSIGNED NOT NULL DEFAULT 0 COMMENT '可退金额，单位分',
  `refund_amount` bigint UNSIGNED NOT NULL DEFAULT 0 COMMENT '实际退款金额，单位分',
  `status` varchar(24) NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING待执行、PROCESSING处理中、SUCCESS成功、FAILED失败',
  `reversed_income_amount` bigint NOT NULL DEFAULT 0 COMMENT '已核销收入冲回，单位分',
  `refunded_service_fee_amount` bigint UNSIGNED NOT NULL DEFAULT 0 COMMENT '返还服务费，单位分',
  `created_time` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_time` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE INDEX `uk_voucher_refund_item_voucher` (`refund_id`,`voucher_id`),
  INDEX `idx_voucher_refund_item_voucher_status` (`voucher_id`,`status`,`id`),
  INDEX `idx_voucher_refund_item_refund_status` (`refund_id`,`status`,`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='退款逐券明细';

CREATE TABLE `voucher_refund_attempt` (
  `id` bigint UNSIGNED NOT NULL COMMENT '退款执行尝试ID',
  `refund_id` bigint UNSIGNED NOT NULL COMMENT '退款申请ID',
  `refund_item_id` bigint UNSIGNED NULL COMMENT '退款明细ID',
  `idempotency_key` varchar(128) NOT NULL COMMENT '渠道幂等键',
  `status` varchar(24) NOT NULL COMMENT 'WAITING、PROCESSING、SUCCESS、FAILED、RETRY_WAITING、MANUAL_REQUIRED',
  `mock_scenario` varchar(32) NULL COMMENT 'SUCCESS、FAIL_ONCE、ALWAYS_FAIL、DELAYED',
  `request_amount` bigint UNSIGNED NOT NULL DEFAULT 0 COMMENT '请求金额，单位分',
  `provider_refund_no` varchar(128) NULL COMMENT 'Mock 渠道退款单号',
  `failure_code` varchar(64) NULL,
  `failure_message` varchar(500) NULL,
  `retry_count` int UNSIGNED NOT NULL DEFAULT 0,
  `lease_owner` varchar(128) NULL,
  `lease_until` timestamp NULL,
  `next_retry_at` timestamp NULL,
  `started_time` timestamp NULL,
  `finished_time` timestamp NULL,
  `created_time` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_time` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE INDEX `uk_voucher_refund_attempt_key` (`idempotency_key`),
  INDEX `idx_voucher_refund_attempt_queue` (`status`,`next_retry_at`,`lease_until`,`id`),
  INDEX `idx_voucher_refund_attempt_refund` (`refund_id`,`created_time`,`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='退款渠道执行尝试';

CREATE TABLE `commission_rule` (
  `id` bigint UNSIGNED NOT NULL COMMENT '佣金规则ID',
  `shop_id` bigint UNSIGNED NULL COMMENT '空值表示平台默认规则',
  `rate_bps` int UNSIGNED NOT NULL COMMENT '佣金费率，基点0至10000',
  `effective_from` timestamp NOT NULL,
  `effective_to` timestamp NULL,
  `version` int UNSIGNED NOT NULL DEFAULT 0,
  `create_time` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`), INDEX `idx_commission_rule_scope_time` (`shop_id`,`effective_from`,`effective_to`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='平台与门店佣金规则';

CREATE TABLE `fund_ledger_entry` (
  `id` bigint UNSIGNED NOT NULL COMMENT '账本分录ID',
  `shop_id` bigint UNSIGNED NULL,
  `order_id` bigint NULL,
  `voucher_id` bigint UNSIGNED NULL,
  `business_event_id` varchar(128) NOT NULL,
  `entry_type` varchar(32) NOT NULL COMMENT 'PAYMENT_FROZEN支付冻结、REDEMPTION_RECOGNIZED核销确认、COMMISSION_RECOGNIZED佣金确认、REFUND_REVERSED退款冲回、REDEMPTION_REVERSED核销撤销、COMMISSION_REVERSED佣金冲回',
  `account_side` varchar(16) NOT NULL COMMENT 'CREDIT贷方、DEBIT借方',
  `amount` bigint NOT NULL COMMENT '金额，单位分，可为负数',
  `commission_rate_bps` int UNSIGNED NULL COMMENT '兼容字段：服务费率基点',
  `service_fee_base_amount` bigint UNSIGNED NULL COMMENT '服务费基数快照，单位分',
  `occurred_time` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `create_time` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`), UNIQUE INDEX `uk_fund_ledger_event_side` (`business_event_id`,`entry_type`,`account_side`), INDEX `idx_fund_ledger_shop_time` (`shop_id`,`occurred_time`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='不可变资金账本分录';

CREATE TABLE `settlement_batch` (
  `id` bigint UNSIGNED NOT NULL COMMENT '结算批次ID',
  `shop_id` bigint UNSIGNED NOT NULL,
  `settlement_date` date NOT NULL,
  `status` varchar(16) NOT NULL COMMENT 'PROCESSING处理中、SUCCEEDED结算成功、FAILED结算失败',
  `total_amount` bigint NOT NULL DEFAULT 0,
  `failure_reason` varchar(255) NULL,
  `version` int UNSIGNED NOT NULL DEFAULT 0,
  `processed_time` timestamp NULL,
  `create_time` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`), UNIQUE INDEX `uk_settlement_batch_shop_date` (`shop_id`,`settlement_date`), INDEX `idx_settlement_batch_status_date` (`status`,`settlement_date`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='T+1结算批次';

CREATE TABLE `settlement_item` (
  `id` bigint UNSIGNED NOT NULL COMMENT '结算明细ID',
  `batch_id` bigint UNSIGNED NOT NULL,
  `ledger_entry_id` bigint UNSIGNED NOT NULL,
  `amount` bigint NOT NULL,
  PRIMARY KEY (`id`), UNIQUE INDEX `uk_settlement_item_batch_ledger` (`batch_id`,`ledger_entry_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='结算批次明细';

CREATE TABLE `settlement_attempt` (
  `id` bigint UNSIGNED NOT NULL COMMENT '结算执行尝试ID',
  `batch_id` bigint UNSIGNED NOT NULL COMMENT '结算批次ID',
  `idempotency_key` varchar(128) NOT NULL COMMENT '结算幂等键',
  `status` varchar(24) NOT NULL COMMENT 'WAITING、PROCESSING、SUCCESS、FAILED、RETRY_WAITING、MANUAL_REQUIRED',
  `request_amount` bigint NOT NULL DEFAULT 0 COMMENT '请求金额，单位分',
  `mock_scenario` varchar(32) NULL COMMENT 'Mock 场景',
  `provider_reference` varchar(128) NULL COMMENT 'Mock 渠道流水号',
  `failure_reason` varchar(500) NULL,
  `retry_count` int UNSIGNED NOT NULL DEFAULT 0,
  `lease_owner` varchar(128) NULL,
  `lease_until` timestamp NULL,
  `next_retry_at` timestamp NULL,
  `started_time` timestamp NULL,
  `finished_time` timestamp NULL,
  `created_time` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_time` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE INDEX `uk_settlement_attempt_key` (`idempotency_key`),
  INDEX `idx_settlement_attempt_queue` (`status`,`next_retry_at`,`lease_until`,`id`),
  INDEX `idx_settlement_attempt_batch` (`batch_id`,`created_time`,`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='结算渠道执行尝试';

