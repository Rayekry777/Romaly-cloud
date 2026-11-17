package com.roamly.platform.security;

import com.roamly.platform.repository.AuditAppendRepository;
import com.roamly.platform.repository.InternalRequestNonceRepository;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.roamly.infrastructure.security.ServiceRequestProof;
import java.net.*;
import java.net.http.*;
import java.security.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.*;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.*;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 真实HTTP签名、MySQL事务/并发与独立nonce防重放；不删除保留的业务验收事实。 */
@EnabledIfEnvironmentVariable(named="RUN_PLATFORM_INTEGRATION",matches="true")
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
class PlatformAppendRuntimeTest {
    static final JsonMapper JSON=JsonMapper.builder().build();
    static final KeyPair KEYS=keys();
    static final String PRIVATE=Base64.getEncoder().encodeToString(KEYS.getPrivate().getEncoded());
    static final KeyPair MERCHANT_KEYS=keys();
    static final String MERCHANT_PRIVATE=Base64.getEncoder().encodeToString(MERCHANT_KEYS.getPrivate().getEncoded());
    static final String CALLER="roamly-audit-verification";
    static final String TRACE="00-1234567890abcdef1234567890abcdef-1234567890abcdef-01";
    @Value("${local.server.port}") int port;
    @Autowired JdbcTemplate jdbc;
    @MockitoSpyBean AuditAppendRepository repository;
    @MockitoSpyBean InternalRequestNonceRepository nonces;
    final HttpClient http=HttpClient.newHttpClient();
    static KeyPair keys() { try { return KeyPairGenerator.getInstance("Ed25519").generateKeyPair(); } catch(Exception e) { throw new IllegalStateException(e); } }
    @DynamicPropertySource static void properties(DynamicPropertyRegistry registry) {
        String publicKey=Base64.getEncoder().encodeToString(KEYS.getPublic().getEncoded());
        String merchantPublicKey=Base64.getEncoder().encodeToString(MERCHANT_KEYS.getPublic().getEncoded());
        String config=JSON.writeValueAsString(Map.of("audit-v1",Map.of("caller",CALLER,"publicKey",publicKey,"scopes",List.of("platform.audit.identity")),
            "denied-v1",Map.of("caller",CALLER,"publicKey",publicKey,"scopes",List.of()),
            "merchant-audit-v1",Map.of("caller","roamly-merchant","publicKey",merchantPublicKey,"scopes",List.of("platform.audit.merchant"))));
        registry.add("ray.internal.private-key",()->PRIVATE);
        registry.add("ray.internal.audit-trusted-keys",()->config);
    }
    String body(String marker) { return JSON.writeValueAsString(Map.of("actorType","ADMIN","actorId","9007199254740993","action","ADMIN_USER_CREATE","objectType","ADMIN_USER","objectId",marker,"result","SUCCEEDED","traceId",marker)); }
    HttpRequest signed(String body,String key,String keyId,String audience,Clock clock) {
        return signed(body,key,keyId,audience,clock,CALLER,PRIVATE);
    }
    HttpRequest signed(String body,String key,String keyId,String audience,Clock clock,String caller,String privateKey) {
        String requestId=UUID.randomUUID().toString();
        var proof=new ServiceRequestProof.Request(audience,caller,"POST",InternalAuditFilter.PATH,null,requestId,TRACE,null,null,key,body.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+InternalAuditFilter.PATH))
            .header("Content-Type","application/json").header("Idempotency-Key",key).header(ServiceRequestProof.CALLER,caller)
            .header(ServiceRequestProof.REQUEST_ID,requestId).header("traceparent",TRACE)
            .header(ServiceRequestProof.TOKEN,ServiceRequestProof.sign(privateKey,keyId,proof,clock))
            .POST(HttpRequest.BodyPublishers.ofString(body)).build();
    }
    HttpRequest signed(String body,String key) { return signed(body,key,"audit-v1","roamly-platform",Clock.systemUTC()); }
    JsonNode send(HttpRequest request,int status) throws Exception {
        var response=http.send(request,HttpResponse.BodyHandlers.ofString());
        assertEquals(status,response.statusCode());return JSON.readTree(response.body());
    }
    long rows(String marker) { return jdbc.queryForObject("SELECT COUNT(*) FROM operation_audit_log WHERE trace_id=?",Long.class,marker); }
    @Test void appendAndSemanticRetryPreserveOriginalFactAndReceipt() throws Exception {
        String key=UUID.randomUUID().toString(), marker=UUID.randomUUID().toString(), body=body(marker);
        var first=send(signed(body,key),200);
        assertTrue(first.path("auditId").isString());assertTrue(first.path("auditId").asString().matches("[1-9][0-9]*"));
        assertEquals(first,send(signed(JSON.writerWithDefaultPrettyPrinter().writeValueAsString(JSON.readTree(body)),key),200));
        assertEquals(1,rows(marker));
        assertEquals("9007199254740993",jdbc.queryForObject("SELECT CAST(actor_id AS CHAR) FROM operation_audit_log WHERE trace_id=?",String.class,marker));
        assertEquals("AUDIT_IDEMPOTENCY_CONFLICT",send(signed(body.replace("SUCCEEDED","FAILED"),key),409).path("code").asString());
        assertEquals("SUCCEEDED",jdbc.queryForObject("SELECT result FROM operation_audit_log WHERE trace_id=?",String.class,marker));
    }
    @Test void simultaneousDuplicatesAppendExactlyOnce() throws Exception {
        String key=UUID.randomUUID().toString(),marker=UUID.randomUUID().toString(),body=body(marker);
        try(var executor=Executors.newFixedThreadPool(6)) {
            var work=new ArrayList<Future<JsonNode>>();
            for(int i=0;i<6;i++) work.add(executor.submit(()->send(signed(body,key),200)));
            var first=work.getFirst().get(20,TimeUnit.SECONDS);
            for(var result:work) assertEquals(first,result.get(20,TimeUnit.SECONDS));
        }
        assertEquals(1,rows(marker));
    }
    @Test void signatureBodyContextScopeAndReplayAreEnforcedBeforeWriting() throws Exception {
        String key=UUID.randomUUID().toString(),marker=UUID.randomUUID().toString(),body=body(marker);
        var request=signed(body,key);send(request,200);
        assertEquals("SERVICE_REQUEST_REPLAYED",send(request,401).path("code").asString());
        send(signed(body,key,"audit-v1","roamly-identity",Clock.systemUTC()),401);
        send(signed(body,key,"audit-v1","roamly-platform",Clock.offset(Clock.systemUTC(),Duration.ofMinutes(-2))),401);
        send(signed(body,key,"denied-v1","roamly-platform",Clock.systemUTC()),403);
        var tampered=HttpRequest.newBuilder(request,(name,value)->true).POST(HttpRequest.BodyPublishers.ofString(body.replace("SUCCEEDED","FAILED"))).build();
        send(tampered,401);
        send(HttpRequest.newBuilder(request,(name,value)->true).header("TX_XID","forbidden-xid").build(),403);
        send(HttpRequest.newBuilder(request,(name,value)->true).header(ServiceRequestProof.CALLER,CALLER).build(),401);
        send(signed(body,"short"),400);
        send(signed(body.replace("ADMIN_USER_CREATE","REFUND_EXECUTE"),UUID.randomUUID().toString()),403);
        assertEquals(1,rows(marker));
    }
    @Test void invalidPayloadDoesNotReserveBusinessKeyAndFailedLoginMayHaveNoActor() throws Exception {
        String key=UUID.randomUUID().toString(),marker=UUID.randomUUID().toString(),body=body(marker);
        send(signed(body.replace("9007199254740993","9223372036854775808"),key),400);
        var invalid=JSON.readTree(body).deepCopy();
        ((tools.jackson.databind.node.ObjectNode)invalid).put("reason","x".repeat(501));
        send(signed(JSON.writeValueAsString(invalid),key),400);
        send(signed("x".repeat(16385),key),413);
        assertEquals(0,rows(marker));
        var failed=JSON.readTree(body).deepCopy();
        ((tools.jackson.databind.node.ObjectNode)failed).putNull("actorId").put("action","ADMIN_LOGIN").put("result","FAILED").put("reason","x".repeat(500));
        send(signed(JSON.writeValueAsString(failed),key),200);
        assertEquals(1,rows(marker));
        assertNull(jdbc.queryForObject("SELECT actor_id FROM operation_audit_log WHERE trace_id=?",Long.class,marker));
    }
    @Test void merchantScopeOnlyAcceptsExplicitApplicationAndShopActionObjects() throws Exception {
        var allowed=Map.of(
            "MERCHANT_APPLICATION",List.of("MERCHANT_APPLICATION_SENSITIVE_VIEWED","MERCHANT_APPLICATION_APPROVED",
                "MERCHANT_APPLICATION_REJECTED"),
            "SHOP",List.of("SHOP_SUSPENDED","SHOP_ACTIVATED"));
        for(var entry:allowed.entrySet()) for(String action:entry.getValue()) {
            String marker=UUID.randomUUID().toString(),key=UUID.randomUUID().toString();
            String merchantBody=JSON.writeValueAsString(Map.of(
                "actorType","ADMIN","actorId","7","action",action,
                "objectType",entry.getKey(),"objectId","9001","result","SUCCEEDED","traceId",marker));
            var merchant=signed(merchantBody,key,"merchant-audit-v1","roamly-platform",Clock.systemUTC(),"roamly-merchant",MERCHANT_PRIVATE);
            assertTrue(send(merchant,200).path("auditId").asString().matches("[1-9][0-9]*"));
            assertEquals(1,rows(marker));
        }

        String marker=UUID.randomUUID().toString();
        String merchantBody=JSON.writeValueAsString(Map.of(
            "actorType","ADMIN","actorId","7","action","MERCHANT_APPLICATION_APPROVED",
            "objectType","MERCHANT_APPLICATION","objectId","9001","result","SUCCEEDED","traceId",marker));
        String identityAction=merchantBody.replace("MERCHANT_APPLICATION_APPROVED","ADMIN_USER_CREATE")
            .replace("MERCHANT_APPLICATION","ADMIN_USER");
        assertEquals("AUDIT_ACTION_DENIED",send(signed(identityAction,UUID.randomUUID().toString(),"merchant-audit-v1",
            "roamly-platform",Clock.systemUTC(),"roamly-merchant",MERCHANT_PRIVATE),403).path("code").asString());
        String merchantAction=body(UUID.randomUUID().toString()).replace("ADMIN_USER_CREATE","MERCHANT_APPLICATION_SENSITIVE_VIEWED")
            .replace("ADMIN_USER","MERCHANT_APPLICATION");
        assertEquals("AUDIT_ACTION_DENIED",send(signed(merchantAction,UUID.randomUUID().toString()),403).path("code").asString());
        String shopAction=body(UUID.randomUUID().toString()).replace("ADMIN_USER_CREATE","SHOP_SUSPENDED")
            .replace("ADMIN_USER","SHOP");
        assertEquals("AUDIT_ACTION_DENIED",send(signed(shopAction,UUID.randomUUID().toString()),403).path("code").asString());
        String applicationActionOnShop=merchantBody.replace("MERCHANT_APPLICATION","SHOP");
        assertEquals("AUDIT_ACTION_DENIED",send(signed(applicationActionOnShop,UUID.randomUUID().toString(),"merchant-audit-v1",
            "roamly-platform",Clock.systemUTC(),"roamly-merchant",MERCHANT_PRIVATE),403).path("code").asString());
        String shopActionOnApplication=merchantBody.replace("MERCHANT_APPLICATION_APPROVED","SHOP_SUSPENDED");
        assertEquals("AUDIT_ACTION_DENIED",send(signed(shopActionOnApplication,UUID.randomUUID().toString(),"merchant-audit-v1",
            "roamly-platform",Clock.systemUTC(),"roamly-merchant",MERCHANT_PRIVATE),403).path("code").asString());
        String unrelated=merchantBody.replace("MERCHANT_APPLICATION_APPROVED","SHOP_DELETED");
        assertEquals("AUDIT_ACTION_DENIED",send(signed(unrelated,UUID.randomUUID().toString(),"merchant-audit-v1",
            "roamly-platform",Clock.systemUTC(),"roamly-merchant",MERCHANT_PRIVATE),403).path("code").asString());
    }
    @Test void rollbackRemovesBothFactAndReceiptWhileNonceRemainsConsumed() throws Exception {
        String key=UUID.randomUUID().toString(),marker=UUID.randomUUID().toString(),body=body(marker);
        doAnswer(invocation->{invocation.callRealMethod();throw new IllegalStateException("Injected failure after append");}).when(repository).append(any());
        var request=signed(body,key);
        try { send(request,500); } finally { reset(repository); }
        assertEquals(0,rows(marker));
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM command_deduplication WHERE caller_service=? AND command_type='AUDIT_APPEND' AND idempotency_key=?",Long.class,CALLER,key));
        send(request,401);send(signed(body,key),200);assertEquals(1,rows(marker));
    }
    @Test void nonceDatabaseFailureFailsClosedWithoutBusinessWrite() throws Exception {
        String key=UUID.randomUUID().toString(),marker=UUID.randomUUID().toString();
        doThrow(new org.springframework.dao.DataAccessResourceFailureException("Injected nonce failure")).when(nonces).claim(anyString(),anyString());
        try { assertEquals("SERVICE_IDENTITY_UNAVAILABLE",send(signed(body(marker),key),503).path("code").asString()); }
        finally { reset(nonces); }
        assertEquals(0,rows(marker));
    }
}
