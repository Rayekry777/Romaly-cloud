package com.roamly.finance.service;

import com.roamly.finance.exception.FinanceBusinessException;
import com.roamly.finance.repository.FinanceLedgerRepository;
import com.roamly.finance.security.FinanceAdminAuthorityService;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import com.roamly.finance.dto.CommissionRuleUpdateDTO;
import com.roamly.infrastructure.event.JdbcCommandDeduplication;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 固定管理端服务费版本、账本映射、资金口径和权限语义。 */
class AdminFinanceServiceTest {
    private final FinanceAdminAuthorityService authorities =
            mock(FinanceAdminAuthorityService.class);
    private final FinanceLedgerRepository repository = mock(FinanceLedgerRepository.class);
    private final JdbcCommandDeduplication commands = mock(JdbcCommandDeduplication.class);
    private final IdentifierGenerator identifiers = mock(IdentifierGenerator.class);
    private final JsonMapper json = JsonMapper.builder().build();
    private final Clock clock = Clock.fixed(Instant.parse("2026-10-27T06:00:00Z"),
            ZoneId.of("Asia/Shanghai"));
    private AdminFinanceService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        when(commands.execute(anyString(), anyString(), anyString(), anyString(), any()))
                .thenAnswer(invocation -> ((Supplier<JsonNode>) invocation.getArgument(4)).get());
        service = new AdminFinanceService(authorities, repository, commands,
                identifiers, json, clock);
    }

    @Test
    void runtimeConstructorIsExplicitlySelected() {
        boolean selected = java.util.Arrays.stream(AdminFinanceService.class.getConstructors())
                .anyMatch(constructor -> constructor.isAnnotationPresent(Autowired.class));
        assertEquals(true, selected,
                "Spring must not infer a constructor when the test seam also exists");
    }

    @Test
    void returnsDefaultRuleAndRequiresCommissionPermission() {
        when(repository.findLatestRule(null)).thenReturn(null);

        var result = service.rule(null);

        assertNull(result.id());
        assertEquals(500, result.rateBps());
        assertEquals(0, result.version());
        assertEquals(LocalDateTime.of(2026, 10, 27, 14, 0), result.effectiveFrom());
        verify(authorities).current(AdminFinanceService.PERMISSION);
    }

    @Test
    void appendsVersionedRuleAndClosesPreviousRule() {
        LocalDateTime previousTime = LocalDateTime.of(2026, 10, 26, 9, 0);
        var previous = new FinanceLedgerRepository.Rule(
                10L, 30L, 500, previousTime, null, 2);
        when(repository.lockLatestRule(30L)).thenReturn(previous);
        when(repository.closeRule(10L, 2, LocalDateTime.of(2026, 10, 27, 14, 0)))
                .thenReturn(1);
        when(identifiers.nextId(any())).thenReturn(11L);
        when(repository.insertRule(11L, 30L, 650,
                LocalDateTime.of(2026, 10, 27, 14, 0), 3)).thenReturn(1);

        var result = service.update("30", new CommissionRuleUpdateDTO(650, 2),
                "fee-rule-key-001");

        assertEquals("11", result.id());
        assertEquals("30", result.shopId());
        assertEquals(650, result.rateBps());
        assertEquals(3, result.version());
        verify(repository).closeRule(10L, 2, LocalDateTime.of(2026, 10, 27, 14, 0));
        verify(repository).insertRule(11L, 30L, 650,
                LocalDateTime.of(2026, 10, 27, 14, 0), 3);
    }

    @Test
    void rejectsStaleVersionAndInvalidShopId() {
        when(repository.lockLatestRule(null)).thenReturn(new FinanceLedgerRepository.Rule(
                10L, null, 500, LocalDateTime.of(2026, 10, 26, 9, 0), null, 2));
        FinanceBusinessException stale = assertThrows(FinanceBusinessException.class,
                () -> service.update(null, new CommissionRuleUpdateDTO(650, 1),
                        "fee-rule-key-002"));
        assertEquals("COMMISSION_RULE_VERSION_CONFLICT", stale.code());

        FinanceBusinessException invalid = assertThrows(FinanceBusinessException.class,
                () -> service.rule("not-a-number"));
        assertEquals("INVALID_ID", invalid.code());
    }

    @Test
    void mapsLedgerAndPreservesSummaryAmountSemantics() {
        LocalDateTime occurred = LocalDateTime.of(2026, 10, 27, 13, 30);
        when(repository.findLedger(2, 10)).thenReturn(new FinanceLedgerRepository.LedgerPage(
                List.of(new FinanceLedgerRepository.LedgerEntry(21L, 31L, 41L, 51L,
                        "ORDER-41", "PAYMENT_FROZEN", "CREDIT", 9980L,
                        null, null, occurred)), 11));
        when(repository.summarize()).thenReturn(new FinanceLedgerRepository.Summary(
                9980L, 9000L, 500L, 1000L));

        var page = service.ledger(2, 10);
        var summary = service.summary();

        assertEquals("21", page.items().getFirst().id());
        assertEquals("31", page.items().getFirst().shopId());
        assertEquals(11, page.total());
        assertEquals(8500L, summary.netAmount());
        assertEquals(8500L, summary.pendingSettlementAmount());
        assertEquals(0L, summary.settledAmount());
    }
}
