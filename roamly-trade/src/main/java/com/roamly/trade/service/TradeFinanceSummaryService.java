package com.roamly.trade.service;

import com.roamly.trade.repository.TradeRedemptionRepository;

import com.roamly.api.trade.MerchantDailyRedemptionSummary;
import java.time.LocalDate;
import org.springframework.stereotype.Service;

/** 以trade自有核销事实提供按北京时间自然日的只读权威汇总。 */
@Service
public class TradeFinanceSummaryService {
    private final TradeRedemptionRepository repository;

    public TradeFinanceSummaryService(TradeRedemptionRepository repository) {
        this.repository = repository;
    }

    /** 汇总指定门店在闭开自然日区间内的成功核销，不包含撤销事实。 */
    public MerchantDailyRedemptionSummary daily(long shopId, LocalDate date) {
        var summary = repository.summarizeSuccessful(shopId, date.atStartOfDay(),
                date.plusDays(1).atStartOfDay());
        return new MerchantDailyRedemptionSummary(summary.redeemedVoucherCount(),
                summary.redemptionCount(), summary.saleAmount(),
                summary.merchantSubsidyAmount(), summary.platformSubsidyAmount(),
                summary.customerPaidAmount(), summary.serviceFeeAmount(),
                summary.estimatedIncomeAmount());
    }
}
