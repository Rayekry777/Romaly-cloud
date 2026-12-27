package com.roamly.identity.controller;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.roamly.identity.config.IdentityWebConfiguration;
import com.roamly.identity.security.CurrentUserProvider;
import com.roamly.identity.service.*;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.*;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import tools.jackson.databind.json.JsonMapper;

/** 使用本地 MockMvc 验证真实文档生成，不启动外部数据库或服务。 */
@SpringBootTest(
        classes = AgentHistoryContractTest.Config.class,
        properties = {
            "spring.config.name=agent-history-contract",
            "spring.cloud.nacos.discovery.enabled=false",
            "springdoc.swagger-ui.enabled=false",
            "sa-token.is-print=false"
        })
class AgentHistoryContractTest {
    @Configuration
    @EnableAutoConfiguration(
            exclude = org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration.class)
    @Import({AgentHistoryController.class, IdentityWebConfiguration.class})
    static class Config {
        @Bean
        CurrentUserProvider user() {
            return mock(CurrentUserProvider.class);
        }

        @Bean
        AdminAuthService admins() {
            return mock(AdminAuthService.class);
        }

        @Bean
        AgentHistoryService history() {
            return mock(AgentHistoryService.class);
        }
    }

    @Autowired WebApplicationContext context;

    @Test
    void cannotSubmitAnOwnerIdInABody() {
        assertThrows(RuntimeException.class, () -> JsonMapper.builder().build().readValue(
                "{\"createRequestId\":\"id\",\"cityCode\":\"610100\",\"userId\":1}",
                com.roamly.api.identity.AgentHistory.Create.class));
    }

    @Test
    void publishedPathsUseReviewedNamesAndBearer() throws Exception {
        var mvc = MockMvcBuilders.webAppContextSetup(context).build();
        var response = mvc.perform(get("/v3/api-docs")).andReturn().getResponse();
        assertEquals(200, response.getStatus());
        var doc = JsonMapper.builder().build().readTree(response.getContentAsByteArray());
        var paths = doc.path("paths");
        assertEquals(3, paths.size());
        var root = "/v1/voice/conversations";
        for (String[] endpoint : new String[][] {
                {root, "post", "createAgentConversation"}, {root, "get", "listAgentConversations"},
                {root+"/{id}", "put", "renameAgentConversation"}, {root+"/{id}", "delete", "deleteAgentConversation"},
                {root+"/{id}/messages", "get", "listAgentConversationMessages"}}) {
            var op = paths.path(endpoint[0]).path(endpoint[1]);
            assertEquals(endpoint[2], op.path("operationId").asString());
            assertTrue(op.path("security").get(0).has("BearerAuth"));
            for (String status : new String[]{"200","400","401","403","404","409","500","503"})
                assertTrue(op.path("responses").has(status), endpoint[2] + " " + status);
        }
        var schemas = doc.path("components").path("schemas");
        assertFalse(schemas.path("AgentHistoryDisplayCard").path("properties").has("actionId"));
        assertTrue(schemas.path("AgentHistoryDisplayCard").path("properties").has("shopId"), schemas.propertyNames().toString());
    }
}
