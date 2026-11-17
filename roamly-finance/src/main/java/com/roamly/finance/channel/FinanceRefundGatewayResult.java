package com.roamly.finance.channel;

/** 退款渠道的规范化结果，不携带任何数据库对象。 */
public record FinanceRefundGatewayResult(Status status, String providerRefundNo,
        String failureCode, String failureMessage) {
    /** 当前支持的渠道结果。 */
    public enum Status { SUCCESS, RETRYABLE_FAILURE, PENDING }
}
