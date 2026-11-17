package com.roamly.discovery.controller;

import com.roamly.discovery.config.DiscoveryWebConfiguration;
import com.roamly.discovery.exception.DiscoveryExceptionHandler;
import com.roamly.discovery.result.DiscoveryPage;
import com.roamly.discovery.service.ShopDiscoveryService;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Verifies the actual public route, generated OpenAPI and HTTP validation envelope. */
@SpringBootTest(classes = ShopDiscoveryOpenApiRuntimeTest.Config.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.config.name=shop-discovery-contract-test",
                "spring.cloud.nacos.discovery.enabled=false", "springdoc.swagger-ui.enabled=false"})
class ShopDiscoveryOpenApiRuntimeTest {
    @Configuration
    @EnableAutoConfiguration(exclude =
            org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration.class)
    @Import({ShopDiscoveryController.class, DiscoveryExceptionHandler.class,
            DiscoveryWebConfiguration.class})
    static class Config {
        @Bean
        ShopDiscoveryService shopDiscoveryService() {
            ShopDiscoveryService service = mock(ShopDiscoveryService.class);
            when(service.discover(eq("330100"), eq(1L), isNull(), isNull(), eq("RECOMMENDED"),
                    eq(1), eq(10), isNull(), isNull()))
                    .thenReturn(new DiscoveryPage<>(List.of(), 1, 10, 0));
            return service;
        }
    }

    @Value("${local.server.port}")
    int port;
    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void generatedOpenApiKeepsStablePublicContract() throws Exception {
        HttpResponse<String> response = get("/v3/api-docs", false);
        assertEquals(200, response.statusCode());
        JsonNode document = json.readTree(response.body());
        JsonNode operation = document.at("/paths/~1v1~1shops~1discovery/get");
        assertEquals("ShopDiscoveryController_discover", operation.path("operationId").asString());
        assertTrue(operation.path("security").isArray());
        assertEquals(0, operation.path("security").size());
        for (String status : List.of("200", "400", "404", "500", "503")) {
            assertTrue(operation.path("responses").has(status), status);
        }
        JsonNode shop = document.at("/components/schemas/ShopVO/properties");
        assertEquals(14, shop.size());
        assertEquals("string", shop.path("id").path("type").asString());
        assertEquals("string", shop.path("typeId").path("type").asString());
        assertEquals(200, get("/doc.html", false).statusCode());
        assertEquals(404, get("/swagger-ui.html", false).statusCode());
    }

    @Test
    void endpointIsAnonymousAndMalformedInputsUseStableErrors() throws Exception {
        assertEquals(200, get("/v1/shops/discovery?cityCode=330100&categoryId=1", true).statusCode());
        for (String path : List.of(
                "/v1/shops/discovery?categoryId=1",
                "/v1/shops/discovery?cityCode=330100",
                "/v1/shops/discovery?cityCode=330100&categoryId=1&page=abc")) {
            HttpResponse<String> response = get(path, false);
            assertEquals(400, response.statusCode(), path);
        }
        HttpResponse<String> invalidId = get(
                "/v1/shops/discovery?cityCode=330100&categoryId=bad", false);
        assertEquals(400, invalidId.statusCode());
        assertEquals("INVALID_ID", json.readTree(invalidId.body()).path("code").asString());
        HttpResponse<String> longKeyword = get("/v1/shops/discovery?cityCode=330100&categoryId=1&keyword="
                + "a".repeat(101), false);
        assertEquals(400, longKeyword.statusCode());
        assertEquals("VALIDATION_FAILED", json.readTree(longKeyword.body()).path("code").asString());
    }

    private HttpResponse<String> get(String path, boolean bearer) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path));
        if (bearer) {
            request.header("Authorization", "Bearer invalid-public-token");
        }
        return HttpClient.newHttpClient().send(request.GET().build(), HttpResponse.BodyHandlers.ofString());
    }
}
