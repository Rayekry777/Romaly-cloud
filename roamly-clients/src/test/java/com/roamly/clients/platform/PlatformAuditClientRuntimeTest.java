package com.roamly.clients.platform;

import static org.junit.jupiter.api.Assertions.*;

import com.roamly.api.platform.AuditAppendCommand;
import com.roamly.infrastructure.security.ServiceRequestProof;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.security.*;
import java.time.Clock;
import java.util.Base64;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.context.annotation.Configuration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** 真实HTTP验证审计客户端使用独立签名凭据且不转发外部授权。 */
@SpringBootTest(classes=PlatformAuditClientRuntimeTest.Config.class,webEnvironment=SpringBootTest.WebEnvironment.NONE)
class PlatformAuditClientRuntimeTest {
    @Configuration @EnableAutoConfiguration @EnableFeignClients(clients=PlatformAuditClient.class) static class Config {}
    static final String TRACE="00-12345678901234567890123456789012-1234567890123456-01";
    static final KeyPair KEYS=keys();
    static final ExecutorService EXECUTOR=Executors.newCachedThreadPool();
    static final HttpServer SERVER=server();
    @Autowired PlatformAuditClient client;

    static KeyPair keys() { try { return KeyPairGenerator.getInstance("Ed25519").generateKeyPair(); }
        catch(Exception exception) { throw new IllegalStateException(exception); } }
    static HttpServer server() {
        try {
            var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);server.setExecutor(EXECUTOR);
            server.createContext("/internal/v1/audit-logs",exchange->{
                try {
                    byte[] body=exchange.getRequestBody().readAllBytes();var h=exchange.getRequestHeaders();
                    var request=new ServiceRequestProof.Request("roamly-platform",h.getFirst(ServiceRequestProof.CALLER),
                        exchange.getRequestMethod(),exchange.getRequestURI().getRawPath(),null,
                        h.getFirst(ServiceRequestProof.REQUEST_ID),h.getFirst("traceparent"),null,null,
                        h.getFirst("Idempotency-Key"),body);
                    boolean valid=ServiceRequestProof.verify(h.getFirst(ServiceRequestProof.TOKEN),KEYS.getPublic(),request,Clock.systemUTC())!=null
                        && h.getFirst("Authorization")==null && h.getFirst("TX_XID")==null;
                    byte[] response="{\"auditId\":\"9007199254740993\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type","application/json");
                    exchange.sendResponseHeaders(valid?200:401,response.length);exchange.getResponseBody().write(response);
                } finally { exchange.close(); }
            });server.start();return server;
        } catch(Exception exception) { throw new IllegalStateException(exception); }
    }
    @DynamicPropertySource static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.cloud.openfeign.client.config.platformAuditClient.url",()->"http://127.0.0.1:"+SERVER.getAddress().getPort());
        registry.add("ray.internal.caller",()->"wrong-global-caller");
        registry.add("ray.internal.key-id",()->"wrong-global-key");
        registry.add("ray.internal.private-key",()->"invalid-global-key");
        registry.add("ray.internal.audit.caller",()->"roamly-merchant");
        registry.add("ray.internal.audit.key-id",()->"merchant-audit-v1");
        registry.add("ray.internal.audit.private-key",()->Base64.getEncoder().encodeToString(KEYS.getPrivate().getEncoded()));
    }
    @AfterAll static void stop() { SERVER.stop(0);EXECUTOR.shutdownNow(); }
    @Test void isolatedAuditCredentialsSignTheExactCommand() {
        var command=new AuditAppendCommand("ADMIN","7","MERCHANT_APPLICATION_SENSITIVE_VIEWED",
            "MERCHANT_APPLICATION","9001","SUCCEEDED",null,"trace-id");
        assertEquals("9007199254740993",client.append("merchant-view-9001",command,"request-id",TRACE).auditId());
    }
}
