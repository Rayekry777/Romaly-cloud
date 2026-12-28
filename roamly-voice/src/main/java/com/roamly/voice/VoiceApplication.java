package com.roamly.voice;

import com.roamly.clients.identity.ConsumerIdentityClient;
import com.roamly.clients.trade.VoiceProposalClient;
import com.roamly.voice.client.Catalog;

import io.swagger.v3.oas.annotations.OpenAPIDefinition;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.info.Info;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import io.swagger.v3.oas.annotations.servers.Server;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.openfeign.EnableFeignClients;

/** 消费者助手。仅依赖 Redis、已授权的领域接口和模型服务。 */
@OpenAPIDefinition(
        info = @Info(title = "Roamly voice API", version = "1.0.0"),
        servers = @Server(url = "/api"))
@SecurityScheme(
        name = "BearerAuth",
        type = SecuritySchemeType.HTTP,
        scheme = "bearer",
        bearerFormat = "opaque")
@org.springframework.scheduling.annotation.EnableScheduling
@SpringBootApplication
@EnableFeignClients(
        clients = {
            ConsumerIdentityClient.class,
            com.roamly.voice.client.AiSyncClient.class,
            com.roamly.voice.client.AgentMemoryClient.Endpoint.class,
            com.roamly.voice.client.ConversationClient.class,
            VoiceProposalClient.class,
            Catalog.Search.class,
            Catalog.Products.class,
            Catalog.Reviews.class,
            Catalog.Posts.class
        })
public class VoiceApplication {
    public static void main(String[] args) {
        SpringApplication.run(VoiceApplication.class, args);
    }
}
