package com.roamly.product.event;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import com.roamly.product.entity.VoucherProduct;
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
        var product = product(0);

        store.appendDraftCreated(authority, product, "request-product-create");

        ArgumentCaptor<DomainEvent> event = ArgumentCaptor.forClass(DomainEvent.class);
        verify(outbox, times(2)).append(event.capture(), eq("roamly.domain-event"), eq(null));
        assertEquals("OperationAuditRecorded", audit(event).eventType());
        assertEquals("roamly-product", audit(event).producerService());
        assertEquals("MERCHANT", audit(event).payload().path("actorType").asString());
        assertEquals("7", audit(event).payload().path("actorId").asString());
        assertEquals("MERCHANT_VOUCHER_DRAFT_CREATED",
                audit(event).payload().path("action").asString());
        assertEquals("41", audit(event).payload().path("objectId").asString());
        assertEquals("ProductDiscoveryChanged", discovery(event).eventType());
        assertEquals("41", discovery(event).payload().path("productId").asString());
    }

    @Test
    void appendsSubmissionAuditWithCommittedAggregateVersion() {
        JdbcOutbox outbox = mock(JdbcOutbox.class);
        ProductAuditEventStore store = new ProductAuditEventStore(outbox);
        var authority = new MerchantAuthority("7", "TENANT", "ACTIVE", "10",
                List.of("merchant:voucher:manage"));
        var product = product(3);

        store.appendSubmitted(authority, product, "request-product-submit");

        ArgumentCaptor<DomainEvent> event = ArgumentCaptor.forClass(DomainEvent.class);
        verify(outbox, times(2)).append(event.capture(), eq("roamly.domain-event"), eq(null));
        assertEquals(3, audit(event).aggregateVersion());
        assertEquals("MERCHANT_VOUCHER_SUBMITTED",
                audit(event).payload().path("action").asString());
    }

    @Test
    void appendsOffSaleReasonWithoutChangingActorScope() {
        JdbcOutbox outbox = mock(JdbcOutbox.class);
        ProductAuditEventStore store = new ProductAuditEventStore(outbox);
        var authority = new MerchantAuthority("7", "MANAGER", "ACTIVE", "10",
                List.of("merchant:voucher:manage"));
        var product = product(4);

        store.appendOffSale(authority, product, "request-product-off-sale", "暂停销售");

        ArgumentCaptor<DomainEvent> event = ArgumentCaptor.forClass(DomainEvent.class);
        verify(outbox, times(2)).append(event.capture(), eq("roamly.domain-event"), eq(null));
        assertEquals("MERCHANT", audit(event).payload().path("actorType").asString());
        assertEquals("MERCHANT_VOUCHER_OFF_SALE",
                audit(event).payload().path("action").asString());
        assertEquals("暂停销售", audit(event).payload().path("reason").asString());
        assertEquals(4, audit(event).aggregateVersion());
    }

    @Test
    void appendsAdministratorPlatformSubsidyAudit() {
        JdbcOutbox outbox = mock(JdbcOutbox.class);
        ProductAuditEventStore store = new ProductAuditEventStore(outbox);
        var authority = new AdminAuthority("9", "PLATFORM_ADMIN", List.of("VOUCHER_REVIEW"));
        var product = product(4);

        store.appendPlatformSubsidyUpdated(authority, product, "request-subsidy", 500, 800);

        ArgumentCaptor<DomainEvent> event = ArgumentCaptor.forClass(DomainEvent.class);
        verify(outbox, times(2)).append(event.capture(), eq("roamly.domain-event"), eq(null));
        assertEquals("ADMIN", audit(event).payload().path("actorType").asString());
        assertEquals("9", audit(event).payload().path("actorId").asString());
        assertEquals("VOUCHER_PLATFORM_SUBSIDY_UPDATED",
                audit(event).payload().path("action").asString());
        assertEquals("每份平台补贴(分): 500 -> 800",
                audit(event).payload().path("reason").asString());
        assertEquals(4, audit(event).aggregateVersion());
    }

    @Test
    void appendsAdministratorReviewDecisionAudit() {
        JdbcOutbox outbox = mock(JdbcOutbox.class);
        ProductAuditEventStore store = new ProductAuditEventStore(outbox);
        var authority = new AdminAuthority("9", "PLATFORM_ADMIN", List.of("VOUCHER_REVIEW"));
        var product = product(5).setReviewStatus("REJECTED");

        store.appendReviewDecided(authority, product, "request-review", "资料不完整");

        ArgumentCaptor<DomainEvent> event = ArgumentCaptor.forClass(DomainEvent.class);
        verify(outbox, times(2)).append(event.capture(), eq("roamly.domain-event"), eq(null));
        assertEquals("ADMIN", audit(event).payload().path("actorType").asString());
        assertEquals("VOUCHER_REJECTED", audit(event).payload().path("action").asString());
        assertEquals("资料不完整", audit(event).payload().path("reason").asString());
        assertEquals(5, audit(event).aggregateVersion());
    }

    @Test
    void holdsTradeSnapshotUntilExplicitGlobalCommit() {
        JdbcOutbox outbox = mock(JdbcOutbox.class);
        ProductAuditEventStore store = new ProductAuditEventStore(outbox);

        store.appendDiscoveryChanged(product(6), "trade-stock", "seata-xid-41");
        store.markGlobalCommitted("seata-xid-41");

        ArgumentCaptor<DomainEvent> event = ArgumentCaptor.forClass(DomainEvent.class);
        verify(outbox).append(event.capture(), eq("roamly.domain-event"), eq("seata-xid-41"));
        assertEquals("ProductDiscoveryChanged", event.getValue().eventType());
        verify(outbox).resolveGlobalOutcome("seata-xid-41",
                JdbcOutbox.GlobalOutcome.COMMITTED,
                "seata-global-transaction-returned-success");
    }

    private DomainEvent audit(ArgumentCaptor<DomainEvent> events) {
        return events.getAllValues().getFirst();
    }

    private DomainEvent discovery(ArgumentCaptor<DomainEvent> events) {
        return events.getAllValues().get(1);
    }

    private VoucherProduct product(int version) {
        return new VoucherProduct().setId(41L).setShopId(10L).setProductType("CASH")
                .setTitle("代金券").setTotalUseCount(1).setAvailableStock(8).setSoldCount(2)
                .setReviewStatus("DRAFT").setVersion(version);
    }
}
