package com.roamly.finance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.api.merchant.MerchantAuthority;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 固定商户资金门店隔离、汇总口径与服务费规则优先级。 */
class MerchantFinanceServiceTest {
    private final FinanceMerchantAuthorityService authorities =
            mock(FinanceMerchantAuthorityService.class);
    private final FinanceLedgerRepository repository = mock(FinanceLedgerRepository.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-10-27T06:00:00Z"),
            ZoneId.of("Asia/Shanghai"));
    private MerchantFinanceService service;

    @BeforeEach
    void setUp() {
        when(authorities.current()).thenReturn(new MerchantAuthority(
                "9", "TENANT", "ACTIVE", "31", List.of()));
        service = new MerchantFinanceService(authorities, repository, clock);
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
}
