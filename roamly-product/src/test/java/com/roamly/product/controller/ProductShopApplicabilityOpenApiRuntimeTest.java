package com.roamly.product.controller;

import com.roamly.product.config.ProductWebConfiguration;
import com.roamly.product.controller.internal.InternalProductShopApplicabilityController;
import com.roamly.product.service.ProductShopApplicabilityService;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.roamly.product.exception.GlobalExceptionHandler;
import com.roamly.api.product.ProductShopApplicability;
import java.net.URI;
import java.net.http.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.*;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(classes = ProductShopApplicabilityOpenApiRuntimeTest.Config.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.config.name=product-applicability-contract-test", "spring.cloud.nacos.discovery.enabled=false",
            "springdoc.swagger-ui.enabled=false", "sa-token.is-print=false", "seata.enabled=false"})
class ProductShopApplicabilityOpenApiRuntimeTest {
    @Configuration @EnableAutoConfiguration(exclude = org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration.class)
    @Import({InternalProductShopApplicabilityController.class, ProductWebConfiguration.class, GlobalExceptionHandler.class})
    static class Config {
        @Bean ProductShopApplicabilityService service() {
            var service = mock(ProductShopApplicabilityService.class);
            when(service.read(31L)).thenReturn(new ProductShopApplicability("31", "9")); return service;
        }
    }
    @Value("${local.server.port}") int port;
    @Test void actualOpenApiDeclaresMinimalSignedReadAndErrors() throws Exception {
        var response = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/v3/api-docs")).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode()); var doc = JsonMapper.builder().build().readTree(response.body());
        var operation = doc.at("/paths/~1internal~1v1~1products~1{productId}~1applicable-shops/get");
        assertEquals("getProductApplicableShops", operation.path("operationId").asString());
        assertTrue(operation.path("security").get(0).has("ServiceIdentity"));
        for (String code : java.util.List.of("200", "400", "401", "403", "503")) assertTrue(operation.path("responses").has(code));
        assertEquals(2, doc.at("/components/schemas/ProductShopApplicability/properties").size());
    }
}
