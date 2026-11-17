package com.roamly.trade.controller;

import com.roamly.trade.config.MerchantOrderWebConfiguration;
import com.roamly.trade.config.TradeWebConfiguration;
import com.roamly.trade.security.TradeAdminAuthorityService;
import com.roamly.trade.security.TradeAuthorityGateway;
import com.roamly.trade.service.RedemptionNoteService;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.roamly.trade.exception.BusinessException;
import com.roamly.trade.exception.GlobalExceptionHandler;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import tools.jackson.databind.json.JsonMapper;

/** 启动真实文档HTTP端点验证新增PUT及DTO，远程数据库验收另行执行。 */
@SpringBootTest(classes = RedemptionNoteOpenApiRuntimeTest.Config.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.config.name=redemption-note-test", "spring.cloud.nacos.discovery.enabled=false",
                "springdoc.swagger-ui.enabled=false", "seata.enabled=false"})
class RedemptionNoteOpenApiRuntimeTest {
    @Configuration
    @EnableAutoConfiguration(exclude = org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration.class)
    @Import({MerchantRedemptionNoteController.class, TradeWebConfiguration.class,
            MerchantOrderWebConfiguration.class, GlobalExceptionHandler.class})
    static class Config {
        @Bean RedemptionNoteService notes() { return mock(RedemptionNoteService.class); }
        @Bean TradeAuthorityGateway merchants() { return mock(TradeAuthorityGateway.class); }
        @Bean TradeAdminAuthorityService admins() { return mock(TradeAdminAuthorityService.class); }
    }

    @Value("${local.server.port}") int port;
    @Autowired TradeAuthorityGateway authorities;
    @Autowired RedemptionNoteService notes;
    private final HttpClient http = HttpClient.newHttpClient();

    @BeforeEach void resetMocks() { reset(authorities, notes); }

    @Test void actualOpenApiRetainsOperationSecurityLengthAndThirtyOneFieldResponse() throws Exception {
        var response = call("GET", "/v3/api-docs", null);
        assertEquals(200, response.statusCode());
        var json = JsonMapper.builder().build().readTree(response.body());
        var operation = json.at("/paths/~1v1~1merchant~1redemptions~1{id}~1note/put");
        assertEquals("updateMerchantRedemptionNote", operation.path("operationId").asString());
        assertTrue(operation.path("security").get(0).has("BearerAuth"));
        for (String status : new String[]{"200", "400", "401", "403", "404", "409", "500", "503"}) {
            assertTrue(operation.path("responses").has(status), status);
        }
        assertEquals(500, json.at("/components/schemas/RedemptionNoteUpdateDTO/properties/note/maxLength").asInt());
        assertEquals(31, json.at("/components/schemas/VoucherRedemptionVO/properties").size());
        assertEquals(200, call("GET", "/doc.html", null).statusCode());
        assertEquals(404, call("GET", "/swagger-ui.html", null).statusCode());
        assertEquals(404, call("GET", "/swagger-ui/index.html", null).statusCode());
    }

    @Test void actualPutGuardPrecedesMalformedIdAndJsonAndBodyValidationRunsWhenAuthorized() throws Exception {
        doThrow(new BusinessException(401, "UNAUTHORIZED", "session required"))
                .when(authorities).requireMerchantRedemptionReader();
        var denied = call("PUT", "/v1/merchant/redemptions/abc/note", "{");
        assertEquals(401, denied.statusCode());
        assertEquals("UNAUTHORIZED", JsonMapper.builder().build().readTree(denied.body()).path("code").asString());
        verifyNoInteractions(notes);
        reset(authorities);
        var invalid = call("PUT", "/v1/merchant/redemptions/9/note", "{\"note\":\"" + "x".repeat(501) + "\"}");
        assertEquals(400, invalid.statusCode()); verifyNoInteractions(notes);
        assertEquals(200, call("PUT", "/v1/merchant/redemptions/9/note", "{}").statusCode());
    }

    private HttpResponse<String> call(String method, String path, String body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/json")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }
}
