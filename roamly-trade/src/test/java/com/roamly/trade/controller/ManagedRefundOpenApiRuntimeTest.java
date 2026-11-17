package com.roamly.trade.controller;

import com.roamly.trade.config.TradeWebConfiguration;
import com.roamly.trade.controller.internal.InternalTradeManagedRefundController;
import com.roamly.trade.service.TradeManagedRefundReservationService;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

import com.roamly.trade.exception.GlobalExceptionHandler;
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

/** 启动真实文档端点验证管理退款命令路径、scope安全面和DTO。 */
@SpringBootTest(classes = ManagedRefundOpenApiRuntimeTest.Config.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.config.name=managed-refund-test",
                "spring.cloud.nacos.discovery.enabled=false",
                "springdoc.swagger-ui.enabled=false", "seata.enabled=false"})
class ManagedRefundOpenApiRuntimeTest {
    @Configuration
    @EnableAutoConfiguration(exclude = org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration.class)
    @Import({InternalTradeManagedRefundController.class, TradeWebConfiguration.class,
            GlobalExceptionHandler.class})
    static class Config {
        @Bean TradeManagedRefundReservationService managedRefunds() {
            return mock(TradeManagedRefundReservationService.class);
        }
    }

    @Value("${local.server.port}") int port;

    @Test void actualOpenApiPublishesOnlyTheExactInternalCommandContract() throws Exception {
        HttpClient client = HttpClient.newHttpClient();
        var response = client.send(HttpRequest.newBuilder(URI.create(
                "http://127.0.0.1:" + port + "/v3/api-docs")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode());
        var json = JsonMapper.builder().build().readTree(response.body());
        var operation = json.at("/paths/~1internal~1v1~1refunds~1managed-reservations/post");
        assertEquals("reserveManagedRefundVouchers", operation.path("operationId").asString());
        assertTrue(operation.path("security").get(0).has("ServiceIdentity"));
        for (String status : new String[]{"200", "400", "401", "403", "404", "409", "503"}) {
            assertTrue(operation.path("responses").has(status), status);
        }
        var schema = json.at("/components/schemas/ManagedRefundReservationCommand/properties");
        assertTrue(schema.has("activeVoucherIds"));
        assertEquals(50, schema.path("voucherIds").path("maxItems").asInt());
        assertFalse(json.path("paths").has("/v1/refunds/managed-reservations"));
        assertEquals(200, client.send(HttpRequest.newBuilder(URI.create(
                "http://127.0.0.1:" + port + "/doc.html")).build(),
                HttpResponse.BodyHandlers.discarding()).statusCode());
    }
}
