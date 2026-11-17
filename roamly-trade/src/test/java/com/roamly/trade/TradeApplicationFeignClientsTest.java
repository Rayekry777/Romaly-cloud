package com.roamly.trade;

import static org.assertj.core.api.Assertions.assertThat;

import com.roamly.clients.finance.FinanceRedemptionClient;
import com.roamly.clients.identity.IdentityClient;
import org.junit.jupiter.api.Test;
import org.springframework.cloud.openfeign.EnableFeignClients;

/** Guards the production application entry point against omitting an internal Feign client. */
class TradeApplicationFeignClientsTest {

    @Test
    void registersFinanceRedemptionClient() {
        EnableFeignClients annotation = TradeApplication.class.getAnnotation(EnableFeignClients.class);

        assertThat(annotation).isNotNull();
        assertThat(annotation.clients()).contains(FinanceRedemptionClient.class,
                IdentityClient.class);
    }
}
