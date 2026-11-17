package com.roamly.product.config;

import com.roamly.infrastructure.event.JdbcOutbox;
import com.roamly.infrastructure.event.SeataGlobalOutcomeResolver;
import com.roamly.infrastructure.event.SeataGlobalStatusSource;
import com.roamly.infrastructure.event.SeataOutboxOutcomeCoordinator;
import com.roamly.infrastructure.event.SeataOutboxOutcomeRecovery;
import org.apache.seata.tm.api.GlobalTransactionContext;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;

/** 将product的UNKNOWN Outbox接入真实Seata终态查询；模糊状态绝不推断为提交。 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "seata.enabled", havingValue = "true")
public class ProductOutboxGlobalOutcomeConfiguration {
    @Bean
    JdbcOutbox productGlobalOutcomeOutbox(JdbcTemplate jdbc,
            PlatformTransactionManager transactions) {
        return new JdbcOutbox(jdbc, transactions);
    }

    @Bean
    SeataGlobalStatusSource productSeataGlobalStatusSource() {
        return xid -> GlobalTransactionContext.reload(xid).getStatus().name();
    }

    @Bean
    SeataOutboxOutcomeRecovery productOutboxOutcomeRecovery(JdbcOutbox productGlobalOutcomeOutbox,
            SeataGlobalStatusSource productSeataGlobalStatusSource) {
        var resolver = new SeataGlobalOutcomeResolver(productGlobalOutcomeOutbox);
        var coordinator = new SeataOutboxOutcomeCoordinator(productSeataGlobalStatusSource, resolver);
        return new SeataOutboxOutcomeRecovery(productGlobalOutcomeOutbox, coordinator);
    }
}
