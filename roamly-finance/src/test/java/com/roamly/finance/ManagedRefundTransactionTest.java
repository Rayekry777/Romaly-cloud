package com.roamly.finance;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import com.roamly.api.trade.ManagedRefundReservationCommand;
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
import org.junit.jupiter.api.*;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 验证人工/自动分流、双金额口径、锁内活动事实与公开幂等输入。 */
class ManagedRefundTransactionTest {
    private final FinanceManagedRefundTradeGateway trade = mock(FinanceManagedRefundTradeGateway.class);
    private final FinanceRefundRepository refunds = mock(FinanceRefundRepository.class);
    private final AdminRefundDecisionTransaction decisions = mock(AdminRefundDecisionTransaction.class);
    private final FinanceRefundEventStore events = mock(FinanceRefundEventStore.class);
    private final JdbcCommandDeduplication commands = mock(JdbcCommandDeduplication.class);
    private final IdentifierGenerator ids = mock(IdentifierGenerator.class);
    private final ManagedRefundTransaction transaction = new ManagedRefundTransaction(trade, refunds,
            decisions, events, commands, ids, JsonMapper.builder().build(),
            Clock.fixed(Instant.parse("2026-11-05T04:00:00Z"), ZoneId.of("Asia/Shanghai")), "SUCCESS");

    @SuppressWarnings("unchecked")
    @BeforeEach void setup() {
        RootContext.bind("test-managed-xid");
        when(commands.execute(anyString(), anyString(), anyString(), anyString(), any()))
                .thenAnswer(call -> ((Supplier<JsonNode>) call.getArgument(4)).get());
        when(ids.nextId(any())).thenReturn(91L, 92L, 93L, 94L);
        when(refunds.insertManagedRefund(anyLong(), any(), anyString(), anyLong(), anyString(),
                any(), any(), anyString(), any())).thenReturn(1);
        when(refunds.insertItem(anyLong(), anyLong(), any())).thenReturn(1);
        when(refunds.insertAttempt(anyLong(), anyLong(), anyString(), anyLong(), any())).thenReturn(1);
    }
    @AfterEach void unbind() { RootContext.unbind(); }

    @Test void pendingUsedMerchantCreatesNoAttemptAndPreservesInputOrderAndDualAmounts() {
        var receipt = receipt("PENDING_REVIEW");
        when(trade.reserve(anyString(), any())).thenReturn(receipt);
        when(refunds.lockActiveVoucherIds(71L)).thenReturn(List.of(5L, 82L, 81L, 82L));

        assertEquals(91L, create("MERCHANT", "说明").refundId());

        var command = ArgumentCaptor.forClass(ManagedRefundReservationCommand.class);
        verify(trade).reserve(eq("managed-key-001"), command.capture());
        assertEquals(List.of("82", "81"), command.getValue().voucherIds());
        assertEquals(List.of("81", "82"), command.getValue().activeVoucherIds());
        verify(refunds, never()).insertAttempt(anyLong(), anyLong(), anyString(), anyLong(), any());
        verify(refunds).insertManagedRefund(eq(91L), eq(receipt), eq("MERCHANT"), eq(9L),
                eq("OTHER"), eq("说明"), isNull(), eq("managed-key-001"), any());
        verify(events).appendRequested(91L, receipt, "request-1", "test-managed-xid");
        var order = inOrder(refunds, trade);
        order.verify(refunds).lockRefundOrder(71L);
        order.verify(refunds).lockActiveVoucherIds(71L);
        order.verify(trade).reserve(anyString(), any());
    }
    @Test void autoApprovedMerchantCreatesOneAttemptWithBoundedKey() {
        when(trade.reserve(anyString(), any())).thenReturn(receipt("AUTO_APPROVED"));
        create("MERCHANT", null);
        verify(refunds).insertAttempt(94L, 91L, "managed-key-001:execute", 1001L, "SUCCESS");
        verifyNoInteractions(decisions);
    }
    @Test void adminEvenUsedImmediatelyCallsManualApprovalAndDoesNotQueueTwice() {
        when(trade.reserve(anyString(), any())).thenReturn(receipt("PENDING_REVIEW"));
        when(decisions.decide(91L, 9L, true, null, "managed-key-001:approve", "request-1"))
                .thenReturn(new AdminRefundDecisionTransaction.Outcome(91L, true, "test-managed-xid"));
        create("ADMIN", null);
        verify(decisions).decide(91L, 9L, true, null, "managed-key-001:approve", "request-1");
        verify(events, never()).appendRequested(anyLong(), any(), anyString(), anyString());
        verify(refunds, never()).insertAttempt(anyLong(), anyLong(), anyString(), anyLong(), any());
    }
    @Test void nullDescriptionAndEmptyAreDistinctPublicFingerprints() {
        when(ids.nextId(any())).thenReturn(91L);
        when(trade.reserve(anyString(), any())).thenReturn(receipt("PENDING_REVIEW"));
        create("MERCHANT", null);
        create("MERCHANT", "");
        var fingerprints = ArgumentCaptor.forClass(String.class);
        verify(commands, times(2)).execute(eq("refund"), eq("MANAGED_REFUND_REQUEST"),
                eq("managed-key-001"), fingerprints.capture(), any());
        assertNotEquals(fingerprints.getAllValues().get(0), fingerprints.getAllValues().get(1));
    }
    @Test void crossSourceReplayConflictsBeforeAuthorityMutation() {
        when(refunds.findReplay("managed-key-001")).thenReturn(
                new FinanceRefundRepository.Replay(90L, 71L, 7L, "ADMIN", 9L, "OTHER", null));
        var error = assertThrows(FinanceBusinessException.class, () -> create("MERCHANT", null));
        assertEquals("REFUND_IDEMPOTENCY_CONFLICT", error.code());
        verifyNoInteractions(trade);
    }
    @Test void invalidOrderStillChecksPublicReplayFirst() {
        when(refunds.findReplay("managed-key-001")).thenReturn(
                new FinanceRefundRepository.Replay(90L, 71L, 7L, "ADMIN", 9L, "OTHER", null));
        var replay = assertThrows(FinanceBusinessException.class, () -> transaction.create(
                "ADMIN", 9L, null, -1L, List.of(81L), "OTHER", null, "managed-key-001", "request-1"));
        assertEquals("REFUND_IDEMPOTENCY_CONFLICT", replay.code());
        doReturn(null).when(refunds).findReplay("managed-key-001");
        var invalid = assertThrows(FinanceBusinessException.class, () -> transaction.create(
                "ADMIN", 9L, null, -1L, List.of(81L), "OTHER", null, "managed-key-001", "request-1"));
        assertEquals("REFUND_ORDER_NOT_ELIGIBLE", invalid.code());
        verifyNoInteractions(trade);
    }
    @Test void malformedReceiptFailsClosedAndCreatesNoFact() {
        when(trade.reserve(anyString(), any())).thenReturn(new RefundReservationReceipt(
                "91", "71", "7", "999", "餐券", 1001L, "AUTO_APPROVED", receipt("AUTO_APPROVED").items()));
        var error = assertThrows(FinanceBusinessException.class, () -> create("MERCHANT", null));
        assertEquals(503, error.status());
        verify(refunds, never()).insertManagedRefund(anyLong(), any(), anyString(), anyLong(),
                anyString(), any(), any(), anyString(), any());
    }
    private ManagedRefundTransaction.Outcome create(String source, String description) {
        return transaction.create(source, 9L, "ADMIN".equals(source) ? null : 10L, 71L,
                List.of(82L, 81L, 82L), "OTHER", description, "managed-key-001", "request-1");
    }
    private RefundReservationReceipt receipt(String decision) {
        return new RefundReservationReceipt("91", "71", "7", "10", "餐券", 1001L, decision,
                List.of(item("82", true, 900L), item("81", false, 300L)));
    }
    private RefundVoucherSnapshot item(String id, boolean redeemed, long amount) {
        return new RefundVoucherSnapshot(id, 1, redeemed, 600L, amount, 0L, 0L,
                redeemed ? 20L : 0L, amount, redeemed ? 300L : 0L, redeemed ? 20L : 0L);
    }
}
