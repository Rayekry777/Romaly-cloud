package com.roamly.clients.identity;

import static org.junit.jupiter.api.Assertions.*;
import com.roamly.infrastructure.security.ServiceRequestProof;
import com.sun.net.httpserver.HttpServer;
import feign.FeignException;
import java.net.InetSocketAddress;
import java.security.*;
import java.time.Clock;
import java.util.Base64;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.context.annotation.Configuration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** 真实HTTP验证Feign签名、DTO、明确失败及不隐式重试；不模拟业务成功迁移。 */
@SpringBootTest(classes=IdentityClientRuntimeTest.Config.class,webEnvironment=SpringBootTest.WebEnvironment.NONE)
class IdentityClientRuntimeTest {
    @Configuration @EnableAutoConfiguration @EnableFeignClients(clients=IdentityClient.class) static class Config {}
    static final String TRACE="00-12345678901234567890123456789012-1234567890123456-01";
    static final KeyPair PAIR=pair();
    static final AtomicInteger UNAVAILABLE=new AtomicInteger(),TIMEOUT=new AtomicInteger();
    static final AtomicInteger ADMIN_UNAVAILABLE=new AtomicInteger();
    static final ExecutorService EXECUTOR=Executors.newCachedThreadPool();
    static final HttpServer SERVER=server();
    @Autowired IdentityClient client;
    static KeyPair pair() { try { return KeyPairGenerator.getInstance("Ed25519").generateKeyPair(); } catch(Exception e) { throw new IllegalStateException(e); } }
    static HttpServer server() {
        try {
            var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);server.setExecutor(EXECUTOR);
            server.createContext("/",exchange->{
                try {
                    var h=exchange.getRequestHeaders();String path=exchange.getRequestURI().getRawPath();
                    String nonce=ServiceRequestProof.verify(h.getFirst(ServiceRequestProof.TOKEN),PAIR.getPublic(),
                        new ServiceRequestProof.Request("roamly-identity",h.getFirst(ServiceRequestProof.CALLER),"GET",path,exchange.getRequestURI().getRawQuery(),
                            h.getFirst(ServiceRequestProof.REQUEST_ID),h.getFirst("traceparent"),h.getFirst("Authorization"),null,null,null),Clock.systemUTC());
                    int status=nonce==null ? 401:200;
                    if(path.endsWith("/503")) { UNAVAILABLE.incrementAndGet();status=503; }
                    if(path.endsWith("/504")) { TIMEOUT.incrementAndGet();try { Thread.sleep(700); } catch(InterruptedException e) { Thread.currentThread().interrupt(); } }
                    byte[] body="{\"id\":\"9007199254740993\",\"nickName\":\"test\",\"icon\":\"\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    if(path.equals("/internal/v1/admins/session")) {
                        body="{\"id\":\"9007199254740993\",\"role\":\"PLATFORM_ADMIN\",\"permissions\":[\"AUDIT_READ\"]}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
                        if("permission=UNAVAILABLE".equals(exchange.getRequestURI().getRawQuery())) {
                            ADMIN_UNAVAILABLE.incrementAndGet();status=503;
                        }
                    }
                    if(path.equals("/internal/v1/admins/9007199254740993/authority"))
                        body="{\"id\":\"9007199254740993\",\"role\":\"PLATFORM_ADMIN\",\"permissions\":[\"DASHBOARD_READ\",\"AUDIT_READ\"]}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    if(path.matches("/internal/v1/admins/[1-9][0-9]*"))
                        body="{\"id\":\"9007199254740993\",\"displayName\":\"审核员\",\"role\":\"MERCHANT_REVIEWER\",\"status\":\"ACTIVE\"}".getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type","application/json");
                    exchange.sendResponseHeaders(status,body.length);exchange.getResponseBody().write(body);
                } finally { exchange.close(); }
            });server.start();return server;
        } catch(Exception e) { throw new IllegalStateException(e); }
    }
    @DynamicPropertySource static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.cloud.openfeign.client.config.identityClient.url",()->"http://127.0.0.1:"+SERVER.getAddress().getPort());
        registry.add("spring.cloud.openfeign.client.config.identityClient.connectTimeout",()->300);
        registry.add("spring.cloud.openfeign.client.config.identityClient.readTimeout",()->300);
        registry.add("ray.internal.caller",()->"roamly-verification");registry.add("ray.internal.key-id",()->"probe");
        registry.add("ray.internal.private-key",()->"invalid-global-key");
        registry.add("ray.internal.identity.caller",()->"roamly-verification");
        registry.add("ray.internal.identity.key-id",()->"probe");
        registry.add("ray.internal.identity.private-key",()->Base64.getEncoder().encodeToString(PAIR.getPrivate().getEncoded()));
    }
    @AfterAll static void stop() { SERVER.stop(0);EXECUTOR.shutdownNow(); }
    @Test void realRequestHasValidServiceSignatureAndStringIdentifier() {
        assertEquals("9007199254740993",client.session("Bearer opaque","request",TRACE).id());
    }
    @Test void administratorQueryIsSignedAndAuthorityIsDecodedWithoutSharedEntities() {
        var result=client.adminSession("Bearer opaque-admin","AUDIT_READ","request",TRACE);
        assertEquals("9007199254740993",result.id());
        assertEquals("PLATFORM_ADMIN",result.role());
        assertEquals(java.util.List.of("AUDIT_READ"),result.permissions());
        assertThrows(UnsupportedOperationException.class,()->result.permissions().add("ADMIN_USER_MANAGE"));
    }
    @Test void administratorUnavailableNeverReturnsAuthorityOrRetries() {
        assertEquals(503,assertThrows(FeignException.class,
            ()->client.adminSession("Bearer opaque-admin","UNAVAILABLE","request",TRACE)).status());
        assertEquals(1,ADMIN_UNAVAILABLE.get());
    }
    @Test void administratorSummaryIsSignedAndContainsNoLoginFields() {
        var result=client.adminSummary("9007199254740993","request",TRACE);
        assertEquals("9007199254740993",result.id());
        assertEquals("审核员",result.displayName());
        assertEquals("MERCHANT_REVIEWER",result.role());
        assertEquals("ACTIVE",result.status());
    }
    @Test void administratorAuthorityByIdIsSignedAndDecodedWithoutBearer() {
        var result=client.adminAuthority("9007199254740993","request",TRACE);
        assertEquals("9007199254740993",result.id());
        assertEquals("PLATFORM_ADMIN",result.role());
        assertEquals(java.util.List.of("DASHBOARD_READ","AUDIT_READ"),result.permissions());
    }
    @Test void unavailableAndTimeoutDoNotRetryOrReturnIdentity() {
        assertEquals(503,assertThrows(FeignException.class,()->client.summary("503","request",TRACE)).status());
        assertThrows(FeignException.class,()->client.summary("504","request",TRACE));
        assertEquals(1,UNAVAILABLE.get());assertEquals(1,TIMEOUT.get());
    }
}
