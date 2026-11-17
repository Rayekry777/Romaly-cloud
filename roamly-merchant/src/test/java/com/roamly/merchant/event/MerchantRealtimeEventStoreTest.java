package com.roamly.merchant.event;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.roamly.merchant.entity.MerchantApplication;
import com.roamly.merchant.entity.Shop;
import com.roamly.merchant.enums.ShopGovernanceCommandType;
import com.roamly.api.event.DomainEvent;
import com.roamly.infrastructure.event.JdbcOutbox;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class MerchantRealtimeEventStoreTest {
    private final JdbcOutbox outbox = mock(JdbcOutbox.class);
    private final MerchantRealtimeEventStore store = new MerchantRealtimeEventStore(outbox);

    @Test void approvalUsesApplicationResourceAndStringShopId() {
        MerchantApplication application = new MerchantApplication().setId(20L).setVersion(2)
            .setStatus("APPROVED").setReviewDecision("APPROVAL");

        store.appendApplicationDecision(application, 30L, "review-key", "request-1");

        DomainEvent event = capture();
        assertEquals("MERCHANT_REVIEWED", event.eventType());
        assertEquals("MerchantApplication", event.aggregateType());
        assertEquals("20", event.aggregateId());
        assertEquals(2, event.aggregateVersion());
        assertEquals("30", event.payload().path("shopId").asString());
        assertEquals("roamly-merchant", event.producerService());
        assertEquals("request-1", event.traceId());
    }

    @Test void rejectionPreservesNullShopAndStableEventId() {
        MerchantApplication application = new MerchantApplication().setId(20L).setVersion(2)
            .setStatus("REJECTED").setReviewDecision("REJECTION");
        store.appendApplicationDecision(application, null, "review-key", "request-1");
        String first = capture().eventId();
        reset(outbox);

        store.appendApplicationDecision(application, null, "review-key", "request-2");

        DomainEvent repeated = capture();
        assertEquals(first, repeated.eventId());
        assertTrue(repeated.payload().path("shopId").isNull());
        assertEquals(64, repeated.eventId().length());
    }

    @Test void governanceUsesShopAsResourceAndPayload() {
        Shop shop = new Shop().setId(30L).setVersion(4).setStatus("ACTIVE");

        store.appendShopGovernance(shop, ShopGovernanceCommandType.ACTIVATION, "govern-key", "request-3");

        DomainEvent event = capture();
        assertEquals("Shop", event.aggregateType());
        assertEquals("30", event.aggregateId());
        assertEquals("30", event.payload().path("shopId").asString());
        assertEquals("ACTIVATION", event.payload().path("command").asString());
    }

    private DomainEvent capture() {
        ArgumentCaptor<DomainEvent> event = ArgumentCaptor.forClass(DomainEvent.class);
        verify(outbox).append(event.capture(), eq("roamly.realtime-event"), isNull());
        return event.getValue();
    }
}
