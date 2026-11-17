package com.roamly.identity.service;

import static org.junit.jupiter.api.Assertions.*;
import com.roamly.infrastructure.security.ServiceRequestProof;
import java.net.URI;
import java.net.http.*;
import java.security.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** 真实数据库与HTTP验证服务范围、管理员会话及查询串签名，所有状态变更限新建测试账号。 */
@EnabledIfEnvironmentVariable(named="RUN_IDENTITY_INTEGRATION",matches="true")
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
class IdentityAdminInternalRuntimeTest {
    static final JsonMapper JSON = JsonMapper.builder().build();
    static final KeyPair PAIR = pair();
    static final String KEY = Base64.getEncoder().encodeToString(PAIR.getPrivate().getEncoded());
    static final String PATH = "/internal/v1/admins/session";
    static final String TRACE = "00-12345678901234567890123456789012-1234567890123456-01";
    @Value("${local.server.port}") int port;
    @Autowired JdbcTemplate jdbc;
    final HttpClient http = HttpClient.newHttpClient();

    static KeyPair pair() {
        try { return KeyPairGenerator.getInstance("Ed25519").generateKeyPair(); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }
    @DynamicPropertySource static void trust(DynamicPropertyRegistry registry) {
        String publicKey = Base64.getEncoder().encodeToString(PAIR.getPublic().getEncoded());
        registry.add("ray.internal.trusted-keys", () -> JSON.writeValueAsString(Map.of(
            "admin", Map.of("caller","roamly-admin-verification","publicKey",publicKey,
                "scopes",List.of("identity.admin.verify","identity.admin.summary")),
            "consumer", Map.of("caller","roamly-verification","publicKey",publicKey,"scopes",List.of("identity.consumer.verify")))));
    }

    @Test void serviceAndUserIdentitiesAndPermissionQueryAreBoundTogether() throws Exception {
        String token = login(seed());
        String query = "permission=AUDIT_READ";
        assertCode(publicCall("GET", PATH+"?"+query, null, token, 401), "INVALID_SERVICE_IDENTITY");
        assertCode(call(signed(query, token, "consumer", "roamly-verification", Clock.systemUTC()), 403), "SERVICE_SCOPE_DENIED");
        assertCode(call(signed(query, token, "admin", "roamly-impostor", Clock.systemUTC()), 401), "INVALID_SERVICE_IDENTITY");
        assertCode(call(signed(query, token, "admin", "roamly-admin-verification", Clock.offset(Clock.systemUTC(), Duration.ofMinutes(-2))),401), "INVALID_SERVICE_IDENTITY");
        call(signed(query, null), 401);
        call(signed(query, "not-an-admin-session"), 401);
        var request = signed(query, token);
        var response = call(request, 200);
        assertEquals(Set.of("id","role","permissions"), response.propertyNames());
        assertTrue(response.path("id").isString());
        assertEquals("PLATFORM_ADMIN", response.path("role").asString());
        assertCode(call(request, 401), "SERVICE_REQUEST_REPLAYED");
        var fresh = signed(query, token);
        var tampered = HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+PATH+"?permission=ADMIN_USER_MANAGE"));
        fresh.headers().map().forEach((name, values) -> values.forEach(value -> tampered.header(name, value)));
        assertCode(call(tampered.build(),401), "INVALID_SERVICE_IDENTITY");
        call(signed(null, token),400);
        assertCode(call(signed("permission=lowercase",token),400), "VALIDATION_FAILED");
        assertCode(call(signed("permission=UNKNOWN_PERMISSION",token),403), "ADMIN_FORBIDDEN");
        publicCall("POST","/v1/admin/auth/logout",null,token,204);
        assertCode(call(signed(query,token),401), "UNAUTHORIZED");
    }

    @Test void currentRoleForcedPasswordAndDisabledStatusRemainAuthoritative() throws Exception {
        String name = seed(), token = login(name);
        call(signed("permission=AUDIT_READ",token),200);
        jdbc.update("UPDATE admin_user SET role='FINANCE' WHERE username=?",name);
        assertCode(call(signed("permission=AUDIT_READ",token),403), "ADMIN_FORBIDDEN");
        assertEquals("FINANCE",call(signed("permission=TRADE_READ",token),200).path("role").asString());
        jdbc.update("UPDATE admin_user SET force_password_change=1 WHERE username=?",name);
        assertCode(call(signed("permission=TRADE_READ",token),403), "PASSWORD_CHANGE_REQUIRED");
        jdbc.update("UPDATE admin_user SET status='DISABLED' WHERE username=?",name);
        assertCode(call(signed("permission=TRADE_READ",token),401), "UNAUTHORIZED");
    }

    @Test void consumerTokenCannotAuthorizeAdminAndOpenApiRequiresBothCredentials() throws Exception {
        String phone="130"+String.format("%08d",new SecureRandom().nextInt(100_000_000));
        publicCall("POST","/v1/auth/sms-codes",Map.of("phone",phone,"scene","REGISTRATION"),null,204);
        String token=publicCall("POST","/v1/auth/registrations",Map.of("phone",phone,"code","123456",
            "password","Internal123","confirmPassword","Internal123"),null,200).at("/data/accessToken").asString();
        assertCode(call(signed("permission=AUDIT_READ",token),401), "UNAUTHORIZED");
        var doc=publicCall("GET","/v3/api-docs",null,null,200);
        var op=doc.path("paths").path(PATH).path("get");
        assertEquals(1,op.path("security").size());
        assertEquals(Set.of("ServiceIdentity","BearerAuth"),op.path("security").get(0).propertyNames());
        assertEquals(Set.of("id","role","permissions"),doc.at("/components/schemas/AdminAuthority/properties").propertyNames());
        for(String status:List.of("400","401","403","503"))
            assertEquals("#/components/schemas/ErrorResult",op.path("responses").path(status).at("/content/application~1json/schema/$ref").asString());
    }

    @Test void serviceOnlyAdminSummaryExposesNoLoginFieldsAndKeepsHistoricalStatus() throws Exception {
        String name=seed();
        Long id=jdbc.queryForObject("SELECT id FROM admin_user WHERE username=?",Long.class,name);
        jdbc.update("UPDATE admin_user SET status='DISABLED' WHERE id=?",id);
        var response=call(signedSummary(id.toString(),null,"admin","roamly-admin-verification"),200);
        assertEquals(Set.of("id","displayName","role","status"),response.propertyNames());
        assertEquals(id.toString(),response.path("id").asString());
        assertEquals("内部授权验收",response.path("displayName").asString());
        assertEquals("DISABLED",response.path("status").asString());
        assertCode(call(signedSummary(id.toString(),null,"consumer","roamly-verification"),403),"SERVICE_SCOPE_DENIED");
        assertCode(call(signedSummary(id.toString(),"Bearer forbidden","admin","roamly-admin-verification"),403),"SERVICE_SCOPE_DENIED");
        assertCode(call(signedSummary("999999999999999999",null,"admin","roamly-admin-verification"),404),"ADMIN_NOT_FOUND");
        var doc=publicCall("GET","/v3/api-docs",null,null,200);
        var op=doc.path("paths").path("/internal/v1/admins/{adminId}").path("get");
        assertEquals(Set.of("ServiceIdentity"),op.path("security").get(0).propertyNames());
        assertEquals(Set.of("id","displayName","role","status"),doc.at("/components/schemas/AdminSummary/properties").propertyNames());
        for(String status:List.of("400","401","403","404","503"))
            assertEquals("#/components/schemas/ErrorResult",op.path("responses").path(status).at("/content/application~1json/schema/$ref").asString());
    }

    @Test void serviceOnlyAuthorityByIdRechecksCurrentStatusAndPermissions() throws Exception {
        String name=seed();
        Long id=jdbc.queryForObject("SELECT id FROM admin_user WHERE username=?",Long.class,name);
        var active=call(signedAuthority(id.toString(),null,"admin","roamly-admin-verification"),200);
        assertEquals(Set.of("id","role","permissions"),active.propertyNames());
        assertEquals(id.toString(),active.path("id").asString());
        assertTrue(active.path("permissions").valueStream().anyMatch(value -> "AUDIT_READ".equals(value.asString())));
        assertCode(call(signedAuthority(id.toString(),"Bearer forbidden","admin","roamly-admin-verification"),403),"SERVICE_SCOPE_DENIED");
        assertCode(call(signedAuthority(id.toString(),null,"consumer","roamly-verification"),403),"SERVICE_SCOPE_DENIED");
        jdbc.update("UPDATE admin_user SET role='FINANCE' WHERE id=?",id);
        assertEquals("FINANCE",call(signedAuthority(id.toString(),null,"admin","roamly-admin-verification"),200)
                .path("role").asString());
        jdbc.update("UPDATE admin_user SET status='DISABLED' WHERE id=?",id);
        assertCode(call(signedAuthority(id.toString(),null,"admin","roamly-admin-verification"),401),"UNAUTHORIZED");
        var doc=publicCall("GET","/v3/api-docs",null,null,200);
        var op=doc.path("paths").path("/internal/v1/admins/{adminId}/authority").path("get");
        assertEquals(Set.of("ServiceIdentity"),op.path("security").get(0).propertyNames());
        for(String status:List.of("400","401","403","503"))
            assertEquals("#/components/schemas/ErrorResult",op.path("responses").path(status).at("/content/application~1json/schema/$ref").asString());
    }

    private String seed() {
        String name="authority-"+UUID.randomUUID().toString().substring(0,8);
        jdbc.update("INSERT INTO admin_user(username,password_hash,display_name,role,status,force_password_change,version) VALUES(?,?,?,'PLATFORM_ADMIN','ACTIVE',0,0)",
            name,"$2a$10$G6hLqHvzx2zpA.jIIqth4eDd.A3zafy5cFx8SflOvSl4vRKcaktxO","内部授权验收");
        return name;
    }
    private String login(String name) throws Exception {
        return publicCall("POST","/v1/admin/auth/login",Map.of("username",name,"password","Roamly123"),null,200).at("/data/token").asString();
    }
    private HttpRequest signed(String query,String token) {
        return signed(query,token,"admin","roamly-admin-verification",Clock.systemUTC());
    }
    private HttpRequest signed(String query,String token,String keyId,String caller,Clock clock) {
        String bearer=token==null?null:"Bearer "+token;
        String proof=ServiceRequestProof.sign(KEY,keyId,new ServiceRequestProof.Request("roamly-identity",caller,"GET",PATH,
            query,"admin-authority-test",TRACE,bearer,null,null,null),clock);
        var builder=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+PATH+(query==null?"":"?"+query)))
            .header(ServiceRequestProof.TOKEN,proof).header(ServiceRequestProof.CALLER,caller)
            .header(ServiceRequestProof.REQUEST_ID,"admin-authority-test").header("traceparent",TRACE);
        if(bearer!=null) builder.header("Authorization",bearer);
        return builder.build();
    }
    private HttpRequest signedSummary(String id,String bearer,String keyId,String caller) {
        String path="/internal/v1/admins/"+id;
        String proof=ServiceRequestProof.sign(KEY,keyId,new ServiceRequestProof.Request("roamly-identity",caller,"GET",path,
            null,"admin-summary-test",TRACE,bearer,null,null,null),Clock.systemUTC());
        var builder=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path))
            .header(ServiceRequestProof.TOKEN,proof).header(ServiceRequestProof.CALLER,caller)
            .header(ServiceRequestProof.REQUEST_ID,"admin-summary-test").header("traceparent",TRACE);
        if(bearer!=null) builder.header("Authorization",bearer);
        return builder.build();
    }
    private HttpRequest signedAuthority(String id,String bearer,String keyId,String caller) {
        String path="/internal/v1/admins/"+id+"/authority";
        String requestId="admin-authority-by-id-"+UUID.randomUUID();
        String proof=ServiceRequestProof.sign(KEY,keyId,new ServiceRequestProof.Request("roamly-identity",caller,"GET",path,
            null,requestId,TRACE,bearer,null,null,null),Clock.systemUTC());
        var builder=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path))
            .header(ServiceRequestProof.TOKEN,proof).header(ServiceRequestProof.CALLER,caller)
            .header(ServiceRequestProof.REQUEST_ID,requestId).header("traceparent",TRACE);
        if(bearer!=null) builder.header("Authorization",bearer);
        return builder.build();
    }
    private JsonNode publicCall(String method,String path,Object body,String token,int status) throws Exception {
        var builder=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).header("Content-Type","application/json");
        if(token!=null) builder.header("Authorization","Bearer "+token);
        return call(builder.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body))).build(),status);
    }
    private JsonNode call(HttpRequest request,int status) throws Exception {
        var result=http.send(request,HttpResponse.BodyHandlers.ofString());
        assertEquals(status,result.statusCode(),request.uri().getPath());
        return result.body().isEmpty()?JSON.nullNode():JSON.readTree(result.body());
    }
    private void assertCode(JsonNode result,String code) { assertEquals(code,result.path("code").asString()); }
}
