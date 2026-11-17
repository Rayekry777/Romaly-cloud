package com.roamly.finance.service;

import com.roamly.finance.exception.FinanceBusinessException;
import com.roamly.finance.repository.FinanceSettlementRepository;
import com.roamly.finance.security.FinanceAdminAuthorityService;
import com.roamly.finance.security.FinanceMerchantAuthorityService;
import com.roamly.finance.transaction.FinanceSettlementRetryTransaction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.api.merchant.MerchantAuthority;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 固定结算批次权限、门店隔离、排序结果映射和错误语义。 */
class FinanceSettlementServiceTest {
    private final FinanceAdminAuthorityService admins = mock(FinanceAdminAuthorityService.class);
    private final FinanceMerchantAuthorityService merchants =
            mock(FinanceMerchantAuthorityService.class);
    private final FinanceSettlementRepository repository = mock(FinanceSettlementRepository.class);
    private final FinanceSettlementRetryTransaction retries =
            mock(FinanceSettlementRetryTransaction.class);
    private final FinanceSettlementExecutionWorker worker =
            mock(FinanceSettlementExecutionWorker.class);
    private FinanceSettlementService service;

    @BeforeEach
    void setUp() {
        service = new FinanceSettlementService(admins, merchants, repository, retries, worker);
    }

    @Test
    void listsAdminBatchesWithDedicatedPermission() {
        var batch = batch(91L, 31L, "SUCCEEDED");
        when(repository.findAll(2, 10)).thenReturn(
                new FinanceSettlementRepository.SettlementPage(List.of(batch), 11));

        var result = service.listAdmin(2, 10);

        assertEquals(11, result.total());
        assertEquals("91", result.items().getFirst().id());
        assertEquals("31", result.items().getFirst().shopId());
        verify(admins).current(FinanceSettlementService.PERMISSION);
    }

    @Test
    void limitsMerchantListAndDetailToAuthoritativeShop() {
        when(merchants.current()).thenReturn(new MerchantAuthority(
                "7", "OWNER", "ACTIVE", "31", List.of()));
        var batch = batch(91L, 31L, "PROCESSING");
        when(repository.findByShop(31L, 1, 20)).thenReturn(
                new FinanceSettlementRepository.SettlementPage(List.of(batch), 1));
        when(repository.findByIdAndShop(91L, 31L)).thenReturn(batch);

        assertEquals("91", service.listMerchant(1, 20).items().getFirst().id());
        assertEquals("PROCESSING", service.getMerchant(91L).status());
        verify(repository).findByShop(31L, 1, 20);
        verify(repository).findByIdAndShop(91L, 31L);
    }

    @Test
    void hidesMissingAndCrossShopDetailsWithSameError() {
        when(merchants.current()).thenReturn(new MerchantAuthority(
                "7", "OWNER", "ACTIVE", "31", List.of()));
        when(repository.findByIdAndShop(92L, 31L)).thenReturn(null);

        FinanceBusinessException missing = assertThrows(FinanceBusinessException.class,
                () -> service.getMerchant(92L));

        assertEquals(404, missing.status());
        assertEquals("SETTLEMENT_NOT_FOUND", missing.code());
    }

    @Test
    void mapsFailureAndProcessedTimeWithoutChangingSnapshots() {
        LocalDateTime processed = LocalDateTime.of(2026, 10, 27, 2, 5);
        var failed = new FinanceSettlementRepository.SettlementBatch(93L, 32L,
                LocalDate.of(2026, 10, 27), "FAILED", -1200L,
                "MOCK_CHANNEL_FAILED", processed);
        when(repository.findById(93L)).thenReturn(failed);

        var result = service.getAdmin(93L);

        assertEquals(-1200L, result.totalAmount());
        assertEquals("MOCK_CHANNEL_FAILED", result.failureReason());
        assertEquals(processed, result.processedTime());
    }

    @Test
    void newRetryRunsWorkerWhileSameKeyReplayOnlyReturnsCurrentBatch() {
        var succeeded = batch(91L, 31L, "SUCCEEDED");
        when(retries.prepare(91L, "retry-key-91")).thenReturn(
                new FinanceSettlementRetryTransaction.RetryAttempt(101L, true),
                new FinanceSettlementRetryTransaction.RetryAttempt(101L, false));
        when(repository.findById(91L)).thenReturn(succeeded);

        assertEquals("SUCCEEDED", service.retryAdmin(91L, "retry-key-91").status());
        assertEquals("SUCCEEDED", service.retryAdmin(91L, "retry-key-91").status());

        verify(worker).execute(101L, "admin-settlement-retry");
    }

    private FinanceSettlementRepository.SettlementBatch batch(long id, long shopId,
            String status) {
        return new FinanceSettlementRepository.SettlementBatch(id, shopId,
                LocalDate.of(2026, 10, 27), status, 8800L, null,
                LocalDateTime.of(2026, 10, 27, 2, 1));
    }
}
