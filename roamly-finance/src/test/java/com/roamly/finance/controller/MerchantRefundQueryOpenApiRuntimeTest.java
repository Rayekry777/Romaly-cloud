package com.roamly.finance.controller;

import com.roamly.finance.config.FinanceWebConfiguration;
import com.roamly.finance.exception.FinanceExceptionHandler;
import com.roamly.finance.exception.MerchantRefundQueryExceptionHandler;
import com.roamly.finance.service.MerchantRefundQueryService;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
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
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 在随机端口固定商户售后四项公开查询的OpenAPI和参数错误契约。 */
@SpringBootTest(classes = MerchantRefundQueryOpenApiRuntimeTest.Config.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.config.name=merchant-refund-query-contract-test",
            "spring.cloud.nacos.discovery.enabled=false", "sa-token.is-print=false",
            "seata.enabled=false"})
class MerchantRefundQueryOpenApiRuntimeTest {
    @Configuration
    @EnableAutoConfiguration(exclude =
            org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration.class)
    @Import({MerchantRefundQueryController.class, MerchantRefundQueryExceptionHandler.class,
        FinanceExceptionHandler.class, FinanceWebConfiguration.class})
    static class Config {
        @Bean MerchantRefundQueryService merchantRefundQueryService() {
            return mock(MerchantRefundQueryService.class);
        }
    }

    @Value("${local.server.port}") int port;
    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void actualOpenApiHasStableOperationsSecurityAndFailureResponses() throws Exception {
        HttpResponse<String> response = get("/v3/api-docs");
        assertEquals(200, response.statusCode());
        JsonNode document = json.readTree(response.body());
        assertOperation(document, "/paths/~1v1~1merchant~1after-sales/get",
                "MerchantRefundController_list", false);
        assertOperation(document, "/paths/~1v1~1merchant~1after-sales~1candidate/get",
                "MerchantRefundController_candidate", true);
        assertOperation(document, "/paths/~1v1~1merchant~1after-sales~1{id}/get",
                "MerchantRefundController_get", true);
        assertOperation(document, "/paths/~1v1~1merchant~1after-sales~1{id}~1timeline/get",
                "MerchantRefundController_timeline", true);
        assertEquals(200, get("/doc.html").statusCode());
    }

    @Test
    void malformedOrMissingQueryParametersUseMonolithErrorCode() throws Exception {
        for (String path : List.of("/v1/merchant/after-sales/candidate",
                "/v1/merchant/after-sales?stage=bad",
                "/v1/merchant/after-sales?page=abc")) {
            HttpResponse<String> response = get(path);
            assertEquals(400, response.statusCode(), path);
            assertEquals("INVALID_PARAMETER", json.readTree(response.body())
                    .path("code").asString(), path);
        }
        HttpResponse<String> blank = get("/v1/merchant/after-sales/candidate?keyword=");
        assertEquals(400, blank.statusCode());
        assertEquals("VALIDATION_FAILED", json.readTree(blank.body()).path("code").asString());
    }

    private void assertOperation(JsonNode document, String pointer,
            String operationId, boolean hasNotFound) {
        JsonNode operation = document.at(pointer);
        assertEquals(operationId, operation.path("operationId").asString());
        assertTrue(operation.path("security").get(0).has("BearerAuth"));
        assertTrue(operation.path("responses").has("200"));
        assertTrue(operation.path("responses").has("503"));
        assertEquals(hasNotFound, operation.path("responses").has("404"));
    }

    private HttpResponse<String> get(String path) throws Exception {
        return HttpClient.newHttpClient().send(HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + port + path)).GET().build(),
                HttpResponse.BodyHandlers.ofString());
    }
}
