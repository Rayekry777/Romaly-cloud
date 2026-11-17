package com.roamly.product.job;

import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.infrastructure.event.SeataOutboxOutcomeRecovery;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class ProductOutboxGlobalOutcomeScheduleTest {
    @Test
    void reconcilesFiniteUnknownBatchWithoutGuessingOutcome() {
        SeataOutboxOutcomeRecovery recovery = mock(SeataOutboxOutcomeRecovery.class);
        when(recovery.recover(Duration.ofSeconds(1), 20))
                .thenReturn(new SeataOutboxOutcomeRecovery.Batch(3, 1, 1, 1, 0));

        new ProductOutboxGlobalOutcomeSchedule(recovery).recoverUnknown();

        verify(recovery).recover(Duration.ofSeconds(1), 20);
    }

    @Test
    void retainsUnknownRowsWhenRecoveryInfrastructureFails() {
        SeataOutboxOutcomeRecovery recovery = mock(SeataOutboxOutcomeRecovery.class);
        doThrow(new IllegalStateException("tc unavailable"))
                .when(recovery).recover(Duration.ofSeconds(1), 20);

        new ProductOutboxGlobalOutcomeSchedule(recovery).recoverUnknown();

        verify(recovery).recover(Duration.ofSeconds(1), 20);
    }
}
