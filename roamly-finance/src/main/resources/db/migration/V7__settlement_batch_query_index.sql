-- 管理端按结算日期和ID稳定倒序分页，商户查询继续复用门店日期唯一索引。
CREATE INDEX `idx_settlement_batch_date_id`
    ON `settlement_batch` (`settlement_date`, `id`);
