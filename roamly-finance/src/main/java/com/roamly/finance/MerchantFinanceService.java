package com.roamly.finance;

import com.ray.vo.MerchantFinanceSummaryVO;
import com.ray.vo.ServiceFeePolicyVO;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import org.springframework.stereotype.Service;

/** 商户自有门店的累计资金摘要和当前服务费政策。 */
@Service
public class MerchantFinanceService {
    private static final int DEFAULT_RATE_BPS = 500;
    private final FinanceMerchantAuthorityService authorities;
    private final FinanceLedgerRepository repository;
    private final Clock clock;

    public MerchantFinanceService(FinanceMerchantAuthorityService authorities,
            FinanceLedgerRepository repository, Clock clock) {
        this.authorities = authorities;
        this.repository = repository;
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

    private long shopId() {
        return Long.parseLong(authorities.current().shopId());
    }
}
