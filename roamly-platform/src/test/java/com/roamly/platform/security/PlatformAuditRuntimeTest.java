package com.roamly.platform.security;

import com.roamly.platform.service.BusinessMediaService;
import com.roamly.platform.service.ConsumerMediaService;

import com.roamly.platform.exception.BusinessException;
import com.roamly.platform.realtime.AdminSseSessionRegistry;
import com.roamly.platform.result.ErrorResult;
import com.roamly.platform.vo.AdminAuditLogVO;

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
import org.springframework.data.redis.core.StringRedisTemplate;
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
    @Autowired StringRedisTemplate redis;
    @Autowired ConsumerMediaService consumerMedia;
    @Autowired BusinessMediaService businessMedia;
    @Autowired AdminSseSessionRegistry adminSessions;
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
            });
            server.createContext("/internal/v1/admins/", exchange -> {
                try {
                    var h=exchange.getRequestHeaders();
                    String path=exchange.getRequestURI().getRawPath();
                    var signed=new ServiceRequestProof.Request("roamly-identity",h.getFirst(ServiceRequestProof.CALLER),
                        "GET",path,null,h.getFirst(ServiceRequestProof.REQUEST_ID),h.getFirst("traceparent"),
                        null,null,null,null);
                    int status=200;
                    String body="{\"id\":\"9007199254740993\",\"role\":\"PLATFORM_ADMIN\",\"permissions\":[\"DASHBOARD_READ\",\"AUDIT_READ\"]}";
                    if(ServiceRequestProof.verify(h.getFirst(ServiceRequestProof.TOKEN),KEYS.getPublic(),signed,Clock.systemUTC())==null) {
                        status=401;body="{\"code\":\"INVALID_SERVICE_IDENTITY\"}";
                    } else if(path.equals("/internal/v1/admins/8/authority")) {
                        status=401;body="{\"code\":\"UNAUTHORIZED\"}";
                    }
                    byte[] bytes=body.getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type","application/json");
                    exchange.sendResponseHeaders(status,bytes.length);exchange.getResponseBody().write(bytes);
                } finally { exchange.close(); }
            });
            server.start();return server;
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
        registry.add("ray.internal.media-trusted-keys",()->JSON.writeValueAsString(Map.of(
                "merchant-media-v1", Map.of("caller", "roamly-merchant",
                        "publicKey", Base64.getEncoder().encodeToString(KEYS.getPublic().getEncoded()),
                        "scopes", List.of("platform.media.application", "platform.media.merchant-avatar",
                                "platform.media.review")))));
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
        assertEquals("5",jdbc.queryForObject("SELECT version FROM flyway_schema_history WHERE success=1 ORDER BY installed_rank DESC LIMIT 1",String.class));
        assertThrows(org.springframework.dao.DataAccessException.class,()->jdbc.queryForObject("SELECT COUNT(*) FROM roamly_identity.admin_user",Long.class));
    }

    @Test void reviewMediaPrepareRollbackAndCommitAreRecoverable() {
        long owner = 8_100_000_000_000_000_000L + Math.abs(UUID.randomUUID().getLeastSignificantBits() % 100_000);
        long review = 8_200_000_000_000_000_000L + Math.abs(UUID.randomUUID().getLeastSignificantBits() % 100_000);
        long first = insertReviewMedia(owner, "first");
        long second = insertReviewMedia(owner, "second");
        String operation1 = "review-rollback-" + UUID.randomUUID();
        var prepared = consumerMedia.prepare("roamly-merchant", "prepare-" + UUID.randomUUID(),
                new com.roamly.api.platform.ReviewMediaBindingCommand(Long.toString(review), Long.toString(owner),
                        List.of(Long.toString(first)), operation1));
        assertEquals("PREPARED", prepared.state());
        assertEquals(1, jdbc.queryForObject("SELECT status FROM media_asset WHERE id=?", Integer.class, first));

        var rolledBack = consumerMedia.rollback("roamly-merchant", "rollback-" + UUID.randomUUID(),
                new com.roamly.api.platform.ReviewMediaOperationCommand(Long.toString(review), operation1));
        assertEquals("ROLLED_BACK", rolledBack.state());
        assertEquals(0, jdbc.queryForObject("SELECT status FROM media_asset WHERE id=?", Integer.class, first));

        String operation2 = "review-commit-" + UUID.randomUUID();
        var target = List.of(Long.toString(first), Long.toString(second));
        consumerMedia.prepare("roamly-merchant", "prepare-" + UUID.randomUUID(),
                new com.roamly.api.platform.ReviewMediaBindingCommand(Long.toString(review), Long.toString(owner),
                        target, operation2));
        var committed = consumerMedia.commit("roamly-merchant", "commit-" + UUID.randomUUID(),
                new com.roamly.api.platform.ReviewMediaOperationCommand(Long.toString(review), operation2));
        assertEquals("COMMITTED", committed.state());
        assertEquals(target, committed.media().stream().map(com.roamly.api.platform.ReviewMediaSummary::id).toList());
        assertEquals(2L, jdbc.queryForObject(
                "SELECT COUNT(*) FROM media_asset WHERE id IN (?,?) AND status=1 AND bound_type=2 AND bound_id=?",
                Long.class, first, second, review));
        assertEquals("COMMITTED", jdbc.queryForObject(
                "SELECT state FROM media_review_binding_state WHERE review_id=?", String.class, review));
    }

    @Test void postMediaPrepareRollbackReplacementAndCommitAreRecoverable() {
        long owner = 8_500_000_000_000_000_000L + Math.abs(UUID.randomUUID().getLeastSignificantBits() % 100_000);
        long post = 8_600_000_000_000_000_000L + Math.abs(UUID.randomUUID().getLeastSignificantBits() % 100_000);
        long first = insertPostMedia(owner, "first");
        long second = insertPostMedia(owner, "second");
        String rollbackOperation = "post-rollback-" + UUID.randomUUID();
        var prepared = consumerMedia.preparePost("roamly-content", "prepare-" + UUID.randomUUID(),
                new com.roamly.api.platform.PostMediaBindingCommand(Long.toString(post), Long.toString(owner),
                        List.of(Long.toString(first)), rollbackOperation));
        assertEquals("PREPARED", prepared.state());
        assertEquals(1, jdbc.queryForObject("SELECT status FROM media_asset WHERE id=?", Integer.class, first));
        var rolledBack = consumerMedia.rollbackPost("roamly-content", "rollback-" + UUID.randomUUID(),
                new com.roamly.api.platform.PostMediaOperationCommand(Long.toString(post), rollbackOperation));
        assertEquals("ROLLED_BACK", rolledBack.state());
        assertEquals(0, jdbc.queryForObject("SELECT status FROM media_asset WHERE id=?", Integer.class, first));

        String initialOperation = "post-initial-" + UUID.randomUUID();
        consumerMedia.preparePost("roamly-content", "prepare-" + UUID.randomUUID(),
                new com.roamly.api.platform.PostMediaBindingCommand(Long.toString(post), Long.toString(owner),
                        List.of(Long.toString(first)), initialOperation));
        consumerMedia.commitPost("roamly-content", "commit-" + UUID.randomUUID(),
                new com.roamly.api.platform.PostMediaOperationCommand(Long.toString(post), initialOperation));

        String replacementOperation = "post-replace-" + UUID.randomUUID();
        var replacement = consumerMedia.preparePost("roamly-content", "prepare-" + UUID.randomUUID(),
                new com.roamly.api.platform.PostMediaBindingCommand(Long.toString(post), Long.toString(owner),
                        List.of(Long.toString(second)), replacementOperation));
        assertEquals("PREPARED", replacement.state());
        var committed = consumerMedia.commitPost("roamly-content", "commit-" + UUID.randomUUID(),
                new com.roamly.api.platform.PostMediaOperationCommand(Long.toString(post), replacementOperation));
        assertEquals("COMMITTED", committed.state());
        assertEquals(List.of(Long.toString(second)),
                committed.media().stream().map(com.roamly.api.platform.PostMediaSummary::id).toList());
        assertEquals(2, jdbc.queryForObject("SELECT status FROM media_asset WHERE id=?", Integer.class, first));
        assertEquals(1, jdbc.queryForObject("SELECT status FROM media_asset WHERE id=?", Integer.class, second));
        assertEquals("COMMITTED", jdbc.queryForObject(
                "SELECT state FROM media_post_binding_state WHERE post_id=?", String.class, post));
    }

    @Test void voucherMediaPrepareRollbackReplacementAndCommitAreRecoverable() {
        long account = 8_100_000_000_000_000_000L + Math.abs(UUID.randomUUID().getLeastSignificantBits() % 100_000);
        long product = 8_200_000_000_000_000_000L + Math.abs(UUID.randomUUID().getLeastSignificantBits() % 100_000);
        long firstCover = insertMedia(account, "VOUCHER_COVER", 1);
        long firstDetail = insertMedia(account, "VOUCHER_DETAIL", 1);
        long secondCover = insertMedia(account, "VOUCHER_COVER", 1);
        long secondDetail = insertMedia(account, "VOUCHER_DETAIL", 1);
        String rollbackOperation = "voucher-rollback-" + UUID.randomUUID();
        var prepared = businessMedia.prepareVoucher("roamly-product", "prepare-" + UUID.randomUUID(),
                new com.roamly.api.platform.VoucherMediaBindingCommand(Long.toString(product),
                        Long.toString(account), Long.toString(firstCover), List.of(Long.toString(firstDetail)),
                        rollbackOperation));
        assertEquals("PREPARED", prepared.state());
        var rolledBack = businessMedia.rollbackVoucher("roamly-product", "rollback-" + UUID.randomUUID(),
                new com.roamly.api.platform.VoucherMediaOperationCommand(Long.toString(product), rollbackOperation));
        assertEquals("ROLLED_BACK", rolledBack.state());
        assertEquals("TEMPORARY", jdbc.queryForObject(
                "SELECT status FROM business_media_asset WHERE id=?", String.class, firstCover));

        String initial = "voucher-initial-" + UUID.randomUUID();
        businessMedia.prepareVoucher("roamly-product", "prepare-" + UUID.randomUUID(),
                new com.roamly.api.platform.VoucherMediaBindingCommand(Long.toString(product),
                        Long.toString(account), Long.toString(firstCover), List.of(Long.toString(firstDetail)), initial));
        businessMedia.commitVoucher("roamly-product", "commit-" + UUID.randomUUID(),
                new com.roamly.api.platform.VoucherMediaOperationCommand(Long.toString(product), initial));

        String replacement = "voucher-replace-" + UUID.randomUUID();
        businessMedia.prepareVoucher("roamly-product", "prepare-" + UUID.randomUUID(),
                new com.roamly.api.platform.VoucherMediaBindingCommand(Long.toString(product),
                        Long.toString(account), Long.toString(secondCover), List.of(Long.toString(secondDetail)),
                        replacement));
        var committed = businessMedia.commitVoucher("roamly-product", "commit-" + UUID.randomUUID(),
                new com.roamly.api.platform.VoucherMediaOperationCommand(Long.toString(product), replacement));
        assertEquals("COMMITTED", committed.state());
        assertEquals(Long.toString(secondCover), committed.cover().id());
        assertEquals(List.of(Long.toString(secondDetail)),
                committed.details().stream().map(com.roamly.api.platform.BusinessMediaSummary::id).toList());
        assertEquals("DELETED", jdbc.queryForObject(
                "SELECT status FROM business_media_asset WHERE id=?", String.class, firstCover));
        assertEquals("BOUND", jdbc.queryForObject(
                "SELECT status FROM business_media_asset WHERE id=?", String.class, secondCover));
        assertEquals("COMMITTED", jdbc.queryForObject(
                "SELECT state FROM business_media_voucher_binding_state WHERE product_id=?", String.class, product));
    }

    @Test void firstConcurrentReviewMediaPrepareHasSingleWinner() throws Exception {
        long owner = 8_300_000_000_000_000_000L + Math.abs(UUID.randomUUID().getLeastSignificantBits() % 100_000);
        long review = 8_400_000_000_000_000_000L + Math.abs(UUID.randomUUID().getLeastSignificantBits() % 100_000);
        long first = insertReviewMedia(owner, "race-first");
        long second = insertReviewMedia(owner, "race-second");
        var start = new CountDownLatch(1);
        var futures = List.of(
                CompletableFuture.supplyAsync(() -> prepareAfter(start, owner, review, first, "race-a-"), EXECUTOR),
                CompletableFuture.supplyAsync(() -> prepareAfter(start, owner, review, second, "race-b-"), EXECUTOR));
        start.countDown();
        List<Object> results = new ArrayList<>();
        for (var future : futures) {
            try { results.add(future.get(10, TimeUnit.SECONDS)); }
            catch (ExecutionException exception) { results.add(exception.getCause()); }
        }
        assertEquals(1, results.stream().filter(
                com.roamly.api.platform.ReviewMediaBindingSnapshot.class::isInstance).count());
        assertEquals(1, results.stream().filter(value -> value instanceof BusinessException failure
                && failure.code().equals("MEDIA_BINDING_IN_PROGRESS")).count());
        assertEquals(1L, jdbc.queryForObject(
                "SELECT COUNT(*) FROM media_review_binding_state WHERE review_id=? AND state='PREPARED'",
                Long.class, review));
    }

    private Object prepareAfter(CountDownLatch start, long owner, long review, long media, String prefix) {
        try {
            start.await();
            return consumerMedia.prepare("roamly-merchant", "prepare-" + UUID.randomUUID(),
                    new com.roamly.api.platform.ReviewMediaBindingCommand(Long.toString(review),
                            Long.toString(owner), List.of(Long.toString(media)), prefix + UUID.randomUUID()));
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(exception);
        }
    }

    private long insertReviewMedia(long owner, String suffix) {
        String path = "/media/user/review/" + owner + "/2030/12/" + UUID.randomUUID() + "-" + suffix + ".png";
        jdbc.update("""
                INSERT INTO media_asset(owner_user_id,storage_path,mime_type,file_size,width,height,status,expire_time)
                VALUES (?,?,'image/png',8,1,1,0,'2037-12-31 23:59:59')
                """, owner, path);
        return jdbc.queryForObject("SELECT id FROM media_asset WHERE storage_path=?", Long.class, path);
    }

    private long insertPostMedia(long owner, String suffix) {
        String path = "/media/user/post/" + owner + "/2030/12/" + UUID.randomUUID() + "-" + suffix + ".png";
        jdbc.update("""
                INSERT INTO media_asset(owner_user_id,storage_path,mime_type,file_size,width,height,status,expire_time)
                VALUES (?,?,'image/png',8,1,1,0,'2037-12-31 23:59:59')
                """, owner, path);
        return jdbc.queryForObject("SELECT id FROM media_asset WHERE storage_path=?", Long.class, path);
    }

    @Test void adminEventTicketIsSingleUseAndRechecksCurrentIdentity() throws Exception {
        code(post("/v1/admin/event-tickets",null,401),"UNAUTHORIZED");
        var issued=post("/v1/admin/event-tickets","root",200).path("data");
        String ticket=issued.path("ticket").asString();
        assertTrue(ticket.matches("[a-f0-9]{32}"));
        String key="roamly:platform:event-ticket:"+ticket;
        assertEquals("9007199254740993",redis.opsForValue().get(key));
        Long ttl=redis.getExpire(key,TimeUnit.SECONDS);
        assertNotNull(ttl);assertTrue(ttl>0 && ttl<=30);

        var streamRequest=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port
                +"/v1/admin/events?ticket="+ticket)).GET().build();
        var stream=http.send(streamRequest,HttpResponse.BodyHandlers.ofInputStream());
        assertEquals(200,stream.statusCode());
        assertTrue(stream.headers().firstValue("Content-Type").orElse("").startsWith("text/event-stream"));
        try(var reader=new java.io.BufferedReader(new java.io.InputStreamReader(stream.body(),StandardCharsets.UTF_8))) {
            assertEquals("event:connected",reader.readLine());
            assertEquals("data:{\"type\":\"CONNECTED\"}",reader.readLine());
        }
        adminSessions.disconnectAdmin("9007199254740993");
        assertNull(redis.opsForValue().get(key));
        code(call("/v1/admin/events?ticket="+ticket,null,403),"EVENT_TICKET_INVALID");
        code(call("/v1/admin/events?ticket=bad",null,400),"VALIDATION_FAILED");

        String disabled="d".repeat(32);
        redis.opsForValue().set("roamly:platform:event-ticket:"+disabled,"8",java.time.Duration.ofSeconds(30));
        code(call("/v1/admin/events?ticket="+disabled,null,401),"UNAUTHORIZED");
        assertNull(redis.opsForValue().get("roamly:platform:event-ticket:"+disabled));
    }

    @Test void actualOpenApiAndOnlyKnife4jAreAvailable() throws Exception {
        var doc=call("/v3/api-docs",null,200);
        assertEquals(Set.of("/v1/admin/audit-logs","/v1/admin/{resource}/export",
                "/internal/v1/audit-logs",
                InternalMediaFilter.RENEW_PATH, InternalMediaFilter.BIND_PATH, InternalMediaFilter.SNAPSHOT_PATH,
                InternalMediaFilter.AVATAR_BIND_PATH, InternalMediaFilter.AVATAR_RELEASE_PATH,
                InternalMediaFilter.REVIEW_PREPARE_PATH, InternalMediaFilter.REVIEW_COMMIT_PATH,
                InternalMediaFilter.REVIEW_ROLLBACK_PATH, InternalMediaFilter.REVIEW_SNAPSHOT_PATH,
                InternalMediaFilter.POST_SUMMARY_PATH, InternalMediaFilter.POST_PREPARE_PATH,
                InternalMediaFilter.POST_COMMIT_PATH, InternalMediaFilter.POST_ROLLBACK_PATH,
                InternalMediaFilter.POST_SNAPSHOT_PATH,
                InternalMediaFilter.SUPPORT_UPLOAD_PATH, InternalMediaFilter.SUPPORT_CONTENT_PATH,
                InternalMediaFilter.SUPPORT_DELETE_PATH,
                InternalMediaFilter.CONTENT_PATH,
                InternalMediaFilter.PRODUCT_SUMMARY_PATH,
                InternalMediaFilter.PRODUCT_CONTENT_PATH,
                "/v1/media/images", "/v1/media/images/{mediaId}",
                "/v1/admin/event-tickets", "/v1/admin/events",
                "/v1/merchant/business-media/images",
                "/v1/merchant/business-media/images/{mediaId}",
                "/v1/merchant/business-media/images/{mediaId}/content"),doc.path("paths").propertyNames());
        var op=doc.path("paths").path("/v1/admin/audit-logs").path("get");
        assertEquals("AdminAuditController_list",op.path("operationId").asString());
        assertEquals(JSON.readTree("[{\"BearerAuth\":[]}]"),op.path("security"));
        var export=doc.path("paths").path("/v1/admin/{resource}/export").path("post");
        assertEquals("exportAdminResource",export.path("operationId").asString());
        assertEquals(JSON.readTree("[{\"BearerAuth\":[]}]"),export.path("security"));
        assertEquals("binary",export.path("responses").path("200").path("content")
                .path("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
                .path("schema").path("format").asString());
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
        var consumerUpload=doc.at("/paths/~1v1~1media~1images/post");
        assertEquals("MediaAssetController_uploadImage",consumerUpload.path("operationId").asString());
        assertEquals(JSON.readTree("[{\"BearerAuth\":[]}]"),consumerUpload.path("security"));
        assertEquals(Set.of("201","400","401","413","500","503"),consumerUpload.path("responses").propertyNames());
        var consumerDelete=doc.at("/paths/~1v1~1media~1images~1{mediaId}/delete");
        assertEquals(Set.of("204","400","401","403","404","409","500","503"),
                consumerDelete.path("responses").propertyNames());
        assertEquals("string",doc.at("/components/schemas/MediaAssetVO/properties/id/type").asString());
        var ticket=doc.at("/paths/~1v1~1admin~1event-tickets/post");
        assertEquals("RealtimeEventController_ticket",ticket.path("operationId").asString());
        assertEquals(JSON.readTree("[{\"BearerAuth\":[]}]"),ticket.path("security"));
        assertEquals(Set.of("200","401","403","500","503"),ticket.path("responses").propertyNames());
        var events=doc.at("/paths/~1v1~1admin~1events/get");
        assertEquals("RealtimeEventController_events",events.path("operationId").asString());
        assertEquals(JSON.readTree("[]"),events.path("security"));
        assertEquals(Set.of("200","400","401","403","500","503"),events.path("responses").propertyNames());
        assertEquals("string",doc.at("/components/schemas/AdminEventTicketVO/properties/ticket/type").asString());
        for (String path : List.of(InternalMediaFilter.RENEW_PATH, InternalMediaFilter.BIND_PATH,
                InternalMediaFilter.SNAPSHOT_PATH, InternalMediaFilter.AVATAR_BIND_PATH,
                InternalMediaFilter.AVATAR_RELEASE_PATH, InternalMediaFilter.REVIEW_PREPARE_PATH,
                InternalMediaFilter.REVIEW_COMMIT_PATH, InternalMediaFilter.REVIEW_ROLLBACK_PATH,
                InternalMediaFilter.REVIEW_SNAPSHOT_PATH, InternalMediaFilter.POST_SUMMARY_PATH,
                InternalMediaFilter.POST_PREPARE_PATH, InternalMediaFilter.POST_COMMIT_PATH,
                InternalMediaFilter.POST_ROLLBACK_PATH, InternalMediaFilter.POST_SNAPSHOT_PATH)) {
            var operation = doc.path("paths").path(path).path("post");
            assertEquals(JSON.readTree("[{\"ServiceIdentity\":[]}]") ,operation.path("security"));
            assertEquals(Set.of("200","400","401","403","404","409","413","415","500","503"),
                    operation.path("responses").propertyNames());
        }
        for (String path : List.of(InternalMediaFilter.SUPPORT_UPLOAD_PATH,
                InternalMediaFilter.SUPPORT_CONTENT_PATH, InternalMediaFilter.SUPPORT_DELETE_PATH)) {
            var operation = doc.path("paths").path(path).path("post");
            assertEquals(JSON.readTree("[{\"ServiceIdentity\":[]}]") ,operation.path("security"));
            assertEquals(Set.of("200","400","401","403","404","409","413","415","500","503"),
                    operation.path("responses").propertyNames());
        }
        var productSummary = doc.path("paths").path(InternalMediaFilter.PRODUCT_SUMMARY_PATH).path("post");
        assertEquals("InternalMediaController_voucherMediaSummaries",
                productSummary.path("operationId").asString());
        assertEquals(JSON.readTree("[{\"ServiceIdentity\":[]}]") ,productSummary.path("security"));
        var internalContent=doc.path("paths").path(InternalMediaFilter.CONTENT_PATH).path("get");
        assertEquals("InternalMediaController_applicationContent",
                internalContent.path("operationId").asString());
        assertEquals(JSON.readTree("[{\"ServiceIdentity\":[]}]") ,internalContent.path("security"));
        for(String status:List.of("200","400","401","403","404","500","503"))
            assertTrue(internalContent.path("responses").has(status));
        assertEquals("string",doc.at("/components/schemas/AuditReceipt/properties/auditId/type").asString());
        refs(doc,doc);
        assertEquals("string",doc.at("/components/schemas/AdminAuditLogVO/properties/id/type").asString());
        call("/doc.html",null,200);call("/v3/api-docs/swagger-config",null,200);
        call("/swagger-ui.html",null,404);call("/swagger-ui/index.html",null,404);call("/internal/v1/audits",null,404);
        Files.writeString(Path.of("../docs/openapi/platform.json"),JSON.writerWithDefaultPrettyPrinter().writeValueAsString(doc)+"\n");
    }

    @Test void internalApplicationMediaCommandsAreAtomicIdempotentAndOrdered() throws Exception {
        long accountId = 880000000000000001L, applicationId = 770000000000000001L;
        long licenseId = insertMedia(accountId, "LICENSE", 2);
        long galleryId = insertMedia(accountId, "GALLERY", 2);
        String body = JSON.writeValueAsString(Map.of(
                "merchantAccountId", Long.toString(accountId),
                "applicationId", Long.toString(applicationId),
                "licenseMediaId", Long.toString(licenseId),
                "galleryMediaIds", List.of(Long.toString(galleryId))));
        String renewKey = "media-renew-" + UUID.randomUUID();

        var renewed = media(InternalMediaFilter.RENEW_PATH, renewKey, body, 200);
        assertEquals(List.of(Long.toString(licenseId), Long.toString(galleryId)),
                java.util.stream.StreamSupport.stream(renewed.path("media").spliterator(), false)
                        .map(value -> value.path("id").asString()).toList());
        assertEquals(renewed, media(InternalMediaFilter.RENEW_PATH, renewKey, body, 200));
        assertEquals(1L, jdbc.queryForObject("SELECT COUNT(*) FROM command_deduplication WHERE caller_service='roamly-merchant' AND command_type='MEDIA_APPLICATION_RENEW' AND idempotency_key=?", Long.class, renewKey));

        String conflicting = JSON.writeValueAsString(Map.of(
                "merchantAccountId", Long.toString(accountId), "applicationId", Long.toString(applicationId),
                "galleryMediaIds", List.of(Long.toString(galleryId))));
        code(media(InternalMediaFilter.RENEW_PATH, renewKey, conflicting, 409), "BUSINESS_MEDIA_IDEMPOTENCY_CONFLICT");

        String bindKey = "media-bind-" + UUID.randomUUID();
        var bound = media(InternalMediaFilter.BIND_PATH, bindKey, body, 200);
        assertEquals(bound, media(InternalMediaFilter.BIND_PATH, bindKey, body, 200));
        var rows = jdbc.queryForList("SELECT id,status,owner_type,owner_id,sort_order,expires_at FROM business_media_asset WHERE id IN (?,?) ORDER BY id", licenseId, galleryId);
        assertEquals(2, rows.size());
        assertTrue(rows.stream().allMatch(row -> "BOUND".equals(row.get("status"))
                && "MERCHANT_APPLICATION".equals(row.get("owner_type"))
                && applicationId == ((Number) row.get("owner_id")).longValue()
                && row.get("expires_at") == null));
        assertEquals(0, ((Number) rows.get(0).get("sort_order")).intValue());
        assertEquals(0, ((Number) rows.get(1).get("sort_order")).intValue());
        assertEquals(bound, media(InternalMediaFilter.SNAPSHOT_PATH, null, body, 200));
        code(mediaContent(applicationId, licenseId, 503), "OBJECT_STORAGE_UNAVAILABLE");

        String duplicate = JSON.writeValueAsString(Map.of(
                "merchantAccountId", Long.toString(accountId), "applicationId", Long.toString(applicationId),
                "licenseMediaId", Long.toString(licenseId), "galleryMediaIds", List.of(Long.toString(licenseId))));
        code(media(InternalMediaFilter.SNAPSHOT_PATH, null, duplicate, 400), "MERCHANT_APPLICATION_INCOMPLETE");

        long rollbackAccount = 880000000000000002L;
        long validLicense = insertMedia(rollbackAccount, "LICENSE", 2);
        long expiredGallery = insertMedia(rollbackAccount, "GALLERY", -1);
        String rollbackBody = JSON.writeValueAsString(Map.of(
                "merchantAccountId", Long.toString(rollbackAccount),
                "applicationId", "770000000000000002",
                "licenseMediaId", Long.toString(validLicense),
                "galleryMediaIds", List.of(Long.toString(expiredGallery))));
        String rollbackKey = "media-rollback-" + UUID.randomUUID();
        code(media(InternalMediaFilter.BIND_PATH, rollbackKey, rollbackBody, 409), "BUSINESS_MEDIA_EXPIRED");
        assertEquals(2L, jdbc.queryForObject(
                "SELECT COUNT(*) FROM business_media_asset WHERE id IN (?,?) AND status='TEMPORARY' AND owner_id IS NULL",
                Long.class, validLicense, expiredGallery));
        assertEquals(0L, jdbc.queryForObject(
                "SELECT COUNT(*) FROM command_deduplication WHERE caller_service='roamly-merchant' AND command_type='MEDIA_APPLICATION_BIND' AND idempotency_key=?",
                Long.class, rollbackKey));
    }

    @Test void internalMerchantAvatarCommandsSeparatePreparationFromRelease() throws Exception {
        long accountId = 880000000000000101L;
        long previousId = insertMedia(accountId, "MERCHANT_AVATAR", 2);
        jdbc.update("""
                UPDATE business_media_asset
                SET status='BOUND',owner_type='MERCHANT_ACCOUNT',owner_id=?,sort_order=0,bound_at=NOW(6),expires_at=NULL
                WHERE id=?
                """, accountId, previousId);
        long mediaId = insertMedia(accountId, "MERCHANT_AVATAR", 2);
        String body = JSON.writeValueAsString(Map.of(
                "merchantAccountId", Long.toString(accountId),
                "mediaId", Long.toString(mediaId),
                "previousMediaId", Long.toString(previousId)));

        String prepareKey = "avatar-prepare-" + UUID.randomUUID();
        var prepared = media(InternalMediaFilter.AVATAR_BIND_PATH, prepareKey, body, 200);
        assertEquals(Long.toString(mediaId), prepared.path("avatar").path("id").asString());
        assertEquals(Long.toString(previousId), prepared.path("previousMediaId").asString());
        assertEquals(prepared, media(InternalMediaFilter.AVATAR_BIND_PATH, prepareKey, body, 200));
        var beforeRelease = jdbc.queryForList(
                "SELECT id,status,owner_type,owner_id,expires_at FROM business_media_asset WHERE id IN (?,?) ORDER BY id",
                previousId, mediaId);
        assertTrue(beforeRelease.stream().allMatch(row -> "BOUND".equals(row.get("status"))
                && "MERCHANT_ACCOUNT".equals(row.get("owner_type"))
                && accountId == ((Number) row.get("owner_id")).longValue()
                && row.get("expires_at") == null));

        String releaseKey = "avatar-release-" + UUID.randomUUID();
        var released = media(InternalMediaFilter.AVATAR_RELEASE_PATH, releaseKey, body, 200);
        assertEquals(released, media(InternalMediaFilter.AVATAR_RELEASE_PATH, releaseKey, body, 200));
        assertEquals("BOUND", jdbc.queryForObject(
                "SELECT status FROM business_media_asset WHERE id=?", String.class, mediaId));
        var old = jdbc.queryForMap(
                "SELECT status,owner_type,owner_id,expires_at FROM business_media_asset WHERE id=?", previousId);
        assertEquals("DELETED", old.get("status"));
        assertEquals("MERCHANT_ACCOUNT", old.get("owner_type"));
        assertEquals(accountId, ((Number) old.get("owner_id")).longValue());
        assertNotNull(old.get("expires_at"), "Unavailable object storage must leave the cleanup retry marker");
        assertEquals(2L, jdbc.queryForObject("""
                SELECT COUNT(*) FROM command_deduplication
                WHERE caller_service='roamly-merchant'
                  AND command_type IN ('MEDIA_MERCHANT_AVATAR_PREPARE','MEDIA_MERCHANT_AVATAR_RELEASE')
                  AND idempotency_key IN (?,?)
                """, Long.class, prepareKey, releaseKey));

        long expiredId = insertMedia(accountId + 1, "MERCHANT_AVATAR", -1);
        String expiredBody = JSON.writeValueAsString(Map.of(
                "merchantAccountId", Long.toString(accountId + 1), "mediaId", Long.toString(expiredId)));
        String expiredKey = "avatar-expired-" + UUID.randomUUID();
        code(media(InternalMediaFilter.AVATAR_BIND_PATH, expiredKey, expiredBody, 409), "BUSINESS_MEDIA_EXPIRED");
        assertEquals("TEMPORARY", jdbc.queryForObject(
                "SELECT status FROM business_media_asset WHERE id=?", String.class, expiredId));
        assertEquals(0L, jdbc.queryForObject("""
                SELECT COUNT(*) FROM command_deduplication
                WHERE caller_service='roamly-merchant'
                  AND command_type='MEDIA_MERCHANT_AVATAR_PREPARE' AND idempotency_key=?
                """, Long.class, expiredKey));
    }

    private long insertMedia(long accountId, String purpose, int hours) {
        jdbc.update("INSERT INTO business_media_asset(uploader_merchant_account_id,purpose,status,bucket_name,object_key,original_filename,mime_type,byte_size,width,height,expires_at) VALUES (?,?,'TEMPORARY','roamly-business',?,?,'image/png',2,320,320,?)",
                accountId, purpose, "integration/" + UUID.randomUUID() + ".png", purpose.toLowerCase() + ".png",
                java.sql.Timestamp.valueOf(java.time.LocalDateTime.now().plusHours(hours)));
        return jdbc.queryForObject("SELECT MAX(id) FROM business_media_asset WHERE uploader_merchant_account_id=?", Long.class, accountId);
    }

    private JsonNode media(String path, String idempotencyKey, String body, int expected) throws Exception {
        String requestId = UUID.randomUUID().toString();
        String trace = "00-0123456789abcdef0123456789abcdef-0123456789abcdef-01";
        var proof = new ServiceRequestProof.Request("roamly-platform", "roamly-merchant", "POST", path, null,
                requestId, trace, null, null, idempotencyKey, body.getBytes(StandardCharsets.UTF_8));
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .header("Content-Type", "application/json")
                .header(ServiceRequestProof.CALLER, "roamly-merchant")
                .header(ServiceRequestProof.REQUEST_ID, requestId)
                .header("traceparent", trace)
                .header(ServiceRequestProof.TOKEN, ServiceRequestProof.sign(
                        Base64.getEncoder().encodeToString(KEYS.getPrivate().getEncoded()),
                        "merchant-media-v1", proof, Clock.systemUTC()));
        if (idempotencyKey != null) request.header("Idempotency-Key", idempotencyKey);
        var response = http.send(request.POST(HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(expected, response.statusCode(), path + " " + response.body());
        return JSON.readTree(response.body());
    }
    private JsonNode mediaContent(long applicationId,long mediaId,int expected) throws Exception {
        String path="/internal/v1/business-media/applications/"+applicationId+"/media/"+mediaId+"/content";
        String requestId=UUID.randomUUID().toString();
        String trace="00-0123456789abcdef0123456789abcdef-0123456789abcdef-01";
        var proof=new ServiceRequestProof.Request("roamly-platform","roamly-merchant","GET",path,null,
            requestId,trace,null,null,null,null);
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path))
            .header(ServiceRequestProof.CALLER,"roamly-merchant")
            .header(ServiceRequestProof.REQUEST_ID,requestId).header("traceparent",trace)
            .header(ServiceRequestProof.TOKEN,ServiceRequestProof.sign(
                Base64.getEncoder().encodeToString(KEYS.getPrivate().getEncoded()),
                "merchant-media-v1",proof,Clock.systemUTC())).GET().build();
        var response=http.send(request,HttpResponse.BodyHandlers.ofString());
        assertEquals(expected,response.statusCode(),path+" "+response.body());
        return JSON.readTree(response.body());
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
    private JsonNode post(String path,String token,int expected) throws Exception {
        var req=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path));
        if(token!=null) req.header("Authorization","Bearer "+token);
        var response=http.send(req.POST(HttpRequest.BodyPublishers.noBody()).build(),HttpResponse.BodyHandlers.ofString());
        assertEquals(expected,response.statusCode(),path);
        return response.body().startsWith("{")?JSON.readTree(response.body()):JSON.nullNode();
    }
    private void code(JsonNode value,String code) { assertEquals(code,value.path("code").asString()); }
}

