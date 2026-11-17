package com.roamly.finance.security;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;

import com.roamly.clients.merchant.MerchantAfterSalesClient;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import tools.jackson.databind.json.JsonMapper;

/** 以真实Servlet过滤器顺序验证售后经营门禁可直接读取原始请求。 */
@SpringBootTest(classes = MerchantAfterSalesBusinessFilterRuntimeTest.Config.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.config.name=merchant-after-sales-filter-test",
            "spring.cloud.nacos.discovery.enabled=false", "sa-token.is-print=false",
            "seata.enabled=false"})
class MerchantAfterSalesBusinessFilterRuntimeTest {
    @Configuration
    @EnableAutoConfiguration(exclude =
            org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration.class)
    @Import({MerchantAfterSalesBusinessFilter.class, FinanceMerchantAfterSalesAuthority.class})
    static class Config {
        @Bean MerchantAfterSalesClient merchantAfterSalesClient() {
            return mock(MerchantAfterSalesClient.class);
        }
    }

    @Value("${local.server.port}") int port;
    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void unauthenticatedRequestIsRejectedByBusinessGateInsteadOfFailingBeforeRequestBinding()
            throws Exception {
        HttpResponse<String> response = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port
                        + "/v1/merchant/after-sales?page=abc")).GET().build(),
                HttpResponse.BodyHandlers.ofString());

        assertEquals(401, response.statusCode());
        assertEquals("UNAUTHORIZED", json.readTree(response.body()).path("code").asString());
    }
}
