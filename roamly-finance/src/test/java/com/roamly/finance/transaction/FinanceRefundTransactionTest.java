package com.roamly.finance.transaction;

import com.roamly.finance.event.FinanceRefundEventStore;
import com.roamly.finance.exception.FinanceBusinessException;
import com.roamly.finance.repository.FinanceRefundRepository;
import com.roamly.finance.security.FinanceAuthorityGateway;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.inOrder;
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
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import org.apache.seata.core.context.RootContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 固定退款写入调用顺序；模拟互斥测试不证明真实MySQL不存在gap锁或死锁。 */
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
    void replaysOnlyCompletedCommandWithCommittedGlobalEvidence() {
        var response = json.createObjectNode().put("refundId", "91").put("xid", "xid-601");
        when(commands.findCompleted("consumer", "CONSUMER_REFUND_REQUEST",
                "refund-key-001", "a".repeat(64))).thenReturn(Optional.of(response));
        when(repository.hasCommittedGlobalOutcome(91L, "xid-601")).thenReturn(true);

        var replay = transaction.completedReplay("refund-key-001", "a".repeat(64));

        assertEquals(91L, replay.orElseThrow().refundId());
        verify(authorities, never()).reserveRefund(anyString(), any());
    }

    @Test
    void doesNotReplayLocalCompletionWithoutGlobalCommitEvidence() {
        var response = json.createObjectNode().put("refundId", "91").put("xid", "xid-601");
        when(commands.findCompleted("consumer", "CONSUMER_REFUND_REQUEST",
                "refund-key-001", "a".repeat(64))).thenReturn(Optional.of(response));

        assertEquals(Optional.empty(),
                transaction.completedReplay("refund-key-001", "a".repeat(64)));
    }

    @Test
    void preservesFingerprintConflictOnReadReplay() {
        when(commands.findCompleted("consumer", "CONSUMER_REFUND_REQUEST",
                "refund-key-001", "b".repeat(64)))
                .thenThrow(new JdbcCommandDeduplication.FingerprintConflict());

        var error = assertThrows(FinanceBusinessException.class,
                () -> transaction.completedReplay("refund-key-001", "b".repeat(64)));

        assertEquals("REFUND_IDEMPOTENCY_CONFLICT", error.code());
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
        var writeOrder = inOrder(repository, commands, authorities);
        writeOrder.verify(repository).lockRefundOrder(71L);
        writeOrder.verify(commands).execute(org.mockito.ArgumentMatchers.eq("consumer"),
                org.mockito.ArgumentMatchers.eq("CONSUMER_REFUND_REQUEST"),
                org.mockito.ArgumentMatchers.eq("refund-key-001"),
                org.mockito.ArgumentMatchers.eq("a".repeat(64)), any());
        writeOrder.verify(authorities).reserveRefund(anyString(), any());
        writeOrder.verify(repository).insertRefund(91L, receipt, "PLAN_CHANGED", null,
                "MOCK", "refund-key-001", LocalDateTime.of(2026, 10, 25, 12, 0));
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

    @Test
    void simulatesSerialTradeCallsBehindOrderGuard() throws Exception {
        ReentrantLock orderGuard = new ReentrantLock();
        CountDownLatch firstInsideTrade = new CountDownLatch(1);
        CountDownLatch allowFirstToReturn = new CountDownLatch(1);
        AtomicInteger tradeCalls = new AtomicInteger();
        AtomicInteger concurrentTradeCalls = new AtomicInteger();
        AtomicInteger maximumConcurrentTradeCalls = new AtomicInteger();
        AtomicLong ids = new AtomicLong(100L);
        when(identifiers.nextId(any())).thenAnswer(ignored -> ids.incrementAndGet());
        org.mockito.Mockito.doAnswer(ignored -> {
            orderGuard.lock();
            return null;
        }).when(repository).lockRefundOrder(71L);
        when(authorities.reserveRefund(anyString(), any())).thenAnswer(invocation -> {
            int call = tradeCalls.incrementAndGet();
            int concurrent = concurrentTradeCalls.incrementAndGet();
            maximumConcurrentTradeCalls.accumulateAndGet(concurrent, Math::max);
            try {
                if (call == 1) {
                    firstInsideTrade.countDown();
                    if (!allowFirstToReturn.await(2, TimeUnit.SECONDS)) {
                        throw new AssertionError("first reservation was not released");
                    }
                }
                com.roamly.api.trade.RefundReservationCommand command = invocation.getArgument(1);
                var item = new RefundVoucherSnapshot("81", 1, false,
                        500L, 300L, 30L, 20L, 0L, 300L, 0L, 0L);
                return new RefundReservationReceipt(command.refundId(), "71", "7", "10",
                        "双人餐", 300L, "AUTO_APPROVED", List.of(item));
            } finally {
                concurrentTradeCalls.decrementAndGet();
                orderGuard.unlock();
            }
        });
        when(repository.findPaymentProvider(71L)).thenReturn("MOCK");
        when(repository.insertRefund(any(Long.class), any(), anyString(), any(), any(),
                anyString(), any())).thenReturn(1);
        when(repository.insertItem(any(Long.class), any(Long.class), any())).thenReturn(1);
        when(repository.insertAttempt(any(Long.class), any(Long.class), anyString(),
                any(Long.class), anyString())).thenReturn(1);

        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> createWithXid("xid-first", "refund-key-first"));
            org.junit.jupiter.api.Assertions.assertTrue(firstInsideTrade.await(2, TimeUnit.SECONDS));
            var second = executor.submit(() -> createWithXid("xid-second", "refund-key-second"));
            org.junit.jupiter.api.Assertions.assertFalse(second.isDone());
            assertEquals(1, tradeCalls.get());
            allowFirstToReturn.countDown();
            first.get(2, TimeUnit.SECONDS);
            second.get(2, TimeUnit.SECONDS);
        }
        assertEquals(1, maximumConcurrentTradeCalls.get());
    }

    private FinanceRefundTransaction.Outcome createWithXid(String xid, String key) {
        RootContext.bind(xid);
        try {
            return transaction.create(7L, 71L, List.of(81L), "PLAN_CHANGED", null,
                    key, key.repeat(4).substring(0, 64), "request-91");
        } finally {
            RootContext.unbind();
        }
    }
}
