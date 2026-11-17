package com.roamly.trade.service;

import com.roamly.trade.repository.TradeRefundRepository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.trade.exception.BusinessException;
import com.roamly.api.trade.RefundReservationCommand;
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

/** 固定消费者退款资格、锁顺序、金额口径和全局事务门禁。 */
class TradeRefundReservationServiceTest {
    private final TradeRefundRepository repository = mock(TradeRefundRepository.class);
    private final JdbcCommandDeduplication commands = mock(JdbcCommandDeduplication.class);
    private final JsonMapper json = JsonMapper.builder().build();
    private TradeRefundReservationService service;

    @BeforeEach
    void setUp() {
        service = new TradeRefundReservationService(repository, commands, json);
        when(commands.execute(anyString(), anyString(), anyString(), anyString(), any()))
                .thenAnswer(invocation -> {
                    Supplier<JsonNode> action = invocation.getArgument(4);
                    return action.get();
                });
    }

    @AfterEach
    void clearXid() {
        if (RootContext.getXID() != null) RootContext.unbind();
    }

    @Test
    void requiresGlobalTransactionBeforeLockingOrder() {
        var error = assertThrows(BusinessException.class,
                () -> service.reserve("roamly-finance", "refund-key-001", command()));

        assertEquals("REFUND_GLOBAL_TRANSACTION_REQUIRED", error.code());
        verify(repository, never()).lockOrder(71L);
    }

    @Test
    void locksVouchersInIdOrderAndReturnsExactSnapshotAmount() {
        RootContext.bind("192.168.126.129:8091:501");
        when(repository.lockOrder(71L)).thenReturn(new TradeRefundRepository.Order(
                71L, 7L, 10L, "双人餐", "PAID", "NONE"));
        when(repository.lockVoucher(81L)).thenReturn(voucher(81L, 1, 300L, true, false, future()));
        when(repository.lockVoucher(82L)).thenReturn(voucher(82L, 2, 301L, true, false, future()));
        when(repository.markRefunding(81L, time())).thenReturn(1);
        when(repository.markRefunding(82L, time())).thenReturn(1);
        when(repository.markOrderRefunding(71L, time())).thenReturn(1);

        var receipt = service.reserve("roamly-finance", "refund-key-001", command());

        assertEquals(601L, receipt.amount());
        assertEquals("AUTO_APPROVED", receipt.decisionStatus());
        assertEquals(List.of("81", "82"), receipt.items().stream()
                .map(item -> item.voucherId()).toList());
        var order = inOrder(repository);
        order.verify(repository).lockOrder(71L);
        order.verify(repository).lockVoucher(81L);
        order.verify(repository).lockVoucher(82L);
        order.verify(repository).markRefunding(81L, time());
        order.verify(repository).markRefunding(82L, time());
        order.verify(repository).markOrderRefunding(71L, time());
    }

    @Test
    void rejectsExpiredVoucherWhenIssuedPolicyDoesNotAllowIt() {
        RootContext.bind("192.168.126.129:8091:502");
        when(repository.lockOrder(71L)).thenReturn(new TradeRefundRepository.Order(
                71L, 7L, 10L, "双人餐", "PAID", "NONE"));
        when(repository.lockVoucher(81L)).thenReturn(voucher(81L, 1, 300L,
                true, false, time().minusSeconds(1)));

        var error = assertThrows(BusinessException.class,
                () -> service.reserve("roamly-finance", "refund-key-001", command()));

        assertEquals("VOUCHER_REFUND_NOT_ALLOWED", error.code());
        verify(repository, never()).markRefunding(anyLong(), any());
    }

    private RefundReservationCommand command() {
        return new RefundReservationCommand("91", "7", "71", List.of("82", "81"), time());
    }

    private TradeRefundRepository.Voucher voucher(long id, int sequence, long paid,
            boolean anytime, boolean expired, LocalDateTime expiry) {
        return new TradeRefundRepository.Voucher(id, 7L, 71L, sequence, 31L, 10L,
                1, 1, 500L, 20L, 30L, paid, anytime, expired, "UNUSED", expiry);
    }

    private LocalDateTime time() { return LocalDateTime.of(2026, 10, 25, 12, 0); }
    private LocalDateTime future() { return time().plusDays(1); }
}
