package com.roamly.identity.controller;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.roamly.identity.config.IdentityWebConfiguration;
import com.roamly.identity.dto.AgentMemory.Signal;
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
        classes = AgentMemoryContractTest.Config.class,
        properties = {
            "spring.config.name=agent-memory-contract",
            "spring.cloud.nacos.discovery.enabled=false",
            "springdoc.swagger-ui.enabled=false",
            "sa-token.is-print=false"
        })
class AgentMemoryContractTest {
    @Configuration
    @EnableAutoConfiguration(
            exclude = org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration.class)
    @Import({AgentMemoryController.class, IdentityWebConfiguration.class})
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
        AgentMemoryService memory() {
            return mock(AgentMemoryService.class);
        }
    }

    @Autowired WebApplicationContext context;

    @Test
    void publicMemoryContractIsStableAndRequiresBearer() throws Exception {
        var mvc = MockMvcBuilders.webAppContextSetup(context).build();
        var response = mvc.perform(get("/v3/api-docs")).andReturn().getResponse();
        assertEquals(200, response.getStatus());
        var doc = JsonMapper.builder().build().readTree(response.getContentAsByteArray());
        var operations = doc.path("paths");
        assertEquals(6, operations.size());
        var op = operations.path("/v1/voice/memories").path("get");
        assertEquals("listAgentMemories", op.path("operationId").asString());
        assertTrue(op.path("security").get(0).has("BearerAuth"));
        assertTrue(
                operations
                        .path("/v1/voice/memories/{id}")
                        .path("delete")
                        .path("responses")
                        .has("409"));
        assertEquals(
                "recordAgentSignal",
                operations.path("/v1/voice/signals").path("post").path("operationId").asString());
    }

    @Test
    void rawScoringFieldsCannotBeSubmitted() {
        var mapper = JsonMapper.builder().build();
        String request =
                "{\"eventId\":\"e\",\"targetType\":\"SHOP\",\"targetId\":\"7\",\"userId\":9}";
        assertThrows(RuntimeException.class, () -> mapper.readValue(request, Signal.class));
    }
}
