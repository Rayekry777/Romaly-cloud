-- Refund history must not depend on a later product projection or cross-service query.
ALTER TABLE `voucher_refund`
  ADD COLUMN `product_title` varchar(120) NULL
    COMMENT '申请时商品标题快照' AFTER `description`;
