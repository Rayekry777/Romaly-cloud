package com.roamly.finance.client;

import com.roamly.finance.exception.FinanceBusinessException;

import com.roamly.api.trade.MerchantDailyRedemptionSummary;
import com.roamly.clients.trade.TradeFinanceClient;
import feign.FeignException;
import java.time.LocalDate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/** 使用独立只读身份查询trade核销汇总，依赖失败时禁止返回不完整资金数据。 */
@Service
public class FinanceTradeSummaryGateway {
    private static final Logger log = LoggerFactory.getLogger(FinanceTradeSummaryGateway.class);
    private final TradeFinanceClient trade;

    public FinanceTradeSummaryGateway(TradeFinanceClient trade) {
        this.trade = trade;
    }

    /** 查询门店自然日核销汇总；任何下游失败均关闭当前公开查询。 */
    public MerchantDailyRedemptionSummary daily(long shopId, LocalDate date,
            String requestId, String traceparent) {
        try {
            MerchantDailyRedemptionSummary summary = trade.dailyRedemptions(
                    Long.toString(shopId), date.toString(), requestId, traceparent);
            if (summary == null || summary.redeemedVoucherCount() < 0
                    || summary.redemptionCount() < 0) {
                throw new IllegalStateException("Invalid trade finance summary");
            }
            return summary;
        } catch (FeignException exception) {
            log.warn("[商户今日资金] trade汇总调用失败，status={}", exception.status());
            throw new FinanceBusinessException(503, "TRADE_FINANCE_SERVICE_UNAVAILABLE",
                    "交易资金汇总服务暂不可用");
        } catch (FinanceBusinessException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            log.warn("[商户今日资金] trade汇总响应无效");
            throw new FinanceBusinessException(503, "TRADE_FINANCE_SERVICE_UNAVAILABLE",
                    "交易资金汇总服务暂不可用");
        }
    }
}
