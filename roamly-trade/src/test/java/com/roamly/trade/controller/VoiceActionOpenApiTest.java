package com.roamly.trade.controller;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;

import com.roamly.trade.config.TradeWebConfiguration;
import com.roamly.trade.controller.internal.VoiceProposalController;
import com.roamly.trade.service.VoiceTradeService;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.*;

import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.*;

/** 交易文档应区分消费者提交与服务端预览。 */
@SpringBootTest(
        classes = VoiceActionOpenApiTest.Config.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "spring.config.name=voice-action-contract-test",
            "spring.cloud.nacos.discovery.enabled=false",
            "springdoc.swagger-ui.enabled=false",
            "seata.enabled=false"
        })
class VoiceActionOpenApiTest {
    @Configuration
    @EnableAutoConfiguration(
            exclude = org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration.class)
    @Import({
        VoiceProposalController.class,
        VoiceActionController.class,
        TradeWebConfiguration.class
    })
    static class Config {
        @Bean
        VoiceTradeService service() {
            return mock(VoiceTradeService.class);
        }
    }

    @Value("${local.server.port}")
    int port;

    @Test
    void clickUsesConsumerIdentityAndInternalPreviewRequiresServiceIdentity() throws Exception {
        var response =
                HttpClient.newHttpClient()
                        .send(
                                HttpRequest.newBuilder(
                                                URI.create(
                                                        "http://127.0.0.1:"
                                                                + port
                                                                + "/v3/api-docs"))
                                        .build(),
                                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, response.statusCode());
        var paths = JsonMapper.builder().build().readTree(response.body()).path("paths");
        String root = "/v1/voice/actions/{actionId}";
        var click = paths.path(root + "/confirm").path("post");
        assertEquals("confirmVoiceAction", click.path("operationId").asString());
        assertTrue(click.path("security").get(0).has("BearerAuth"));
        assertEquals("getVoiceAction", paths.path(root).path("get").path("operationId").asString());
        assertTrue(
                paths.path("/internal/v1/voice/proposals")
                        .path("post")
                        .path("security")
                        .get(0)
                        .has("ServiceIdentity"));
    }
}
