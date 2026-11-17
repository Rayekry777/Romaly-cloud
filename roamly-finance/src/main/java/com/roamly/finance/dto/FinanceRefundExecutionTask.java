package com.roamly.finance.dto;

/** 已提交租约对应的事务外渠道调用快照。 */
public record FinanceRefundExecutionTask(long attemptId, String idempotencyKey,
        long requestAmount, int attemptNumber, String mockScenario) {}
