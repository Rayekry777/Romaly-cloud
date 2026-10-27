-- 同一不可变账本分录只能进入一个历史结算批次，防止并发生成重复出款。
CREATE UNIQUE INDEX `uk_settlement_item_ledger_entry`
    ON `settlement_item` (`ledger_entry_id`);
