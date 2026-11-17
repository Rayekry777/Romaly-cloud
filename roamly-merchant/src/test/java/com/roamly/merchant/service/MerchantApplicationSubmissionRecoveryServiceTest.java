package com.roamly.merchant.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.merchant.entity.MerchantAccount;
import com.roamly.merchant.entity.MerchantApplication;
import com.roamly.merchant.enums.MerchantAccountStatus;
import com.roamly.merchant.enums.MerchantApplicationStatus;
import com.roamly.merchant.enums.MerchantRole;
import com.roamly.merchant.exception.BusinessException;
import com.roamly.merchant.mapper.MerchantAccountMapper;
import com.roamly.merchant.mapper.MerchantApplicationMapper;
import com.roamly.merchant.client.ApplicationMediaGateway;
import com.roamly.merchant.repository.ApplicationSubmissionRecoveryStore;
import com.roamly.api.platform.ApplicationMediaCommand;
import com.roamly.api.platform.ApplicationMediaSnapshot;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

class MerchantApplicationSubmissionRecoveryServiceTest {
    private ApplicationSubmissionRecoveryStore intents;
    private ApplicationMediaGateway media;
    private MerchantApplicationMapper applications;
    private MerchantAccountMapper accounts;
    private MerchantApplicationSubmissionRecoveryService service;
    private ApplicationSubmissionRecoveryStore.RecoverableIntent intent;

    @BeforeEach
    void setUp() {
        intents = mock(ApplicationSubmissionRecoveryStore.class);
        media = mock(ApplicationMediaGateway.class);
        applications = mock(MerchantApplicationMapper.class);
        accounts = mock(MerchantAccountMapper.class);
        PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
        when(transactions.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
        service = new MerchantApplicationSubmissionRecoveryService(
                intents, media, applications, accounts, transactions);
        var command = new ApplicationMediaCommand("8", "20", "9", List.of("10"));
        intent = new ApplicationSubmissionRecoveryStore.RecoverableIntent(
                "event-1", 20L, 8L, 1, "submit-key-0001", "f".repeat(64), command);
        when(intents.findRecoverable(any(Integer.class), any())).thenReturn(List.of(intent));
        when(applications.selectByIdForUpdate(20L)).thenReturn(application(1));
        when(accounts.selectByIdForUpdate(8L)).thenReturn(account());
        when(applications.update(any(), any())).thenReturn(1);
        when(accounts.update(any(), any())).thenReturn(1);
        when(media.bindForRecovery(any(), any())).thenReturn(new ApplicationMediaSnapshot(List.of()));
    }

    @Test
    void bindsAndAdvancesMatchingDraft() {
        var result = service.recoverBatch();

        assertEquals(1, result.recovered());
        assertEquals(0, result.retained());
        verify(media).bindForRecovery(MerchantApplicationServiceSupport.bindingKey(20L, "submit-key-0001"),
                intent.command());
        verify(intents).confirm("event-1", "f".repeat(64));
    }

    @Test
    void cancelsIntentWhenDraftChanged() {
        when(applications.selectByIdForUpdate(20L)).thenReturn(application(2));

        var result = service.recoverBatch();

        assertEquals(1, result.cancelled());
        verify(intents).cancel("event-1", "APPLICATION_CHANGED");
        verify(media, never()).bindForRecovery(any(), any());
    }

    @Test
    void retainsIntentWhenPlatformUnavailable() {
        when(media.bindForRecovery(any(), any())).thenThrow(
                new BusinessException(503, "PLATFORM_MEDIA_SERVICE_UNAVAILABLE", "暂不可用"));

        var result = service.recoverBatch();

        assertEquals(1, result.retained());
        verify(intents, never()).confirm(any(), any());
        verify(intents, never()).cancel(any(), any());
    }

    @Test
    void completesReceiptForAlreadySubmittedApplication() {
        var pending = application(2).setStatus(MerchantApplicationStatus.PENDING.name())
                .setSubmissionIdempotencyKey("submit-key-0001");
        when(applications.selectByIdForUpdate(20L)).thenReturn(pending);

        var result = service.recoverBatch();

        assertEquals(1, result.recovered());
        verify(media, never()).bindForRecovery(any(), any());
        verify(intents).confirm("event-1", "f".repeat(64));
    }

    private MerchantApplication application(int version) {
        return new MerchantApplication().setId(20L).setMerchantAccountId(8L)
                .setStatus(MerchantApplicationStatus.DRAFT.name()).setVersion(version)
                .setLicenseMediaId(9L).setGalleryMediaIdsJson("[10]");
    }

    private MerchantAccount account() {
        return new MerchantAccount().setId(8L).setRole(MerchantRole.VISITOR.name())
                .setStatus(MerchantAccountStatus.NOT_APPLIED.name()).setVersion(0);
    }
}
