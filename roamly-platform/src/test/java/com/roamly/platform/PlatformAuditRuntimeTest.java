package com.roamly.platform;

import static org.junit.jupiter.api.Assertions.*;
import com.roamly.infrastructure.security.ServiceRequestProof;
import com.sun.net.httpserver.HttpServer;
import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.time.Clock;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.*;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 本服务真实HTTP/MySQL与签名Feign测试；identity存根仅注入授权结果，VM另验收真实链路。 */
@EnabledIfEnvironmentVariable(named="RUN_PLATFORM_INTEGRATION", matches="true")
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
class PlatformAuditRuntimeTest {
    static final JsonMapper JSON = JsonMapper.builder().build();
    static final KeyPair KEYS = keys();
    static final AtomicInteger CALLS = new AtomicInteger();
    static final ExecutorService EXECUTOR = Executors.newCachedThreadPool();
    static final HttpServer IDENTITY = identity();
    @Value("${local.server.port}") int port;
    @Autowired JdbcTemplate jdbc;
    final HttpClient http = HttpClient.newHttpClient();
    static KeyPair keys() { try { return KeyPairGenerator.getInstance("Ed25519").generateKeyPair(); }
        catch (Exception e) { throw new IllegalStateException(e); } }
    static HttpServer identity() {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
            server.setExecutor(EXECUTOR);
            server.createContext("/internal/v1/admins/session", exchange -> {
                CALLS.incrementAndGet();
                try {
                    var h = exchange.getRequestHeaders();
                    String token = h.getFirst("Authorization");
                    var signed = new ServiceRequestProof.Request("roamly-identity",h.getFirst(ServiceRequestProof.CALLER),
                        "GET",exchange.getRequestURI().getRawPath(),exchange.getRequestURI().getRawQuery(),
                        h.getFirst(ServiceRequestProof.REQUEST_ID),h.getFirst("traceparent"),token,null,null,null);
                    int status=200;
                    String body="{\"id\":\"9007199254740993\",\"role\":\"PLATFORM_ADMIN\",\"permissions\":[\"DASHBOARD_READ\",\"AUDIT_READ\"]}";
                    if(ServiceRequestProof.verify(h.getFirst(ServiceRequestProof.TOKEN),KEYS.getPublic(),signed,Clock.systemUTC())==null
                            || !"permission=DASHBOARD_READ".equals(exchange.getRequestURI().getRawQuery())) {
                        status=401; body="{\"code\":\"INVALID_SERVICE_IDENTITY\"}";
                    } else if ("Bearer finance".equals(token)) {
                        body="{\"id\":\"9007199254740993\",\"role\":\"FINANCE\",\"permissions\":[\"DASHBOARD_READ\"]}";
                    } else if ("Bearer forced".equals(token)) { status=403; body="{\"code\":\"PASSWORD_CHANGE_REQUIRED\"}";
                    } else if ("Bearer disabled".equals(token)) { status=401; body="{\"code\":\"UNAUTHORIZED\"}";
                    } else if ("Bearer unavailable".equals(token)) { status=503; body="{\"code\":\"INTERNAL_ERROR\"}";
                    } else if ("Bearer bad-service".equals(token)) { status=403; body="{\"code\":\"SERVICE_SCOPE_DENIED\"}";
                    } else if ("Bearer timeout".equals(token)) {
                        try { Thread.sleep(600); } catch(InterruptedException e) { Thread.currentThread().interrupt(); }
                    }
                    byte[] bytes=body.getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type","application/json");
                    exchange.sendResponseHeaders(status,bytes.length);exchange.getResponseBody().write(bytes);
                } finally { exchange.close(); }
            });server.start();return server;
        } catch(Exception e) { throw new IllegalStateException(e); }
    }
    @DynamicPropertySource static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.cloud.openfeign.client.config.identityClient.url",()->"http://127.0.0.1:"+IDENTITY.getAddress().getPort());
        registry.add("spring.cloud.openfeign.client.config.identityClient.readTimeout",()->200);
        registry.add("ray.internal.private-key",()->Base64.getEncoder().encodeToString(KEYS.getPrivate().getEncoded()));
        registry.add("ray.storage.enabled",()->true);
        registry.add("ray.storage.s3.endpoint",()->"http://127.0.0.1:1");
        registry.add("ray.storage.s3.region",()->"us-east-1");
        registry.add("ray.storage.s3.bucket",()->"roamly-business-test");
        registry.add("ray.storage.s3.access-key",()->"test-access-key");
        registry.add("ray.storage.s3.secret-key",()->"test-secret-key");
    }
    @AfterAll static void close() { IDENTITY.stop(0); EXECUTOR.shutdownNow(); }
    @Test void sessionValidationAndAuditPermissionRetainTheirOrdering() throws Exception {
        int calls=CALLS.get();
        code(call("/v1/admin/audit-logs?page=0",null,401),"UNAUTHORIZED");
        assertEquals(calls,CALLS.get());
        code(call("/v1/admin/audit-logs?page=0","forced",403),"PASSWORD_CHANGE_REQUIRED");
        code(call("/v1/admin/audit-logs","finance",403),"ADMIN_FORBIDDEN");
        var invalid=call("/v1/admin/audit-logs?page=0","finance",400);
        code(invalid,"VALIDATION_FAILED");
        assertEquals("最小不能小于1",invalid.path("fieldErrors").get(0).path("message").asString());
        var oversized=call("/v1/admin/audit-logs?size=101","root",400);
        assertEquals("最大不能超过100",oversized.path("fieldErrors").get(0).path("message").asString());
        code(call("/v1/admin/audit-logs","disabled",401),"UNAUTHORIZED");
        code(call("/v1/admin/audit-logs?page=abc","root",400),"INVALID_PARAMETER");
    }
    @Test void dependencyFailuresNeverRetryOrAuthorize() throws Exception {
        for(String token:List.of("unavailable","timeout","bad-service")) {
            int before=CALLS.get();
            code(call("/v1/admin/audit-logs",token,503),"ADMIN_AUTH_SERVICE_UNAVAILABLE");
            assertEquals(before+1,CALLS.get());
        }
    }
    @Test void realOwnedDatabaseKeepsOrderingNullFieldsAndLongIdentifiers() throws Exception {
        String trace = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO operation_audit_log(actor_type,actor_id,action,object_type,result,trace_id,create_time) "
            + "VALUES('SYSTEM',NULL,'LOCAL_AUDIT_TEST','TEST','SUCCEEDED',?,'2030-12-31 23:59:59')", trace);
        jdbc.update("INSERT INTO operation_audit_log(actor_type,actor_id,action,object_type,result,trace_id,create_time) "
            + "VALUES('ADMIN',9007199254740993,'LOCAL_AUDIT_TEST','TEST','FAILED',?,'2030-12-31 23:59:59')", trace);
        // Existing fixtures are retained; locate this run without assuming an empty database.
        long id = jdbc.queryForObject("SELECT MAX(id) FROM operation_audit_log WHERE trace_id=?", Long.class, trace);
        long newer = jdbc.queryForObject("SELECT COUNT(*) FROM operation_audit_log WHERE create_time > '2030-12-31 23:59:59' "
            + "OR (create_time = '2030-12-31 23:59:59' AND id > ?)", Long.class, id);
        var data=call("/v1/admin/audit-logs?size=1&page="+(newer+1),"root",200).path("data");
        var system=call("/v1/admin/audit-logs?size=1&page="+(newer+2),"root",200).path("data");
        assertEquals("9007199254740993",data.path("items").get(0).path("actorId").asString());
        assertFalse(system.path("items").get(0).has("actorId"));
        assertFalse(data.path("items").get(0).has("reason"));
        assertTrue(data.path("items").get(0).path("id").isString());
        assertEquals("2030-12-31T23:59:59",data.path("items").get(0).path("createTime").asString());
        assertEquals(jdbc.queryForObject("SELECT COUNT(*) FROM operation_audit_log",Long.class),data.path("total").asLong());
        var empty=call("/v1/admin/audit-logs?page=2147483647&size=100","root",200).path("data");
        assertEquals(0,empty.path("items").size());assertEquals(2147483647,empty.path("page").asInt());
        assertEquals("2",jdbc.queryForObject("SELECT version FROM flyway_schema_history WHERE success=1 ORDER BY installed_rank DESC LIMIT 1",String.class));
        assertThrows(org.springframework.dao.DataAccessException.class,()->jdbc.queryForObject("SELECT COUNT(*) FROM roamly_identity.admin_user",Long.class));
    }
    @Test void actualOpenApiAndOnlyKnife4jAreAvailable() throws Exception {
        var doc=call("/v3/api-docs",null,200);
        assertEquals(Set.of("/v1/admin/audit-logs","/internal/v1/audit-logs",
                "/v1/merchant/business-media/images",
                "/v1/merchant/business-media/images/{mediaId}",
                "/v1/merchant/business-media/images/{mediaId}/content"),doc.path("paths").propertyNames());
        var op=doc.path("paths").path("/v1/admin/audit-logs").path("get");
        assertEquals("AdminAuditController_list",op.path("operationId").asString());
        assertEquals(JSON.readTree("[{\"BearerAuth\":[]}]"),op.path("security"));
        for(String status:List.of("400","401","403","500","503"))
            assertEquals("#/components/schemas/ErrorResult",op.path("responses").path(status).at("/content/application~1json/schema/$ref").asString());
        var append=doc.path("paths").path("/internal/v1/audit-logs").path("post");
        assertEquals("InternalAuditController_append",append.path("operationId").asString());
        assertEquals(JSON.readTree("[{\"ServiceIdentity\":[]}]"),append.path("security"));
        for(String status:List.of("400","401","403","409","413","415","500","503"))
            assertEquals("#/components/schemas/ErrorResult",append.path("responses").path(status).at("/content/application~1json/schema/$ref").asString());
        var upload=doc.at("/paths/~1v1~1merchant~1business-media~1images/post");
        assertEquals("BusinessMediaController_upload",upload.path("operationId").asString());
        assertEquals(JSON.readTree("[{\"BearerAuth\":[]}]"),upload.path("security"));
        assertEquals(Set.of("201","400","401","403","404","409","413","500","503"),upload.path("responses").propertyNames());
        var deletion=doc.at("/paths/~1v1~1merchant~1business-media~1images~1{mediaId}/delete");
        assertEquals(Set.of("204","400","401","403","404","409","500"),deletion.path("responses").propertyNames());
        var content=doc.at("/paths/~1v1~1merchant~1business-media~1images~1{mediaId}~1content/get");
        assertEquals(Set.of("200","400","401","403","404","409","500","503"),content.path("responses").propertyNames());
        assertEquals("string",doc.at("/components/schemas/BusinessMediaVO/properties/id/type").asString());
        assertEquals("string",doc.at("/components/schemas/AuditReceipt/properties/auditId/type").asString());
        refs(doc,doc);
        assertEquals("string",doc.at("/components/schemas/AdminAuditLogVO/properties/id/type").asString());
        call("/doc.html",null,200);call("/v3/api-docs/swagger-config",null,200);
        call("/swagger-ui.html",null,404);call("/swagger-ui/index.html",null,404);call("/internal/v1/audits",null,404);
        Files.writeString(Path.of("../docs/openapi/platform.json"),JSON.writerWithDefaultPrettyPrinter().writeValueAsString(doc)+"\n");
    }
    private void refs(JsonNode root,JsonNode node) {
        if(node.isObject()) {
            if(node.has("$ref")) assertFalse(root.at(node.path("$ref").asString().substring(1)).isMissingNode());
            node.properties().forEach(e->refs(root,e.getValue()));
        } else if(node.isArray()) node.forEach(child->refs(root,child));
    }
    private JsonNode call(String path,String token,int expected) throws Exception {
        var req=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path));
        if(token!=null) req.header("Authorization","Bearer "+token);
        var response=http.send(req.build(),HttpResponse.BodyHandlers.ofString());
        assertEquals(expected,response.statusCode(),path);
        return response.body().startsWith("{")?JSON.readTree(response.body()):JSON.nullNode();
    }
    private void code(JsonNode value,String code) { assertEquals(code,value.path("code").asString()); }
}

