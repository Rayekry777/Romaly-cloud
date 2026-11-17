package com.roamly.discovery.config;

import com.roamly.infrastructure.event.JdbcInbox;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

/** Discovery-local event infrastructure; no bean can access another service database. */
@Configuration
public class DiscoveryEventInfrastructureConfiguration {
    /** Commits Inbox deduplication and projection updates in one discovery transaction. */
    @Bean
    JdbcInbox discoveryInbox(JdbcTemplate jdbc, PlatformTransactionManager transactions) {
        return new JdbcInbox(jdbc, transactions);
    }
}
