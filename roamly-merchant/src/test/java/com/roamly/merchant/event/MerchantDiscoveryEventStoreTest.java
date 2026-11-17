package com.roamly.merchant.event;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import com.roamly.api.discovery.DiscoveryShopSnapshot;
import com.roamly.infrastructure.event.JdbcOutbox;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.transaction.PlatformTransactionManager;

class MerchantDiscoveryEventStoreTest {
    @Test
    void springSelectsExplicitProductionConstructorWhenTestConstructorAlsoExists() {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(JdbcTemplate.class, () -> mock(JdbcTemplate.class));
            context.registerBean(PlatformTransactionManager.class,
                    () -> mock(PlatformTransactionManager.class));
            context.registerBean(MerchantDiscoveryEventStore.class);
            context.refresh();

            assertNotNull(context.getBean(MerchantDiscoveryEventStore.class));
        }
    }

    @Test
    void appendsCompleteShopSnapshotWithIndependentVersion() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        JdbcOutbox outbox = mock(JdbcOutbox.class);
        var snapshot = new DiscoveryShopSnapshot(30, "门店", 106, 1, "美食", "火锅",
                "330100", "330106", "", "西湖", "地址", 120.1, 30.1, 80L,
                12, 3, 47, "09:00-18:00", "ACTIVE", 9,
                LocalDateTime.of(2026, 11, 5, 12, 0));
        org.mockito.Mockito.doReturn(List.of(snapshot)).when(jdbc).query(anyString(),
                org.mockito.ArgumentMatchers.<RowMapper<DiscoveryShopSnapshot>>any(), eq(30L));

        new MerchantDiscoveryEventStore(jdbc, outbox).appendShopChanged(30L, "trace-1");

        ArgumentCaptor<com.roamly.api.event.DomainEvent> event =
                ArgumentCaptor.forClass(com.roamly.api.event.DomainEvent.class);
        verify(outbox).append(event.capture(), eq("roamly.domain-event"), eq(null));
        assertEquals("ShopDiscoveryChanged", event.getValue().eventType());
        assertEquals("Shop", event.getValue().aggregateType());
        assertEquals(9L, event.getValue().aggregateVersion());
        assertEquals("roamly-merchant", event.getValue().producerService());
        assertEquals("门店", event.getValue().payload().path("name").asString());
    }
}
