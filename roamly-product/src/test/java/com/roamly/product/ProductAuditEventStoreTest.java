package com.roamly.product;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.ray.entity.VoucherProduct;
import com.roamly.api.event.DomainEvent;
import com.roamly.api.merchant.MerchantAuthority;
import com.roamly.infrastructure.event.JdbcOutbox;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class ProductAuditEventStoreTest {
    @Test
    void appendsProductMerchantAuditWithoutEntityOrTokenData() {
        JdbcOutbox outbox = mock(JdbcOutbox.class);
        ProductAuditEventStore store = new ProductAuditEventStore(outbox);
        var authority = new MerchantAuthority("7", "TENANT", "ACTIVE", "10",
                List.of("merchant:voucher:manage"));
        var product = new VoucherProduct().setId(41L).setShopId(10L).setProductType("CASH").setVersion(0);

        store.appendDraftCreated(authority, product, "request-product-create");

        ArgumentCaptor<DomainEvent> event = ArgumentCaptor.forClass(DomainEvent.class);
        verify(outbox).append(event.capture(), eq("roamly.domain-event"), eq(null));
        assertEquals("OperationAuditRecorded", event.getValue().eventType());
        assertEquals("roamly-product", event.getValue().producerService());
        assertEquals("MERCHANT", event.getValue().payload().path("actorType").asString());
        assertEquals("7", event.getValue().payload().path("actorId").asString());
        assertEquals("MERCHANT_VOUCHER_DRAFT_CREATED",
                event.getValue().payload().path("action").asString());
        assertEquals("41", event.getValue().payload().path("objectId").asString());
    }

    @Test
    void appendsSubmissionAuditWithCommittedAggregateVersion() {
        JdbcOutbox outbox = mock(JdbcOutbox.class);
        ProductAuditEventStore store = new ProductAuditEventStore(outbox);
        var authority = new MerchantAuthority("7", "TENANT", "ACTIVE", "10",
                List.of("merchant:voucher:manage"));
        var product = new VoucherProduct().setId(41L).setShopId(10L).setProductType("CASH").setVersion(3);

        store.appendSubmitted(authority, product, "request-product-submit");

        ArgumentCaptor<DomainEvent> event = ArgumentCaptor.forClass(DomainEvent.class);
        verify(outbox).append(event.capture(), eq("roamly.domain-event"), eq(null));
        assertEquals(3, event.getValue().aggregateVersion());
        assertEquals("MERCHANT_VOUCHER_SUBMITTED",
                event.getValue().payload().path("action").asString());
    }
}
