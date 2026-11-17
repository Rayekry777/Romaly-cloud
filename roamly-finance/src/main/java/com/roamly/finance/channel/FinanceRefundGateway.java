package com.roamly.finance.channel;

/** 退款渠道适配口；实现必须以渠道幂等键保证重复调用只产生一次退款。 */
public interface FinanceRefundGateway {
    /** 在数据库事务外请求退款并返回规范化结果。 */
    FinanceRefundGatewayResult refund(String idempotencyKey, long amount,
            int attemptNumber, String scenario);
}
