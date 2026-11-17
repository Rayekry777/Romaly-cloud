-- 商户自然日资金查询只扫描当前门店和处理时间区间，不改变退款业务事实。
ALTER TABLE `voucher_refund`
  ADD INDEX `idx_voucher_refund_shop_processed` (`shop_id`,`processed_time`,`id`);
