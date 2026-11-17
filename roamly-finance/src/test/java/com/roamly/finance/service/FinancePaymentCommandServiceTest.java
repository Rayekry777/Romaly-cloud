package com.roamly.finance.service;

import com.roamly.finance.exception.FinanceBusinessException;
import com.roamly.finance.repository.FinancePaymentRepository;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.times;

import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import com.roamly.api.finance.PaymentCaptureCommand;
import com.roamly.infrastructure.event.JdbcCommandDeduplication;
import java.time.LocalDateTime;
import java.util.function.Supplier;
import java.util.concurrent.atomic.AtomicReference;
import org.mockito.ArgumentCaptor;
import org.apache.seata.core.context.RootContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 固定支付事实、全局事务门禁和冻结账本的本地业务边界。 */
class FinancePaymentCommandServiceTest {
    private final FinancePaymentRepository payments = mock(FinancePaymentRepository.class);
    private final JdbcCommandDeduplication commands = mock(JdbcCommandDeduplication.class);
    private final IdentifierGenerator identifiers = mock(IdentifierGenerator.class);
    private final JsonMapper json = JsonMapper.builder().build();
    private FinancePaymentCommandService service;

    @BeforeEach
    void setUp() {
        service = new FinancePaymentCommandService(payments, commands, identifiers, json);
        when(commands.execute(anyString(), anyString(), anyString(), anyString(), any()))
                .thenAnswer(invocation -> {
                    Supplier<JsonNode> action = invocation.getArgument(4);
                    return action.get();
                });
        when(identifiers.nextId(any())).thenReturn(101L, 201L);
        when(payments.insertPayment(any(Long.class), any(Long.class), any(Long.class),
                anyString(), anyString(), anyString(), any(Long.class), any(), any()))
                .thenReturn(1);
        when(payments.insertFrozenLedger(any(Long.class), any(Long.class), any(Long.class),
                any(Long.class), any())).thenReturn(1);
    }

    @AfterEach
    void clearXid() {
        if (RootContext.getXID() != null) {
            RootContext.unbind();
        }
    }

    @Test
    void failedMockPersistsOnlyFailedPaymentFact() {
        var receipt = service.capture("roamly-trade", "payment-key-001", command("MOCK_FAILURE"));

        assertEquals("FAILED", receipt.status());
        assertEquals("模拟支付失败", receipt.failureReason());
        verify(payments).insertPayment(101L, 31L, 7L, "payment-key-001",
                "MOCK", "FAILED", 9900L, "模拟支付失败", time());
        verify(payments, never()).insertFrozenLedger(any(Long.class), any(Long.class),
                any(Long.class), any(Long.class), any());
    }

    @Test
    void successfulMockRequiresInboundGlobalTransaction() {
        var error = assertThrows(FinanceBusinessException.class,
                () -> service.capture("roamly-trade", "payment-key-002", command("MOCK_SUCCESS")));

        assertEquals("PAYMENT_GLOBAL_TRANSACTION_REQUIRED", error.code());
        verify(payments, never()).insertPayment(any(Long.class), any(Long.class), any(Long.class),
                anyString(), anyString(), anyString(), any(Long.class), any(), any());
    }

    @Test
    void successfulMockPersistsPaymentAndFrozenLedgerInBoundXid() {
        RootContext.bind("192.168.126.129:8091:10001");

        var receipt = service.capture("roamly-trade", "payment-key-003", command("MOCK_SUCCESS"));

        assertEquals("SUCCEEDED", receipt.status());
        assertNull(receipt.failureReason());
        verify(payments).insertPayment(101L, 31L, 7L, "payment-key-003",
                "MOCK", "SUCCEEDED", 9900L, null, time());
        verify(payments).insertFrozenLedger(201L, 4L, 31L, 9900L, time());
    }

    @Test
    void existingCompletedFactWinsWithoutDuplicateWrites() {
        var existing = new FinancePaymentRepository.PaymentFact(401L, 31L, 7L,
                "previous-key", "MOCK", "SUCCEEDED", 9900L, null, time(), 4L);
        when(payments.findCompletedForUpdate(31L)).thenReturn(existing);

        var receipt = service.capture("roamly-trade", "payment-key-004", command("MOCK_SUCCESS"));

        assertEquals("401", receipt.transactionId());
        verify(payments, never()).insertPayment(any(Long.class), any(Long.class), any(Long.class),
                anyString(), anyString(), anyString(), any(Long.class), any(), any());
    }

    @Test
    void rejectsIncompatibleExistingFact() {
        var existing = new FinancePaymentRepository.PaymentFact(401L, 31L, 8L,
                "previous-key", "MOCK", "SUCCEEDED", 9900L, null, time(), 4L);
        when(payments.findCompletedForUpdate(31L)).thenReturn(existing);

        var error = assertThrows(FinanceBusinessException.class,
                () -> service.capture("roamly-trade", "payment-key-005", command("MOCK_SUCCESS")));

        assertEquals("PAYMENT_FACT_CONFLICT", error.code());
    }

    @Test
    void rejectsCompletedPaymentWhoseFrozenLedgerBelongsToAnotherShop() {
        var existing = new FinancePaymentRepository.PaymentFact(401L, 31L, 7L,
                "previous-key", "MOCK", "SUCCEEDED", 9900L, null, time(), 5L);
        when(payments.findCompletedForUpdate(31L)).thenReturn(existing);

        var error = assertThrows(FinanceBusinessException.class,
                () -> service.capture("roamly-trade", "payment-key-007", command("MOCK_SUCCESS")));

        assertEquals("PAYMENT_FACT_CONFLICT", error.code());
    }

    @Test
    void translatesCommandFingerprintConflict() {
        doThrow(new JdbcCommandDeduplication.FingerprintConflict()).when(commands)
                .execute(anyString(), anyString(), anyString(), anyString(), any());

        var error = assertThrows(FinanceBusinessException.class,
                () -> service.capture("roamly-trade", "payment-key-006", command("MOCK_FAILURE")));

        assertEquals("PAYMENT_IDEMPOTENCY_CONFLICT", error.code());
    }

    @Test
    void fingerprintKeepsFirstFactWhenOnlyScenarioOrClientTimeChanges() {
        var stored = new AtomicReference<JsonNode>();
        org.mockito.Mockito.doAnswer(invocation -> {
                    if (stored.get() == null) {
                        Supplier<JsonNode> action = invocation.getArgument(4);
                        stored.set(action.get());
                    }
                    return stored.get();
                }).when(commands).execute(anyString(), anyString(), anyString(), anyString(), any());
        var first = service.capture("roamly-trade", "payment-key-008", command("MOCK_FAILURE"));
        var replay = service.capture("roamly-trade", "payment-key-008",
                new PaymentCaptureCommand("31", "7", "4", 9900L, "MOCK",
                        "MOCK_SUCCESS", time().plusMinutes(2)));

        var fingerprints = ArgumentCaptor.forClass(String.class);
        verify(commands, times(2)).execute(anyString(), anyString(), anyString(),
                fingerprints.capture(), any());
        assertEquals(fingerprints.getAllValues().get(0), fingerprints.getAllValues().get(1));
        assertEquals("FAILED", first.status());
        assertEquals("FAILED", replay.status());
    }

    @Test
    void resolvesKeyedFactWithoutCreatingAnotherPayment() {
        var existing = new FinancePaymentRepository.PaymentFact(401L, 31L, 7L,
                "payment-key-009", "MOCK", "FAILED", 9900L, "模拟支付失败", time(), null);
        when(payments.findResolution(31L, "payment-key-009")).thenReturn(existing);

        var resolution = service.resolve("31", "payment-key-009");

        assertEquals(true, resolution.resolved());
        assertEquals("FAILED", resolution.payment().status());
        verify(payments, never()).insertPayment(any(Long.class), any(Long.class), any(Long.class),
                anyString(), anyString(), anyString(), any(Long.class), any(), any());
    }

    private PaymentCaptureCommand command(String scenario) {
        return new PaymentCaptureCommand("31", "7", "4", 9900L, "MOCK", scenario, time());
    }

    private LocalDateTime time() {
        return LocalDateTime.of(2026, 10, 25, 10, 30, 15);
    }
}
