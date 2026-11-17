package com.roamly.trade.service;

import com.roamly.trade.repository.TradeManagedRefundRepository;
import com.roamly.trade.security.TradeAuthorityGateway;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.trade.exception.BusinessException;
import com.roamly.api.product.ProductOrderPresentation;
import com.roamly.api.trade.ManagedRefundReservationCommand;
import com.roamly.infrastructure.event.JdbcCommandDeduplication;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.apache.seata.core.context.RootContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 固定管理退款的错误顺序、锁序、双金额口径和核销快照。 */
class TradeManagedRefundReservationServiceTest {
    private final TradeManagedRefundRepository repository = mock(TradeManagedRefundRepository.class);
    private final TradeAuthorityGateway authorities = mock(TradeAuthorityGateway.class);
    private final JdbcCommandDeduplication commands = mock(JdbcCommandDeduplication.class);
    private TradeManagedRefundReservationService service;

    @SuppressWarnings("unchecked")
    @BeforeEach void setUp() {
        service = new TradeManagedRefundReservationService(repository, authorities, commands,
                JsonMapper.builder().build());
        when(commands.execute(anyString(), anyString(), anyString(), anyString(), any()))
                .thenAnswer(invocation -> ((Supplier<JsonNode>) invocation.getArgument(4)).get());
    }

    @AfterEach void clearXid() {
        if (RootContext.getXID() != null) RootContext.unbind();
    }

    @Test void requiresGlobalTransactionBeforeReadingFacts() {
        BusinessException error = assertThrows(BusinessException.class,
                () -> service.reserve("roamly-finance", "managed-key-001", merchant(List.of())));
        assertEquals("REFUND_GLOBAL_TRANSACTION_REQUIRED", error.code());
        verify(repository, never()).lockOrder(71L);
    }

    @Test void preservesStatusBeforeActiveRefundErrorOrder() {
        bind();
        when(repository.lockOrder(71L)).thenReturn(order());
        when(repository.lockVoucher(81L)).thenReturn(voucher(81L, 1, "UNUSED", 300L));
        when(repository.lockVoucher(82L)).thenReturn(voucher(82L, 2, "REFUNDING", 301L));
        BusinessException error = assertThrows(BusinessException.class,
                () -> service.reserve("roamly-finance", "managed-key-001",
                        merchant(List.of("82"))));
        assertEquals("券当前状态不可退款", error.getMessage());
        verify(authorities, never()).orderPresentations(any());
    }

    @Test void rejectsActiveRefundAfterStatusAndBeforeProductRule() {
        bind();
        when(repository.lockOrder(71L)).thenReturn(order());
        when(repository.lockVoucher(81L)).thenReturn(voucher(81L, 1, "UNUSED", 300L));
        when(repository.lockVoucher(82L)).thenReturn(voucher(82L, 2, "UNUSED", 301L));
        BusinessException error = assertThrows(BusinessException.class,
                () -> service.reserve("roamly-finance", "managed-key-001",
                        merchant(List.of("82"))));
        assertEquals("该券已有退款记录", error.getMessage());
        verify(authorities, never()).orderPresentations(any());
    }

    @Test void locksSortedButReturnsInputOrderAndPreservesTwoAmountRules() {
        bind();
        when(repository.lockOrder(71L)).thenReturn(order());
        when(repository.lockVoucher(81L)).thenReturn(voucher(81L, 1, "UNUSED", null));
        when(repository.lockVoucher(82L)).thenReturn(voucher(82L, 2, "USED", 280L));
        when(authorities.orderPresentations(List.of(31L))).thenReturn(Map.of(31L,
                new ProductOrderPresentation("31", "CASH", "代金券", null,
                        "当前标题", true, true)));
        when(repository.findLatestSuccessfulRedemptions(List.of(82L, 81L))).thenReturn(Map.of(
                82L, new TradeManagedRefundRepository.Redemption(82L, 12L, 288L)));
        when(repository.markRefunding(81L, time())).thenReturn(1);
        when(repository.markRefunding(82L, time())).thenReturn(1);
        when(repository.markOrderRefunding(71L, true, time())).thenReturn(1);

        var receipt = service.reserve("roamly-finance", "managed-key-001", merchant(List.of()));

        assertEquals(601L, receipt.amount());
        assertEquals("PENDING_REVIEW", receipt.decisionStatus());
        assertEquals(List.of("82", "81"), receipt.items().stream()
                .map(item -> item.voucherId()).toList());
        assertEquals(280L, receipt.items().getFirst().refundableAmount());
        assertEquals(300L, receipt.items().get(1).refundableAmount());
        assertTrue(receipt.items().getFirst().redeemed());
        assertEquals(12L, receipt.items().getFirst().serviceFeeAmount());
        assertEquals(288L, receipt.items().getFirst().reversedIncomeAmount());
        assertFalse(receipt.items().get(1).redeemed());
        var ordered = inOrder(repository);
        ordered.verify(repository).lockOrder(71L);
        ordered.verify(repository).lockVoucher(81L);
        ordered.verify(repository).lockVoucher(82L);
        ordered.verify(repository).markRefunding(81L, time());
        ordered.verify(repository).markRefunding(82L, time());
        ordered.verify(repository).markOrderRefunding(71L, true, time());
    }

    @Test void rejectsDuplicateOrOutOfSelectionActiveFacts() {
        bind();
        BusinessException duplicate = assertThrows(BusinessException.class,
                () -> service.reserve("roamly-finance", "managed-key-001",
                        merchant(List.of("81", "81"))));
        assertEquals("INVALID_ACTIVE_REFUND_VOUCHERS", duplicate.code());
        verify(repository, never()).lockOrder(71L);
        when(repository.lockOrder(71L)).thenReturn(order());
        BusinessException outside = assertThrows(BusinessException.class,
                () -> service.reserve("roamly-finance", "managed-key-002",
                        merchant(List.of("83"))));
        assertEquals("INVALID_ACTIVE_REFUND_VOUCHERS", outside.code());
    }

    @Test void invalidVoucherValueIsRejectedOnlyAfterPaidOrderCheck() {
        bind();
        when(repository.lockOrder(71L)).thenReturn(order());
        var command = new ManagedRefundReservationCommand("91", "MERCHANT", "51", "71",
                "10", List.of("0"), List.of(), time());

        BusinessException error = assertThrows(BusinessException.class,
                () -> service.reserve("roamly-finance", "managed-key-001", command));

        assertEquals("VOUCHER_REFUND_NOT_ALLOWED", error.code());
        verify(repository).lockOrder(71L);
        verify(repository, never()).lockVoucher(org.mockito.ArgumentMatchers.anyLong());
    }

    private ManagedRefundReservationCommand merchant(List<String> active) {
        return new ManagedRefundReservationCommand("91", "MERCHANT", "51", "71", "10",
                List.of("82", "81", "82"), active, time());
    }

    private TradeManagedRefundRepository.Order order() {
        return new TradeManagedRefundRepository.Order(71L, 7L, 10L, "双人餐", "PAID",
                "NONE", 601L, 2);
    }

    private TradeManagedRefundRepository.Voucher voucher(long id, int sequence,
            String status, Long paid) {
        return new TradeManagedRefundRepository.Voucher(id, 7L, 71L, sequence, 31L, 10L,
                status, time().plusDays(1), 500L, paid, 30L, 20L);
    }

    private void bind() { RootContext.bind("192.168.126.129:8091:801"); }
    private LocalDateTime time() { return LocalDateTime.of(2026, 10, 25, 12, 0); }
}
