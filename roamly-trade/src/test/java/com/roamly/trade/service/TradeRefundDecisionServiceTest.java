package com.roamly.trade.service;

import com.roamly.trade.repository.TradeRefundRepository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.trade.exception.BusinessException;
import com.roamly.api.trade.RefundDecisionCommand;
import com.roamly.api.trade.RefundDecisionVoucher;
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

/** 固定退款审核的订单优先锁顺序、券恢复规则与售后状态权威归属。 */
class TradeRefundDecisionServiceTest {
    private final TradeRefundRepository repository = mock(TradeRefundRepository.class);
    private final JdbcCommandDeduplication commands = mock(JdbcCommandDeduplication.class);
    private TradeRefundDecisionService service;

    @SuppressWarnings("unchecked")
    @BeforeEach void setUp() {
        service = new TradeRefundDecisionService(repository, commands,
                JsonMapper.builder().build());
        when(commands.execute(anyString(), anyString(), anyString(), anyString(), any()))
                .thenAnswer(invocation -> ((Supplier<JsonNode>) invocation.getArgument(4)).get());
    }

    @AfterEach void clearXid() {
        if (RootContext.getXID() != null) RootContext.unbind();
    }

    @Test void rejectsBeforeReadingTradeFactsWithoutGlobalTransaction() {
        BusinessException error = assertThrows(BusinessException.class,
                () -> service.decide("roamly-finance", "decision-key-001", command(false)));
        assertEquals("REFUND_GLOBAL_TRANSACTION_REQUIRED", error.code());
        verify(repository, never()).lockOrder(71L);
    }

    @Test void rejectionRestoresEachVoucherAndRefreshesOrderFromTradeFacts() {
        RootContext.bind("192.168.126.129:8091:701");
        when(repository.lockOrder(71L)).thenReturn(order("UNDER_REVIEW"));
        when(repository.lockVoucher(81L)).thenReturn(voucher(81L));
        when(repository.lockVoucher(82L)).thenReturn(voucher(82L));
        when(repository.restoreVoucher(81L, false, time())).thenReturn(1);
        when(repository.restoreVoucher(82L, true, time())).thenReturn(1);
        when(repository.refreshOrderAfterRejection(71L, time()))
                .thenReturn("PARTIALLY_REFUNDED");

        var receipt = service.decide("roamly-finance", "decision-key-001", command(false));

        assertEquals("REJECTED", receipt.decision());
        assertEquals("PARTIALLY_REFUNDED", receipt.orderAfterSaleStatus());
        var order = inOrder(repository);
        order.verify(repository).lockOrder(71L);
        order.verify(repository).lockVoucher(81L);
        order.verify(repository).lockVoucher(82L);
        order.verify(repository).restoreVoucher(81L, false, time());
        order.verify(repository).restoreVoucher(82L, true, time());
        order.verify(repository).refreshOrderAfterRejection(71L, time());
    }

    @Test void approvalKeepsVouchersReservedAndConfirmsOrderRefunding() {
        RootContext.bind("192.168.126.129:8091:702");
        when(repository.lockOrder(71L)).thenReturn(order("UNDER_REVIEW"));
        when(repository.lockVoucher(81L)).thenReturn(voucher(81L));
        when(repository.lockVoucher(82L)).thenReturn(voucher(82L));
        when(repository.confirmOrderRefunding(71L, time())).thenReturn(1);

        var receipt = service.decide("roamly-finance", "decision-key-002", command(true));

        assertEquals("APPROVED", receipt.decision());
        assertEquals("REFUNDING", receipt.orderAfterSaleStatus());
        verify(repository, never()).restoreVoucher(org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.anyBoolean(), any());
    }

    @Test void failedRefundRetryRestoresOrderToRefunding() {
        RootContext.bind("192.168.126.129:8091:703");
        when(repository.lockOrder(71L)).thenReturn(order("REFUND_FAILED"));
        when(repository.lockVoucher(81L)).thenReturn(voucher(81L));
        when(repository.lockVoucher(82L)).thenReturn(voucher(82L));
        when(repository.confirmOrderRefunding(71L, time())).thenReturn(1);

        var receipt = service.decide("roamly-finance", "retry-key-001", command(true));

        assertEquals("APPROVED", receipt.decision());
        assertEquals("REFUNDING", receipt.orderAfterSaleStatus());
        verify(repository).confirmOrderRefunding(71L, time());
    }

    private RefundDecisionCommand command(boolean approve) {
        return new RefundDecisionCommand("91", "71", approve ? "APPROVED" : "REJECTED",
                List.of(new RefundDecisionVoucher("82", true),
                        new RefundDecisionVoucher("81", false)), !approve, time());
    }
    private TradeRefundRepository.Order order(String afterSale) {
        return new TradeRefundRepository.Order(71L, 7L, 10L, "双人餐", "PAID", afterSale);
    }
    private TradeRefundRepository.Voucher voucher(long id) {
        return new TradeRefundRepository.Voucher(id, 7L, 71L, (int) (id - 80), 31L, 10L,
                1, 1, 500L, 20L, 30L, 300L, true, false, "REFUNDING", null);
    }
    private LocalDateTime time() { return LocalDateTime.of(2026, 10, 25, 12, 0); }
}
