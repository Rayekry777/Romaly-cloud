package com.roamly.finance.dto;

/** 事务外结算渠道调用所需的不可变任务快照。 */
public record FinanceSettlementExecutionTask(long attemptId, String idempotencyKey,
        long amount, int attemptNumber, String scenario) {}
