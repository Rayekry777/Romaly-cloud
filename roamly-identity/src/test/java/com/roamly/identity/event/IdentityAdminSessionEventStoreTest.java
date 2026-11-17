package com.roamly.identity.event;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.roamly.api.event.DomainEvent;
import com.roamly.infrastructure.event.JdbcOutbox;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

class IdentityAdminSessionEventStoreTest {
    @Test
    void appendsMinimalInvalidationPayloadInsideBusinessTransaction() {
        JdbcOutbox outbox = mock(JdbcOutbox.class);
        IdentityAdminSessionEventStore store = new IdentityAdminSessionEventStore(outbox,
            mock(TransactionTemplate.class));
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            store.append(7L, 3, "ROLE_CHANGED");
        } finally {
            TransactionSynchronizationManager.clear();
        }

        ArgumentCaptor<DomainEvent> event = ArgumentCaptor.forClass(DomainEvent.class);
        verify(outbox).append(event.capture(), eq("roamly.domain-event"), eq(null));
        assertEquals("AdminSessionInvalidated", event.getValue().eventType());
        assertEquals("7", event.getValue().aggregateId());
        assertEquals(3, event.getValue().aggregateVersion());
        assertEquals("7", event.getValue().payload().get("adminId").asText());
        assertEquals("ROLE_CHANGED", event.getValue().payload().get("reason").asText());
    }
}
