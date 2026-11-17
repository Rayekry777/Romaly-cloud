package com.roamly.identity.service;

import com.roamly.identity.event.IdentityAdminSessionEventStore;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.Mockito.mock;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

class IdentityAdminSessionEventWiringTest {
    @Test
    void springSelectsProductionConstructor() {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(JdbcTemplate.class, () -> mock(JdbcTemplate.class));
            context.registerBean(PlatformTransactionManager.class,
                () -> mock(PlatformTransactionManager.class));
            context.register(IdentityAdminSessionEventStore.class);
            context.refresh();

            assertNotNull(context.getBean(IdentityAdminSessionEventStore.class));
        }
    }
}
