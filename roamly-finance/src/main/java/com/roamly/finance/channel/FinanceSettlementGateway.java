package com.roamly.finance.channel;

/** 结算出款渠道端口；实现必须按幂等键保证重复调用不重复出款。 */
public interface FinanceSettlementGateway {
    /** 在数据库事务外执行一次结算并返回规范化结果。 */
    FinanceSettlementGatewayResult settle(String idempotencyKey, long amount,
            int attemptNumber, String scenario);
}
