package com.roamly.finance.event;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.api.event.DomainEvent;
import com.roamly.infrastructure.event.JdbcOutbox;
import com.roamly.infrastructure.event.RocketMqEventTransport;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.json.JsonMapper;

/** 固定finance发布器只领取白名单事件并在Broker确认后确认Outbox。 */
class FinanceOutboxPublisherTest {
    private final JdbcOutbox outbox = mock(JdbcOutbox.class);
    private final RocketMqEventTransport transport = mock(RocketMqEventTransport.class);
    private final FinanceOutboxPublisher publisher = new FinanceOutboxPublisher(outbox, transport);

    @Test void runtimeConstructorIsExplicitlySelected() {
        boolean selected = java.util.Arrays.stream(FinanceOutboxPublisher.class.getConstructors())
                .anyMatch(constructor -> constructor.isAnnotationPresent(Autowired.class));
        assertTrue(selected, "Spring must not infer a constructor when the test seam also exists");
    }

    @Test void confirmsBrokerAcceptedEvent() {
        JdbcOutbox.Delivery delivery = delivery();
        when(outbox.claim(Duration.ofSeconds(30), "roamly-finance", "RefundStatusChanged"))
                .thenReturn(delivery);
        when(outbox.confirm(delivery)).thenReturn(true);

        assertEquals(FinanceOutboxPublisher.PublishResult.CONFIRMED,
                publisher.publishNext());
        verify(transport).send(delivery);
    }

    @Test void retainsOriginalEventAfterTransportFailure() {
        JdbcOutbox.Delivery delivery = delivery();
        when(outbox.claim(Duration.ofSeconds(30), "roamly-finance", "RefundStatusChanged"))
                .thenReturn(delivery);
        org.mockito.Mockito.doThrow(new IllegalStateException("broker unavailable"))
                .when(transport).send(delivery);

        assertEquals(FinanceOutboxPublisher.PublishResult.RETAINED,
                publisher.publishNext());
        verify(outbox).retry(delivery, Duration.ofSeconds(5));
    }

    private JdbcOutbox.Delivery delivery() {
        var event = new DomainEvent("event-91", "RefundStatusChanged", "VoucherRefund",
                "91", 4, Instant.parse("2026-10-27T04:00:00Z"), "trace-91",
                "roamly-finance", JsonMapper.builder().build().createObjectNode());
        return new JdbcOutbox.Delivery(event, "roamly.domain-event", "lease-91");
    }
}
