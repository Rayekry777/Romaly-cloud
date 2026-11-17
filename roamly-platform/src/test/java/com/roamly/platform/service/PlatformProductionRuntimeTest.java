package com.roamly.platform.service;

import static org.junit.jupiter.api.Assertions.*;
import java.net.URI;
import java.net.http.*;
import java.security.KeyPairGenerator;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** 生产配置关闭全部文档入口，不调用identity或开放内部路由。 */
@EnabledIfEnvironmentVariable(named="RUN_PLATFORM_INTEGRATION", matches="true")
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT, properties="spring.profiles.active=prod")
class PlatformProductionRuntimeTest {
    @Value("${local.server.port}") int port;
    @DynamicPropertySource static void key(DynamicPropertyRegistry registry) throws Exception {
        String privateKey=Base64.getEncoder().encodeToString(KeyPairGenerator.getInstance("Ed25519").generateKeyPair().getPrivate().getEncoded());
        registry.add("ray.internal.private-key",()->privateKey);
    }
    @Test void allDocumentationAndUnknownInternalEntriesAreClosed() throws Exception {
        var http=HttpClient.newHttpClient();
        var denied=http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/internal/v1/audit-logs")).POST(HttpRequest.BodyPublishers.ofString("{}")).build(),HttpResponse.BodyHandlers.discarding());
        assertEquals(401,denied.statusCode());
        for(String path:new String[]{"/doc.html","/v3/api-docs","/v3/api-docs/swagger-config","/swagger-ui.html","/internal/v1/audits"}) {
            var response=http.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).build(),HttpResponse.BodyHandlers.discarding());
            assertEquals(404,response.statusCode(),path);
        }
    }
}
