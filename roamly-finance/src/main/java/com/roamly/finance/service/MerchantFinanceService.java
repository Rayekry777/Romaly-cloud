package com.roamly.finance.service;

import com.roamly.finance.client.FinanceTradeSummaryGateway;
import com.roamly.finance.repository.FinanceLedgerRepository;
import com.roamly.finance.repository.FinanceRefundRepository;
import com.roamly.finance.security.FinanceMerchantAuthorityService;

import com.roamly.finance.vo.MerchantFinanceSummaryVO;
import com.roamly.finance.vo.MerchantTodayFinanceVO;
import com.roamly.finance.vo.ServiceFeePolicyVO;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import org.springframework.stereotype.Service;

/** 商户自有门店的累计资金摘要和当前服务费政策。 */
@Service
public class MerchantFinanceService {
    private static final int DEFAULT_RATE_BPS = 500;
    private final FinanceMerchantAuthorityService authorities;
    private final FinanceLedgerRepository repository;
    private final FinanceRefundRepository refunds;
    private final FinanceTradeSummaryGateway trade;
    private final Clock clock;

    public MerchantFinanceService(FinanceMerchantAuthorityService authorities,
            FinanceLedgerRepository repository, FinanceRefundRepository refunds,
            FinanceTradeSummaryGateway trade, Clock clock) {
        this.authorities = authorities;
        this.repository = repository;
        this.refunds = refunds;
        this.trade = trade;
        this.clock = clock;
    }

    /** 仅按merchant权威门店ID汇总finance自有不可变账本。 */
    public MerchantFinanceSummaryVO summary() {
        long shopId = shopId();
        FinanceLedgerRepository.Summary result = repository.summarize(shopId);
        long net = result.recognizedAmount() - result.serviceFeeAmount();
        return new MerchantFinanceSummaryVO(result.frozenAmount(), result.recognizedAmount(),
                result.serviceFeeAmount(), net, result.refundedAmount(), net, 0L);
    }

    /** 门店覆盖优先，未配置时回退当前平台默认规则。 */
    public ServiceFeePolicyVO serviceFeePolicy() {
        long shopId = shopId();
        LocalDateTime occurredAt = LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
        FinanceLedgerRepository.Rule rule = repository.findActiveRule(shopId, occurredAt);
        if (rule == null) rule = repository.findActiveRule(null, occurredAt);
        int rate = rule == null ? DEFAULT_RATE_BPS : rule.rateBps();
        return new ServiceFeePolicyVO(rule == null ? null : Long.toString(rule.id()),
                Long.toString(shopId), rate,
                BigDecimal.valueOf(rate).movePointLeft(2).toPlainString() + "%",
                "（商品售价 - 商家营销补贴）× 服务费率",
                rule == null ? null : rule.effectiveFrom(),
                rule == null ? null : rule.effectiveTo());
    }

    /** 组合trade核销事实与finance退款事实，保持单体北京时间自然日口径。 */
    public MerchantTodayFinanceVO today(LocalDate date) {
        var context = authorities.currentContext();
        long shopId = Long.parseLong(context.authority().shopId());
        LocalDate target = date == null ? LocalDate.now(clock) : date;
        var redemptions = trade.daily(shopId, target,
                context.requestId(), context.traceparent());
        var refund = refunds.summarizeSuccessful(shopId, target.atStartOfDay(),
                target.plusDays(1).atStartOfDay());
        long redemptionAmount = redemptions.customerPaidAmount()
                + redemptions.platformSubsidyAmount();
        return new MerchantTodayFinanceVO(target, "Asia/Shanghai",
                redemptions.redeemedVoucherCount(), redemptions.redemptionCount(),
                redemptionAmount, redemptions.saleAmount(),
                redemptions.merchantSubsidyAmount(), redemptions.platformSubsidyAmount(),
                redemptions.customerPaidAmount(), redemptions.serviceFeeAmount(),
                redemptions.estimatedIncomeAmount(), refund.refundedVoucherCount(),
                refund.refundAmount(), redemptions.estimatedIncomeAmount() - refund.refundAmount());
    }

    private long shopId() {
        return Long.parseLong(authorities.current().shopId());
    }
}
