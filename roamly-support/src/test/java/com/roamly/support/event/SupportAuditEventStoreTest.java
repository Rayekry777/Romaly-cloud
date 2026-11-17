package com.roamly.support.event;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.roamly.api.event.DomainEvent;
import com.roamly.api.identity.AdminAuthority;
import com.roamly.infrastructure.event.JdbcOutbox;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

/** 确保客服审计只生成白名单事件且不夹带登录凭据。 */
class SupportAuditEventStoreTest {
    private final JdbcOutbox outbox = mock(JdbcOutbox.class);
    private final SupportAuditEventStore store = new SupportAuditEventStore(outbox);

    @Test
    void writesVersionedCustomerServiceAuditEnvelope() {
        store.append(new AdminAuthority("9", "CUSTOMER_SERVICE",
                        List.of("CUSTOMER_SERVICE_MANAGE")),
                "CUSTOMER_SERVICE_STATUS_CHANGED", 71L, 5L);

        ArgumentCaptor<DomainEvent> event = ArgumentCaptor.forClass(DomainEvent.class);
        verify(outbox).append(event.capture(),
                org.mockito.ArgumentMatchers.eq("roamly.domain-event"),
                org.mockito.ArgumentMatchers.isNull());
        assertEquals("OperationAuditRecorded", event.getValue().eventType());
        assertEquals("CustomerServiceTicket", event.getValue().aggregateType());
        assertEquals("71", event.getValue().aggregateId());
        assertEquals(5L, event.getValue().aggregateVersion());
        assertEquals("roamly-support", event.getValue().producerService());
        assertEquals("CUSTOMER_SERVICE_TICKET",
                event.getValue().payload().path("objectType").asString());
        assertEquals("9", event.getValue().payload().path("actorId").asString());
    }

    @Test
    void allowsTagReplacementAndRejectsUnmigratedAuditAction() {
        store.append(new AdminAuthority("9", "PLATFORM_ADMIN", List.of()),
                "CUSTOMER_SERVICE_TAGS_REPLACED", 71L, 6L);
        store.appendQuickReply(new AdminAuthority("9", "PLATFORM_ADMIN", List.of()),
                "CUSTOMER_SERVICE_QUICK_REPLY_CREATED", 81L, "TEAM", 1L);
        assertThrows(IllegalArgumentException.class, () -> store.append(
                new AdminAuthority("9", "PLATFORM_ADMIN", List.of()),
                "CUSTOMER_SERVICE_QUICK_REPLY_CREATED", 71L, 6L));
        assertThrows(IllegalArgumentException.class, () -> store.appendQuickReply(
                new AdminAuthority("9", "PLATFORM_ADMIN", List.of()),
                "CUSTOMER_SERVICE_TAGS_REPLACED", 81L, "TEAM", 1L));
    }
}
