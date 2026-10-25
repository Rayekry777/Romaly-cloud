package com.roamly.finance;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import com.roamly.api.trade.RefundReservationReceipt;
import com.roamly.api.trade.RefundVoucherSnapshot;
import com.roamly.infrastructure.event.JdbcCommandDeduplication;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.function.Supplier;
import org.apache.seata.core.context.RootContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 固定finance退款事实、逐券快照、执行尝试和Outbox处于同一全局分支。 */
class FinanceRefundTransactionTest {
    private final FinanceAuthorityGateway authorities = mock(FinanceAuthorityGateway.class);
    private final FinanceRefundRepository repository = mock(FinanceRefundRepository.class);
    private final FinanceRefundEventStore events = mock(FinanceRefundEventStore.class);
    private final JdbcCommandDeduplication commands = mock(JdbcCommandDeduplication.class);
    private final IdentifierGenerator identifiers = mock(IdentifierGenerator.class);
    private final JsonMapper json = JsonMapper.builder().build();
    private final Clock clock = Clock.fixed(Instant.parse("2026-10-25T04:00:00Z"),
            ZoneId.of("Asia/Shanghai"));
    private FinanceRefundTransaction transaction;

    @BeforeEach
    void setUp() {
        transaction = new FinanceRefundTransaction(authorities, repository, events, commands,
                identifiers, json, clock, "SUCCESS");
        when(commands.execute(anyString(), anyString(), anyString(), anyString(), any()))
                .thenAnswer(invocation -> {
                    Supplier<JsonNode> action = invocation.getArgument(4);
                    return action.get();
                });
        when(identifiers.nextId(any())).thenReturn(91L, 92L, 93L);
    }

    @AfterEach
    void clearXid() {
        if (RootContext.getXID() != null) RootContext.unbind();
    }

    @Test
    void rejectsBeforeAnyWriteWithoutGlobalTransaction() {
        var error = assertThrows(FinanceBusinessException.class, () -> transaction.create(
                7L, 71L, List.of(81L), "PLAN_CHANGED", null,
                "refund-key-001", "a".repeat(64), "request-91"));

        assertEquals("REFUND_GLOBAL_TRANSACTION_REQUIRED", error.code());
        verify(repository, never()).insertRefund(any(Long.class), any(), anyString(),
                any(), any(), anyString(), any());
    }

    @Test
    void persistsReservationItemsAttemptAndEventsInOneBranch() {
        RootContext.bind("192.168.126.129:8091:601");
        RefundVoucherSnapshot item = new RefundVoucherSnapshot("81", 1, false,
                500L, 300L, 30L, 20L, 0L, 300L, 0L, 0L);
        RefundReservationReceipt receipt = new RefundReservationReceipt("91", "71", "7",
                "10", "双人餐", 300L, "AUTO_APPROVED", List.of(item));
        when(authorities.reserveRefund(anyString(), any())).thenReturn(receipt);
        when(repository.findPaymentProvider(71L)).thenReturn("MOCK");
        when(repository.insertRefund(any(Long.class), any(), anyString(), any(), any(),
                anyString(), any())).thenReturn(1);
        when(repository.insertItem(any(Long.class), any(Long.class), any())).thenReturn(1);
        when(repository.insertAttempt(any(Long.class), any(Long.class), anyString(),
                any(Long.class), anyString())).thenReturn(1);

        var result = transaction.create(7L, 71L, List.of(81L), "PLAN_CHANGED", null,
                "refund-key-001", "a".repeat(64), "request-91");

        assertEquals(91L, result.refundId());
        assertEquals("192.168.126.129:8091:601", result.xid());
        verify(repository).insertRefund(91L, receipt, "PLAN_CHANGED", null,
                "MOCK", "refund-key-001", LocalDateTime.of(2026, 10, 25, 12, 0));
        verify(repository).insertItem(92L, 91L, item);
        verify(repository).insertAttempt(93L, 91L, "refund-exec:91", 300L, "SUCCESS");
        verify(events).appendRequested(91L, receipt, "request-91",
                "192.168.126.129:8091:601");
    }

    @Test
    void rejectsMismatchedTradeReceiptBeforeFinanceWrite() {
        RootContext.bind("192.168.126.129:8091:602");
        var item = new RefundVoucherSnapshot("82", 1, false,
                500L, 300L, 30L, 20L, 0L, 300L, 0L, 0L);
        when(authorities.reserveRefund(anyString(), any())).thenReturn(
                new RefundReservationReceipt("91", "71", "7", "10",
                        "双人餐", 300L, "AUTO_APPROVED", List.of(item)));

        var error = assertThrows(FinanceBusinessException.class, () -> transaction.create(
                7L, 71L, List.of(81L), "PLAN_CHANGED", null,
                "refund-key-001", "a".repeat(64), "request-91"));

        assertEquals("TRADE_AUTHORITY_INVALID_RESPONSE", error.code());
        verify(repository, never()).insertRefund(any(Long.class), any(), anyString(),
                any(), any(), anyString(), any());
    }
}
