package com.roamly.finance.channel;

/** 结算渠道规范化结果。 */
public record FinanceSettlementGatewayResult(Status status, String providerReference,
        String failureReason) {
    public enum Status { SUCCESS, RETRYABLE_FAILURE }
}
