package com.roamly.trade.service;

import com.roamly.trade.repository.TradeRefundRepository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.trade.exception.BusinessException;
import com.roamly.api.trade.RefundExecutionResultCommand;
import com.roamly.infrastructure.event.JdbcCommandDeduplication;
import java.time.LocalDateTime;
import java.util.List;
import java.util.function.Supplier;
import org.apache.seata.core.context.RootContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 固定退款结果的订单优先锁顺序、券终态和人工处理语义。 */
class TradeRefundExecutionResultServiceTest {
    private final TradeRefundRepository repository = mock(TradeRefundRepository.class);
    private final JdbcCommandDeduplication commands = mock(JdbcCommandDeduplication.class);
    private TradeRefundExecutionResultService service;

    @SuppressWarnings("unchecked")
    @BeforeEach
    void setUp() {
        service = new TradeRefundExecutionResultService(repository, commands,
                JsonMapper.builder().build());
        when(commands.execute(anyString(), anyString(), anyString(), anyString(), any()))
                .thenAnswer(invocation -> ((Supplier<JsonNode>) invocation.getArgument(4)).get());
    }

    @AfterEach
    void clearXid() {
        if (RootContext.getXID() != null) RootContext.unbind();
    }

    @Test
    void rejectsBeforeReadingFactsWithoutGlobalTransaction() {
        BusinessException error = assertThrows(BusinessException.class,
                () -> service.apply("roamly-finance", "result-key-001", command("SUCCEEDED")));
        assertEquals("REFUND_GLOBAL_TRANSACTION_REQUIRED", error.code());
        verify(repository, never()).lockOrder(71L);
    }

    @Test
    void successfulResultMarksVouchersInOrderAndReturnsPartialSummary() {
        RootContext.bind("192.168.126.129:8091:801");
        when(repository.lockOrder(71L)).thenReturn(order());
        when(repository.lockVoucher(81L)).thenReturn(voucher(81L));
        when(repository.lockVoucher(82L)).thenReturn(voucher(82L));
        when(repository.markRefunded(81L, time())).thenReturn(1);
        when(repository.markRefunded(82L, time())).thenReturn(1);
        when(repository.refreshOrderAfterSuccess(71L, time())).thenReturn(
                new TradeRefundRepository.OrderRefundSummary("PARTIALLY_REFUNDED", false));

        var receipt = service.apply("roamly-finance", "result-key-001", command("SUCCEEDED"));

        assertEquals("PARTIALLY_REFUNDED", receipt.orderAfterSaleStatus());
        assertFalse(receipt.fullyRefunded());
        var ordered = inOrder(repository);
        ordered.verify(repository).lockOrder(71L);
        ordered.verify(repository).lockVoucher(81L);
        ordered.verify(repository).lockVoucher(82L);
        ordered.verify(repository).markRefunded(81L, time());
        ordered.verify(repository).markRefunded(82L, time());
        ordered.verify(repository).refreshOrderAfterSuccess(71L, time());
    }

    @Test
    void manualResultLeavesVouchersRefundingAndMarksOrderFailed() {
        RootContext.bind("192.168.126.129:8091:802");
        when(repository.lockOrder(71L)).thenReturn(order());
        when(repository.lockVoucher(81L)).thenReturn(voucher(81L));
        when(repository.lockVoucher(82L)).thenReturn(voucher(82L));
        when(repository.markOrderRefundFailed(71L, time())).thenReturn(1);

        var receipt = service.apply("roamly-finance", "result-key-002",
                command("MANUAL_REQUIRED"));

        assertEquals("REFUND_FAILED", receipt.orderAfterSaleStatus());
        assertFalse(receipt.fullyRefunded());
        verify(repository, never()).markRefunded(org.mockito.ArgumentMatchers.anyLong(), any());
        verify(repository).markOrderRefundFailed(71L, time());
    }

    @Test
    void replayMayUseDifferentCompletionTimeWithoutChangingBusinessFingerprint() {
        RootContext.bind("192.168.126.129:8091:803");
        RefundExecutionResultCommand first = command("SUCCEEDED");
        RefundExecutionResultCommand replay = new RefundExecutionResultCommand(
                first.refundId(), first.orderId(), first.result(), first.voucherIds(),
                first.completedAt().plusSeconds(30));
        var response = new com.roamly.api.trade.RefundExecutionResultReceipt(
                "91", "71", "SUCCEEDED", "PARTIALLY_REFUNDED", false);
        var fingerprints = org.mockito.ArgumentCaptor.forClass(String.class);
        when(commands.execute(eq("roamly-finance"), eq("REFUND_EXECUTION_RESULT"),
                eq("result-key-003"), anyString(), any())).thenReturn(
                JsonMapper.builder().build().valueToTree(response));
        service.apply("roamly-finance", "result-key-003", first);
        service.apply("roamly-finance", "result-key-003", replay);

        verify(commands, org.mockito.Mockito.times(2)).execute(eq("roamly-finance"),
                eq("REFUND_EXECUTION_RESULT"), eq("result-key-003"),
                fingerprints.capture(), any());
        assertEquals(fingerprints.getAllValues().getFirst(),
                fingerprints.getAllValues().getLast());
    }

    private RefundExecutionResultCommand command(String result) {
        return new RefundExecutionResultCommand("91", "71", result,
                List.of("82", "81"), time());
    }

    private TradeRefundRepository.Order order() {
        return new TradeRefundRepository.Order(71L, 7L, 10L,
                "双人餐", "PAID", "REFUNDING");
    }

    private TradeRefundRepository.Voucher voucher(long id) {
        return new TradeRefundRepository.Voucher(id, 7L, 71L, (int) (id - 80),
                31L, 10L, 1, 1, 500L, 20L, 30L, 300L,
                true, false, "REFUNDING", null);
    }

    private LocalDateTime time() {
        return LocalDateTime.of(2026, 10, 27, 12, 0);
    }
}
