package com.roamly.finance.service;

import com.roamly.finance.client.FinanceTradeSummaryGateway;
import com.roamly.finance.repository.FinanceLedgerRepository;
import com.roamly.finance.repository.FinanceRefundRepository;
import com.roamly.finance.security.FinanceMerchantAuthorityService;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.api.merchant.MerchantAuthority;
import com.roamly.api.trade.MerchantDailyRedemptionSummary;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 固定商户资金门店隔离、汇总口径与服务费规则优先级。 */
class MerchantFinanceServiceTest {
    private final FinanceMerchantAuthorityService authorities =
            mock(FinanceMerchantAuthorityService.class);
    private final FinanceLedgerRepository repository = mock(FinanceLedgerRepository.class);
    private final FinanceRefundRepository refunds = mock(FinanceRefundRepository.class);
    private final FinanceTradeSummaryGateway trade = mock(FinanceTradeSummaryGateway.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-10-27T06:00:00Z"),
            ZoneId.of("Asia/Shanghai"));
    private MerchantFinanceService service;

    @BeforeEach
    void setUp() {
        when(authorities.current()).thenReturn(new MerchantAuthority(
                "9", "TENANT", "ACTIVE", "31", List.of()));
        when(authorities.currentContext()).thenReturn(
                new FinanceMerchantAuthorityService.AuthorityContext(
                        new MerchantAuthority("9", "TENANT", "ACTIVE", "31", List.of()),
                        "request-31", "00-12345678901234567890123456789012-1234567890123456-01"));
        service = new MerchantFinanceService(authorities, repository, refunds, trade, clock);
    }

    @Test
    void summarizesOnlyAuthoritativeShopLedger() {
        when(repository.summarize(31L)).thenReturn(new FinanceLedgerRepository.Summary(
                10000L, 9000L, 500L, 1200L));

        var result = service.summary();

        assertEquals(10000L, result.frozenAmount());
        assertEquals(8500L, result.netAmount());
        assertEquals(8500L, result.pendingSettlementAmount());
        assertEquals(0L, result.settledAmount());
        verify(repository).summarize(31L);
    }

    @Test
    void prefersShopRuleAndPreservesRateTextAndFormula() {
        LocalDateTime now = LocalDateTime.of(2026, 10, 27, 14, 0);
        var shopRule = new FinanceLedgerRepository.Rule(41L, 31L, 625,
                LocalDateTime.of(2026, 10, 26, 9, 0), null, 2);
        when(repository.findActiveRule(31L, now)).thenReturn(shopRule);

        var result = service.serviceFeePolicy();

        assertEquals("41", result.ruleId());
        assertEquals("31", result.shopId());
        assertEquals(625, result.rateBps());
        assertEquals("6.25%", result.rateText());
        assertEquals("（商品售价 - 商家营销补贴）× 服务费率", result.formula());
    }

    @Test
    void fallsBackToPlatformRuleThenBuiltInDefault() {
        LocalDateTime now = LocalDateTime.of(2026, 10, 27, 14, 0);
        var defaultRule = new FinanceLedgerRepository.Rule(51L, null, 450,
                LocalDateTime.of(2026, 10, 25, 9, 0), null, 1);
        when(repository.findActiveRule(31L, now)).thenReturn(null);
        when(repository.findActiveRule(null, now)).thenReturn(defaultRule);
        assertEquals(450, service.serviceFeePolicy().rateBps());

        when(repository.findActiveRule(null, now)).thenReturn(null);
        var builtIn = service.serviceFeePolicy();
        assertNull(builtIn.ruleId());
        assertEquals(500, builtIn.rateBps());
        assertEquals("5.00%", builtIn.rateText());
    }

    @Test
    void combinesTradeRedemptionsAndFinanceRefundsForBusinessDay() {
        LocalDate date = LocalDate.of(2026, 10, 27);
        String trace = "00-12345678901234567890123456789012-1234567890123456-01";
        when(trade.daily(31L, date, "request-31", trace)).thenReturn(
                new MerchantDailyRedemptionSummary(2, 3, 1200, 100, 80, 900, 55, 1025));
        when(refunds.summarizeSuccessful(31L, date.atStartOfDay(),
                date.plusDays(1).atStartOfDay())).thenReturn(
                new FinanceRefundRepository.DailyRefundSummary(1, 300));

        var result = service.today(date);

        assertEquals(date, result.date());
        assertEquals("Asia/Shanghai", result.timezone());
        assertEquals(980L, result.redemptionAmount());
        assertEquals(1025L, result.estimatedIncomeAmount());
        assertEquals(1L, result.refundedVoucherCount());
        assertEquals(300L, result.refundAmount());
        assertEquals(725L, result.netReceiptAmount());
        verify(refunds).summarizeSuccessful(31L,
                LocalDateTime.of(2026, 10, 27, 0, 0),
                LocalDateTime.of(2026, 10, 28, 0, 0));
    }

    @Test
    void defaultsTodayUsingShanghaiClock() {
        LocalDate date = LocalDate.of(2026, 10, 27);
        String trace = "00-12345678901234567890123456789012-1234567890123456-01";
        when(trade.daily(31L, date, "request-31", trace)).thenReturn(
                new MerchantDailyRedemptionSummary(0, 0, 0, 0, 0, 0, 0, 0));
        when(refunds.summarizeSuccessful(31L, date.atStartOfDay(),
                date.plusDays(1).atStartOfDay())).thenReturn(
                new FinanceRefundRepository.DailyRefundSummary(0, 0));

        assertEquals(date, service.today(null).date());
    }
}
