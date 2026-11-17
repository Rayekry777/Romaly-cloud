package com.roamly.trade.controller;

import com.roamly.trade.config.TradeWebConfiguration;
import com.roamly.trade.controller.internal.InternalConsumerRefundOrderController;
import com.roamly.trade.service.TradeRefundReadService;

import static org.junit.jupiter.api.Assertions.assertEquals;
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

/** 启动真实文档端点验证消费者券到订单解析只暴露最小只读契约。 */
@SpringBootTest(classes = ConsumerRefundOrderOpenApiRuntimeTest.Config.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.config.name=consumer-refund-order-contract-test",
                "spring.cloud.nacos.discovery.enabled=false",
                "springdoc.swagger-ui.enabled=false", "seata.enabled=false"})
class ConsumerRefundOrderOpenApiRuntimeTest {
    @Configuration
    @EnableAutoConfiguration(exclude = org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration.class)
    @Import({InternalConsumerRefundOrderController.class, TradeWebConfiguration.class,
            GlobalExceptionHandler.class})
    static class Config {
        @Bean TradeRefundReadService refundReads() { return mock(TradeRefundReadService.class); }
    }

    @Value("${local.server.port}") int port;

    @Test
    void actualOpenApiPublishesExactReadOnlyResolver() throws Exception {
        var response = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(
                "http://127.0.0.1:" + port + "/v3/api-docs")).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode());
        var json = JsonMapper.builder().build().readTree(response.body());
        var operation = json.at("/paths/~1internal~1v1~1refund-read~1consumers~1{userId}~1vouchers~1{voucherId}~1order/get");
        assertEquals("resolveConsumerRefundOrder", operation.path("operationId").asString());
        assertTrue(operation.path("security").get(0).has("ServiceIdentity"));
        assertTrue(operation.path("responses").has("200"));
        assertTrue(json.at("/components/schemas/ConsumerRefundOrderResolution/properties")
                .has("orderId"));
    }
}
