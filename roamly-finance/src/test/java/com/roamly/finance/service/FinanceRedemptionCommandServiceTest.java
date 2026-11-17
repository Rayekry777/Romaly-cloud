package com.roamly.finance.service;

import com.roamly.finance.exception.FinanceBusinessException;
import com.roamly.finance.repository.FinanceRedemptionRepository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import com.roamly.api.finance.RedemptionRecognitionCommand;
import com.roamly.api.finance.RedemptionReversalCommand;
import com.roamly.infrastructure.event.JdbcCommandDeduplication;
import java.time.LocalDateTime;
import java.util.function.Supplier;
import org.apache.seata.core.context.RootContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 固定核销分摊、服务费规则、账本方向和全局事务门禁。 */
class FinanceRedemptionCommandServiceTest {
    private final FinanceRedemptionRepository repository = mock(FinanceRedemptionRepository.class);
    private final JdbcCommandDeduplication commands = mock(JdbcCommandDeduplication.class);
    private final IdentifierGenerator identifiers = mock(IdentifierGenerator.class);
    private final JsonMapper json = JsonMapper.builder().build();
    private FinanceRedemptionCommandService service;

    @BeforeEach
    void setUp() {
        service = new FinanceRedemptionCommandService(repository, commands, identifiers, json);
        when(commands.execute(anyString(), anyString(), anyString(), anyString(), any()))
                .thenAnswer(invocation -> {
                    Supplier<JsonNode> action = invocation.getArgument(4);
                    return action.get();
                });
        when(identifiers.nextId(any())).thenReturn(901L, 902L);
        when(repository.insertRecognized(any(Long.class), any(Long.class), any(Long.class),
                any(Long.class), any(Long.class), any(Long.class), any(Integer.class),
                any(Long.class), any())).thenReturn(1);
        when(repository.insertServiceFee(any(Long.class), any(Long.class), any(Long.class),
                any(Long.class), any(Long.class), any(Long.class), any(Integer.class),
                any(Long.class), any())).thenReturn(1);
    }

    @AfterEach
    void clearXid() {
        if (RootContext.getXID() != null) RootContext.unbind();
    }

    @Test
    void requiresInboundGlobalTransactionBeforeWritingLedger() {
        var error = assertThrows(FinanceBusinessException.class,
                () -> service.recognize("roamly-trade", "redemption-81", command(1)));

        assertEquals("REDEMPTION_GLOBAL_TRANSACTION_REQUIRED", error.code());
        verify(repository, never()).insertRecognized(any(Long.class), any(Long.class),
                any(Long.class), any(Long.class), any(Long.class), any(Long.class),
                any(Integer.class), any(Long.class), any());
    }

    @Test
    void splitsFirstUseAndAppendsGrossIncomeAndServiceFee() {
        RootContext.bind("192.168.126.129:8091:401");
        when(repository.findShopRate(10L, time())).thenReturn(null);
        when(repository.findDefaultRate(time())).thenReturn(500);

        var receipt = service.recognize("roamly-trade", "redemption-81", command(1));

        assertEquals(333L, receipt.saleAmount());
        assertEquals(33L, receipt.merchantSubsidyAmount());
        assertEquals(20L, receipt.platformDiscountAmount());
        assertEquals(279L, receipt.customerPaidAmount());
        assertEquals(300L, receipt.serviceFeeBaseAmount());
        assertEquals(500, receipt.serviceFeeRateBps());
        assertEquals(15L, receipt.serviceFeeAmount());
        assertEquals(284L, receipt.estimatedIncomeAmount());
        verify(repository).insertRecognized(901L, 10L, 71L, 81L, 91L,
                299L, 500, 300L, time());
        verify(repository).insertServiceFee(902L, 10L, 71L, 81L, 91L,
                15L, 500, 300L, time());
    }

    @Test
    void assignsAllRemaindersToLastUseAndPrefersShopRule() {
        RootContext.bind("192.168.126.129:8091:402");
        when(repository.findShopRate(10L, time())).thenReturn(600);

        var receipt = service.recognize("roamly-trade", "redemption-91", command(3));

        assertEquals(335L, receipt.saleAmount());
        assertEquals(35L, receipt.merchantSubsidyAmount());
        assertEquals(21L, receipt.platformDiscountAmount());
        assertEquals(281L, receipt.customerPaidAmount());
        assertEquals(18L, receipt.serviceFeeAmount());
        assertEquals(284L, receipt.estimatedIncomeAmount());
    }

    @Test
    void rejectsUseIndexBeyondTotal() {
        RootContext.bind("192.168.126.129:8091:403");
        var invalid = new RedemptionRecognitionCommand("91", "71", "81", "10",
                3, 4, 1001L, 101L, 61L, 839L, time());

        var error = assertThrows(FinanceBusinessException.class,
                () -> service.recognize("roamly-trade", "redemption-91", invalid));

        assertEquals("INVALID_REDEMPTION_USE_INDEX", error.code());
    }

    @Test
    void reversesOriginalImmutableLedgerWithOppositeDirections() {
        RootContext.bind("192.168.126.129:8091:404");
        var recognized = new FinanceRedemptionRepository.LedgerEntry(10, 71, 81, 299, 500, 300);
        var fee = new FinanceRedemptionRepository.LedgerEntry(10, 71, 81, 15, 500, 300);
        when(repository.lockRecognized(91)).thenReturn(recognized);
        when(repository.lockServiceFee(91)).thenReturn(fee);
        when(repository.insertReversedIncome(901, recognized, 91, time())).thenReturn(1);
        when(repository.insertReversedServiceFee(902, fee, 91, time())).thenReturn(1);

        var receipt = service.reverse("roamly-trade", "reversal:91",
                new RedemptionReversalCommand("91", "71", "81", "10", time()));

        assertEquals(-299L, receipt.reversedIncomeAmount());
        assertEquals(15L, receipt.returnedServiceFeeAmount());
        verify(repository).insertReversedIncome(901, recognized, 91, time());
        verify(repository).insertReversedServiceFee(902, fee, 91, time());
    }

    @Test
    void rejectsRefundingVoucherAfterLockingFactsAndBeforeAppendingLedger() {
        RootContext.bind("192.168.126.129:8091:405");
        var recognized = new FinanceRedemptionRepository.LedgerEntry(10, 71, 81, 299, 500, 300);
        var fee = new FinanceRedemptionRepository.LedgerEntry(10, 71, 81, 15, 500, 300);
        when(repository.lockRecognized(91)).thenReturn(recognized);
        when(repository.lockServiceFee(91)).thenReturn(fee);
        when(repository.hasBlockingRefund(81)).thenReturn(true);

        var error = assertThrows(FinanceBusinessException.class, () -> service.reverse(
                "roamly-trade", "reversal:91",
                new RedemptionReversalCommand("91", "71", "81", "10", time())));

        assertEquals("REDEMPTION_REFUND_CONFLICT", error.code());
        verify(repository).lockRecognized(91);
        verify(repository).lockServiceFee(91);
        verify(repository, never()).insertReversedIncome(anyLong(), any(), anyLong(), any());
    }

    private RedemptionRecognitionCommand command(int index) {
        return new RedemptionRecognitionCommand("91", "71", "81", "10",
                3, index, 1001L, 101L, 61L, 839L, time());
    }

    private LocalDateTime time() {
        return LocalDateTime.of(2026, 10, 25, 10, 30, 15);
    }
}
