package com.roamly.finance.controller;

import com.roamly.finance.config.FinanceWebConfiguration;
import com.roamly.finance.exception.FinanceExceptionHandler;
import com.roamly.finance.service.ManagedRefundService;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import tools.jackson.databind.json.JsonMapper;

/** 实际HTTP验证三写OpenAPI、Bearer、DTO边界与Knife4j页面。 */
@SpringBootTest(classes = ManagedRefundOpenApiRuntimeTest.Config.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.config.name=managed-refund-contract-test",
            "spring.cloud.nacos.discovery.enabled=false", "sa-token.is-print=false", "seata.enabled=false"})
class ManagedRefundOpenApiRuntimeTest {
    @Configuration
    @EnableAutoConfiguration(exclude = org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration.class)
    @Import({ManagedRefundController.class, FinanceExceptionHandler.class, FinanceWebConfiguration.class})
    static class Config {
        @Bean ManagedRefundService service() { return mock(ManagedRefundService.class); }
    }
    @Value("${local.server.port}") int port;
    @Test void actualOperationsHaveStableIdSecurityErrorsAndDescriptionLimit() throws Exception {
        var json = JsonMapper.builder().build().readTree(get("/v3/api-docs").body());
        var paths = List.of("~1v1~1admin~1refunds", "~1v1~1admin~1refunds~1{id}~1retry", "~1v1~1merchant~1after-sales");
        var operations = List.of("createAdminRefund", "retryAdminRefund", "createMerchantAfterSale");
        for (int i = 0; i < paths.size(); i++) {
            var operation = json.at("/paths/" + paths.get(i) + "/post");
            assertEquals(operations.get(i), operation.path("operationId").asString());
            assertTrue(operation.path("security").get(0).has("BearerAuth"));
            for (String code : List.of("200", "400", "401", "403", "404", "409", "503")) {
                assertTrue(operation.path("responses").has(code), paths.get(i) + ":" + code);
            }
        }
        assertEquals(100, json.at("/components/schemas/AdminRefundDTO/properties/description/maxLength").asInt());
        assertEquals(100, json.at("/components/schemas/MerchantRefundDTO/properties/description/maxLength").asInt());
        assertEquals(200, get("/doc.html").statusCode());
    }
    private HttpResponse<String> get(String path) throws Exception {
        return HttpClient.newHttpClient().send(HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + port + path)).GET().build(), HttpResponse.BodyHandlers.ofString());
    }
}
