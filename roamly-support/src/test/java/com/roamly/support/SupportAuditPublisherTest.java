package com.roamly.support;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.api.event.DomainEvent;
import com.roamly.api.platform.AuditAppendCommand;
import com.roamly.api.platform.AuditReceipt;
import com.roamly.clients.PlatformAuditClient;
import com.roamly.infrastructure.event.JdbcOutbox;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** 固定support审计的回执确认、失败保留和空队列语义。 */
class SupportAuditPublisherTest {
    private final JdbcOutbox outbox = mock(JdbcOutbox.class);
    private final PlatformAuditClient platform = mock(PlatformAuditClient.class);
    private final SupportAuditPublisher publisher =
            new SupportAuditPublisher(outbox, platform);

    @Test
    void confirmsOnlyAfterValidPlatformReceipt() {
        var delivery = delivery();
        when(outbox.claim(Duration.ofSeconds(30), "roamly-support",
                "OperationAuditRecorded")).thenReturn(delivery);
        when(platform.append(org.mockito.ArgumentMatchers.eq("event-1"),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.eq("event-1"),
                org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(new AuditReceipt("101"));
        when(outbox.confirm(delivery)).thenReturn(true);

        assertEquals(SupportAuditPublisher.PublishResult.CONFIRMED,
                publisher.publishNext());
        verify(outbox).confirm(delivery);
        verify(outbox, never()).retry(
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void retainsSameEventWhenPlatformFails() {
        var delivery = delivery();
        when(outbox.claim(Duration.ofSeconds(30), "roamly-support",
                "OperationAuditRecorded")).thenReturn(delivery);
        when(platform.append(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString()))
                .thenThrow(new IllegalStateException("platform unavailable"));
        when(outbox.retry(delivery, Duration.ofSeconds(5))).thenReturn(true);

        assertEquals(SupportAuditPublisher.PublishResult.RETAINED,
                publisher.publishNext());
        verify(outbox).retry(delivery, Duration.ofSeconds(5));
        verify(outbox, never()).confirm(delivery);
    }

    @Test
    void returnsEmptyWithoutCallingPlatform() {
        assertEquals(SupportAuditPublisher.PublishResult.EMPTY,
                publisher.publishNext());
        verify(platform, never()).append(
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.anyString());
    }

    private JdbcOutbox.Delivery delivery() {
        var command = new AuditAppendCommand("ADMIN", "9",
                "CUSTOMER_SERVICE_REPLY_CREATED", "CUSTOMER_SERVICE_TICKET",
                "71", "SUCCEEDED", null, "event-1");
        DomainEvent event = new DomainEvent("event-1", "OperationAuditRecorded",
                "CustomerServiceTicket", "71", 5L, Instant.parse("2026-10-29T04:30:00Z"),
                "event-1", "roamly-support",
                JsonMapper.builder().build().valueToTree(command));
        return new JdbcOutbox.Delivery(event, "roamly.domain-event", "lease-1");
    }
}
