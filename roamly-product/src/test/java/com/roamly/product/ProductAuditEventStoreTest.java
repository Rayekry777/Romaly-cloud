package com.roamly.product;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.ray.entity.VoucherProduct;
import com.roamly.api.event.DomainEvent;
import com.roamly.api.identity.AdminAuthority;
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

    @Test
    void appendsOffSaleReasonWithoutChangingActorScope() {
        JdbcOutbox outbox = mock(JdbcOutbox.class);
        ProductAuditEventStore store = new ProductAuditEventStore(outbox);
        var authority = new MerchantAuthority("7", "MANAGER", "ACTIVE", "10",
                List.of("merchant:voucher:manage"));
        var product = new VoucherProduct().setId(41L).setShopId(10L).setVersion(4);

        store.appendOffSale(authority, product, "request-product-off-sale", "暂停销售");

        ArgumentCaptor<DomainEvent> event = ArgumentCaptor.forClass(DomainEvent.class);
        verify(outbox).append(event.capture(), eq("roamly.domain-event"), eq(null));
        assertEquals("MERCHANT", event.getValue().payload().path("actorType").asString());
        assertEquals("MERCHANT_VOUCHER_OFF_SALE",
                event.getValue().payload().path("action").asString());
        assertEquals("暂停销售", event.getValue().payload().path("reason").asString());
        assertEquals(4, event.getValue().aggregateVersion());
    }

    @Test
    void appendsAdministratorPlatformSubsidyAudit() {
        JdbcOutbox outbox = mock(JdbcOutbox.class);
        ProductAuditEventStore store = new ProductAuditEventStore(outbox);
        var authority = new AdminAuthority("9", "PLATFORM_ADMIN", List.of("VOUCHER_REVIEW"));
        var product = new VoucherProduct().setId(41L).setVersion(4);

        store.appendPlatformSubsidyUpdated(authority, product, "request-subsidy", 500, 800);

        ArgumentCaptor<DomainEvent> event = ArgumentCaptor.forClass(DomainEvent.class);
        verify(outbox).append(event.capture(), eq("roamly.domain-event"), eq(null));
        assertEquals("ADMIN", event.getValue().payload().path("actorType").asString());
        assertEquals("9", event.getValue().payload().path("actorId").asString());
        assertEquals("VOUCHER_PLATFORM_SUBSIDY_UPDATED",
                event.getValue().payload().path("action").asString());
        assertEquals("每份平台补贴(分): 500 -> 800",
                event.getValue().payload().path("reason").asString());
        assertEquals(4, event.getValue().aggregateVersion());
    }

    @Test
    void appendsAdministratorReviewDecisionAudit() {
        JdbcOutbox outbox = mock(JdbcOutbox.class);
        ProductAuditEventStore store = new ProductAuditEventStore(outbox);
        var authority = new AdminAuthority("9", "PLATFORM_ADMIN", List.of("VOUCHER_REVIEW"));
        var product = new VoucherProduct().setId(41L).setReviewStatus("REJECTED").setVersion(5);

        store.appendReviewDecided(authority, product, "request-review", "资料不完整");

        ArgumentCaptor<DomainEvent> event = ArgumentCaptor.forClass(DomainEvent.class);
        verify(outbox).append(event.capture(), eq("roamly.domain-event"), eq(null));
        assertEquals("ADMIN", event.getValue().payload().path("actorType").asString());
        assertEquals("VOUCHER_REJECTED", event.getValue().payload().path("action").asString());
        assertEquals("资料不完整", event.getValue().payload().path("reason").asString());
        assertEquals(5, event.getValue().aggregateVersion());
    }
}
