package com.roamly.gateway.config;

import com.roamly.gateway.security.ExternalBoundaryFilter;

import static org.junit.jupiter.api.Assertions.*;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cloud.gateway.route.RouteLocator;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.json.JsonMapper;

/** Exercises real HTTP forwarding; upstreams intentionally verify transport, not business behavior. */
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
class GatewayRoutingTest {
    static final Map<String,HttpServer> UPSTREAMS=new java.util.HashMap<>();
    static final JsonMapper JSON=JsonMapper.builder().build();
    static final String KEY="a1".repeat(32);
    static final com.roamly.infrastructure.security.GatewayAddressProof PROOF=
        new com.roamly.infrastructure.security.GatewayAddressProof(KEY,java.time.Clock.systemUTC());
    static {
        try {
            for(String owner:Set.of("identity","merchant","platform","content","product","trade","finance","support","discovery","voice")) {
            var upstream=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
            upstream.createContext("/", exchange -> {
                var headers=exchange.getRequestHeaders();
                byte[] body=JSON.writeValueAsBytes(Map.of("owner",owner,"path",exchange.getRequestURI().getPath(),
                        "method",exchange.getRequestMethod(),"authorization",headers.getFirst("Authorization")==null ? "" : headers.getFirst("Authorization"),
                        "internalHeaderPresent",headers.containsKey("X-Roamly-Service-Token")||headers.containsKey("TX_XID"),
                        "requestId",headers.getFirst(ExternalBoundaryFilter.REQUEST_ID),
                        "clientAddress",headers.getFirst(com.roamly.infrastructure.security.GatewayAddressProof.ADDRESS),
                        "validAddressProof",PROOF.verify(headers.getFirst(com.roamly.infrastructure.security.GatewayAddressProof.PROOF),
                            exchange.getRequestMethod(),exchange.getRequestURI().getRawPath(),exchange.getRequestURI().getRawQuery(),
                            headers.getFirst(com.roamly.infrastructure.security.GatewayAddressProof.ADDRESS),
                            headers.getFirst(ExternalBoundaryFilter.REQUEST_ID),headers.getFirst("Authorization"))!=null));
                exchange.getRequestBody().readAllBytes();
                exchange.sendResponseHeaders(200,body.length);
                exchange.getResponseBody().write(body); exchange.close();
            });
            upstream.start();
            UPSTREAMS.put(owner,upstream);
            }
        } catch(Exception error) { throw new ExceptionInInitializerError(error); }
    }
    @DynamicPropertySource static void properties(DynamicPropertyRegistry registry) {
        registry.add("ray.gateway.forwarding-key",()->KEY);
        registry.add("ray.gateway.docs.enabled", () -> "true");
        registry.add("springdoc.api-docs.enabled", () -> "true");
        registry.add("ray.gateway.cors.allowed-origins", () -> "https://allowed.example");
        for(String owner:Set.of("identity","merchant","platform","content","product","trade","finance","support","discovery","voice"))
            registry.add("ray.gateway.services."+owner,()->"http://127.0.0.1:"+UPSTREAMS.get(owner).getAddress().getPort());
    }
    @AfterAll static void stopUpstream() { UPSTREAMS.values().forEach(upstream->upstream.stop(0)); }
    @Value("${local.server.port}") int port;
    @Autowired RouteLocator routes;
    final HttpClient client=HttpClient.newHttpClient();
    HttpResponse<String> request(String method,String path) throws Exception {
        return client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path))
            .header("Authorization","Bearer opaque-session")
            .header("X-Roamly-Service-Token","forged-service-token").header("TX_XID","forged-xid")
            .header("X-Forwarded-For","203.0.113.99").header("Forwarded","for=203.0.113.99")
            .header(com.roamly.infrastructure.security.GatewayAddressProof.ADDRESS,"203.0.113.99")
            .header(com.roamly.infrastructure.security.GatewayAddressProof.PROOF,"forged-proof")
            .method(method,HttpRequest.BodyPublishers.noBody()).build(),HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }
    @Test void everyMonolithOperationIsForwardedWithoutPathOrMethodDrift() throws Exception {
        var operations=JSON.readTree(Files.readString(Path.of("../docs/baseline/operations.json")));
        assertEquals(214,operations.size());
        var retired=JSON.readTree(Files.readString(Path.of("../docs/baseline/retired-consumer-operations.json")));
        var removed=new java.util.HashSet<String>();
        for(var row:retired) removed.add(row.path("method").asString()+" "+row.path("path").asString());
        assertEquals(8,removed.size());
        for(var operation:operations) {
            if (removed.remove(operation.path("method").asString()+" "+operation.path("path").asString())) continue;
            String path=operation.path("path").asString().replaceAll("\\{[^}]+}","123");
            String method=operation.path("method").asString();
            var response=request(method,"/api"+path);
            assertEquals(200,response.statusCode(),method+" "+path);
            var payload=JSON.readTree(response.body());
            assertEquals(operation.path("owner").asString(),payload.path("owner").asString(),method+" "+path);
            assertEquals(path,payload.path("path").asString());
            assertEquals(method,payload.path("method").asString());
            assertFalse(payload.path("internalHeaderPresent").asBoolean());
            assertEquals("Bearer opaque-session",payload.path("authorization").asString());
            assertFalse(payload.path("requestId").asString().isBlank());
            assertEquals("127.0.0.1",payload.path("clientAddress").asString());
            assertTrue(payload.path("validAddressProof").asBoolean(),method+" "+path);
        }
        assertEquals(0,removed.size());
        var additions=JSON.readTree(Files.readString(Path.of("../docs/baseline/storage-wechat-operations.json")));
        assertEquals(17,additions.size());
        for (var row:additions) {
            var response=request(row.path("method").asString(),"/api"+row.path("path").asString());
            assertEquals(200,response.statusCode());
            assertEquals(row.path("owner").asString(),JSON.readTree(response.body()).path("owner").asString());
        }
        for (var row:retired) {
            var response=request(row.path("method").asString(),"/api"+row.path("path").asString());
            assertEquals(404,response.statusCode());
        }
    }
    @Test void internalPathsAndNonContractOperationsNeverReachAnUpstream() throws Exception {
        for(String path:new String[]{"/internal/v1/users","/api/internal/v1/users","/api/%69nternal/v1/users",
                "/api/v1/cities/extra","/api/v1/cities;path=internal","/api/v1/cities/","/api//v1/cities"})
            assertEquals(404,request("GET",path).statusCode(),path);
        assertEquals(404,request("PATCH","/api/v1/cities").statusCode());
        assertEquals(200,request("GET","/v1/cities").statusCode());
    }

    @Test void domainExportAliasesUseExactOwnersBeforeGenericExportRoute() throws Exception {
        for (String resource : new String[]{"refunds", "ledger", "ledger-entries",
                "ledger_entries", "settlements", "settlement"}) {
            var response = request("POST", "/api/v1/admin/" + resource + "/export");
            assertEquals(200, response.statusCode(), resource);
            assertEquals("finance", JSON.readTree(response.body()).path("owner").asString(),
                    resource);
        }
        for (String resource : new String[]{"merchant-applications",
                "merchant_applications", "applications"}) {
            var response = request("POST", "/api/v1/admin/" + resource + "/export");
            assertEquals(200, response.statusCode(), resource);
            assertEquals("merchant", JSON.readTree(response.body()).path("owner").asString(),
                    resource);
        }
        for (String resource : new String[]{"vouchers", "voucher-products",
                "voucher_products"}) {
            var response = request("POST", "/api/v1/admin/" + resource + "/export");
            assertEquals(200, response.statusCode(), resource);
            assertEquals("product", JSON.readTree(response.body()).path("owner").asString(),
                    resource);
        }
        for (String resource : new String[]{"orders", "redemptions"}) {
            var response = request("POST", "/api/v1/admin/" + resource + "/export");
            assertEquals(200, response.statusCode(), resource);
            assertEquals("trade", JSON.readTree(response.body()).path("owner").asString(),
                    resource);
        }
        var generic = request("POST", "/api/v1/admin/support-tickets/export");
        assertEquals(200, generic.statusCode());
        assertEquals("platform", JSON.readTree(generic.body()).path("owner").asString());
    }

    @Test void publicConsumerMediaUsesOnlyTheReviewedStaticShape() throws Exception {
        String path = "/media/user/review/8/2026/10/123e4567-e89b-12d3-a456-426614174000.png";
        var response = request("GET", path);
        assertEquals(200, response.statusCode());
        var payload = JSON.readTree(response.body());
        assertEquals("platform", payload.path("owner").asString());
        assertEquals(path, payload.path("path").asString());
        assertTrue(payload.path("validAddressProof").asBoolean());
        assertEquals(404, request("GET", "/api" + path).statusCode());
        assertEquals(404, request("GET", path + "/extra").statusCode());
        assertEquals(404, request("POST", path).statusCode());
    }

    @Test void forwardsTheFirstAssistantCardBeforeUpstreamFinishes() throws Exception {
        String path = "/v1/voice/sessions/test-session/turns/test-stream/events";
        var release = new CountDownLatch(1);
        var upstream = UPSTREAMS.get("voice");
        var context = upstream.createContext(path, exchange -> {
            try (exchange) {
                exchange.getResponseHeaders().set("Content-Type", "application/x-ndjson;charset=UTF-8");
                exchange.sendResponseHeaders(200, 0);
                var out = exchange.getResponseBody();
                out.write("{\"type\":\"card\"}\n".getBytes(StandardCharsets.UTF_8));
                out.flush();
                if (!release.await(12, TimeUnit.SECONDS)) return;
                out.write("{\"type\":\"done\"}\n".getBytes(StandardCharsets.UTF_8));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
        try {
            var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api" + path + "?afterSeq=0"))
                    .header("Accept", "application/x-ndjson").GET().build();
            var response = client.sendAsync(request, HttpResponse.BodyHandlers.ofLines()).get(6, TimeUnit.SECONDS);
            assertEquals(200, response.statusCode());
            try (var lines = response.body()) {
                var iterator = lines.iterator();
                assertEquals("{\"type\":\"card\"}", CompletableFuture.supplyAsync(iterator::next).get(3, TimeUnit.SECONDS));
                release.countDown();
                assertEquals("{\"type\":\"done\"}", CompletableFuture.supplyAsync(iterator::next).get(3, TimeUnit.SECONDS));
            }
        } finally {
            release.countDown();
            upstream.removeContext(context);
        }
    }

    @Test void voiceRoutesUseReviewedOwnersAndUpgradeOnly() throws Exception {
        var route=routes.getRoutes().filter(candidate -> candidate.getId().equals("voice-websocket")).blockFirst();
        assertNotNull(route);
        assertTrue(matches(route,"GET","/api/v1/voice/ws",true));
        assertTrue(matches(route,"GET","/v1/voice/ws",true));
        assertFalse(matches(route,"GET","/v1/voice/ws",false));
        assertFalse(matches(route,"POST","/v1/voice/ws",true));
        var ops=JSON.readTree(Files.readString(Path.of("../docs/baseline/voice-operations.json")));
        assertEquals(26,ops.size());
        for (var op:ops) {
            String path=op.path("path").asString().replaceAll("\\{[^}]+}","123");
            var response=request(op.path("method").asString(),"/api"+path);
            assertEquals(200,response.statusCode());
            assertEquals(op.path("owner").asString(),JSON.readTree(response.body()).path("owner").asString());
        }
    }

    @Test void aiOperationsBelongOnlyToPlatform() throws Exception {
        var ops=JSON.readTree(Files.readString(Path.of("../docs/baseline/ai-admin-operations.json")));
        assertEquals(22,ops.size());
        for (var op:ops) {
            String path=op.path("path").asString().replace("{id}","123").replace("{key}","test-1234");
            var response=request(op.path("method").asString(),"/api"+path);
            assertEquals(200,response.statusCode(),path);
            assertEquals("platform",JSON.readTree(response.body()).path("owner").asString());
        }
        assertEquals(404, request("POST","/api/internal/v1/ai/evaluation").statusCode());
        assertEquals(404, request("POST","/api/internal/v1/ai/sync").statusCode());
    }

    @Test void merchantWebSocketUsesOnlyReviewedUpgradePaths() {
        var route=routes.getRoutes().filter(candidate -> candidate.getId().equals("merchant-websocket"))
            .blockFirst();
        assertNotNull(route);
        assertEquals("ws", route.getUri().getScheme());
        assertTrue(matches(route, "GET", "/v1/merchant/ws", true));
        assertTrue(matches(route, "GET", "/api/v1/merchant/ws", true));
        assertFalse(matches(route, "GET", "/v1/merchant/ws", false));
        assertFalse(matches(route, "POST", "/v1/merchant/ws", true));
        assertFalse(matches(route, "GET", "/v1/merchant/ws/extra", true));
        assertEquals("lb:ws://roamly-platform", ExactRoutes.websocketUri("lb://roamly-platform"));
        assertEquals("wss://platform.example", ExactRoutes.websocketUri("https://platform.example"));
    }

    @Test void corsUsesOnlyTheConfiguredOriginAllowlist() throws Exception {
        var allowed = client.send(HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + port + "/api/v1/cities"))
                .header("Origin", "https://allowed.example")
                .header("Access-Control-Request-Method", "GET")
                .method("OPTIONS", HttpRequest.BodyPublishers.noBody()).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(200, allowed.statusCode());
        assertEquals("https://allowed.example",
                allowed.headers().firstValue("Access-Control-Allow-Origin").orElseThrow());
        assertTrue(allowed.headers().firstValue("Access-Control-Allow-Credentials").isPresent());

        var denied = client.send(HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + port + "/api/v1/cities"))
                .header("Origin", "https://denied.example")
                .header("Access-Control-Request-Method", "GET")
                .method("OPTIONS", HttpRequest.BodyPublishers.noBody()).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(403, denied.statusCode());
        assertTrue(denied.headers().firstValue("Access-Control-Allow-Origin").isEmpty());
    }

    @Test void developmentDocumentationUsesNineFixedServiceGroups() throws Exception {
        var config = request("GET", "/v3/api-docs/swagger-config");
        assertEquals(200, config.statusCode());
        var urls = JSON.readTree(config.body()).path("urls");
        assertEquals(10, urls.size());
        assertTrue(java.util.stream.StreamSupport.stream(urls.spliterator(), false)
                .anyMatch(item -> item.path("url").asString().equals("/v3/api-docs/discovery")));

        var identity = request("GET", "/v3/api-docs/identity");
        assertEquals(200, identity.statusCode());
        assertEquals("identity", JSON.readTree(identity.body()).path("owner").asString());
        assertEquals("/v3/api-docs", JSON.readTree(identity.body()).path("path").asString());
        assertEquals(404, request("GET", "/v3/api-docs/unknown").statusCode());
        assertEquals(200, request("GET", "/v3/api-docs").statusCode());
        assertEquals(200, request("GET", "/doc.html").statusCode());
    }

    boolean matches(org.springframework.cloud.gateway.route.Route route, String method,
            String path, boolean upgrade) {
        var builder=MockServerHttpRequest.method(org.springframework.http.HttpMethod.valueOf(method), path);
        if (upgrade) builder.header("Upgrade", "websocket");
        return Boolean.TRUE.equals(reactor.core.publisher.Mono.from(route.getPredicate().apply(
            MockServerWebExchange.from(builder.build()))).block());
    }
}
