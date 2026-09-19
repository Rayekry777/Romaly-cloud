package com.roamly.identity;

import static org.junit.jupiter.api.Assertions.*;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Real database and Redis verification; only adds isolated test users, never resets existing data. */
@EnabledIfEnvironmentVariable(named="RUN_IDENTITY_INTEGRATION",matches="true")
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
class IdentityRuntimeTest {
    @Value("${local.server.port}") int port;
    @Autowired JdbcTemplate jdbc;
    @org.springframework.test.context.bean.override.mockito.MockitoSpyBean OutboxConsumerRegistrationEvents events;
    final JsonMapper json=JsonMapper.builder().build();
    final HttpClient client=HttpClient.newHttpClient();

    HttpResponse<String> call(String method,String path,Object body,String token,int status) throws Exception {
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).header("Content-Type","application/json");
        if(token!=null) request.header("Authorization","Bearer "+token);
        var response=client.send(request.method(method,body==null ? HttpRequest.BodyPublishers.noBody():
                HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build(),HttpResponse.BodyHandlers.ofString());
        assertEquals(status,response.statusCode(),method+" "+path);
        return response;
    }

    @Test void registrationLoginLocksAndLogoutPreserveBusinessRules() throws Exception {
        assertEquals(0,jdbc.queryForObject("SELECT TIMESTAMPDIFF(MINUTE,CONVERT_TZ(UTC_TIMESTAMP(),'+00:00','+08:00'),NOW())",Integer.class));
        String phone="138"+String.format("%08d",new java.security.SecureRandom().nextInt(100_000_000));
        var invalid=call("POST","/v1/auth/sms-codes",Map.of("phone","invalid","scene","LOGIN"),null,400);
        assertEquals("VALIDATION_FAILED",json.readTree(invalid.body()).path("code").asString());
        var unknown=call("POST","/v1/auth/sms-codes",Map.of("phone",phone,"scene","LOGIN"),null,404);
        assertEquals("USER_NOT_REGISTERED",json.readTree(unknown.body()).path("code").asString());
        call("POST","/v1/auth/sms-codes",Map.of("phone",phone,"scene","REGISTRATION"),null,204);
        call("POST","/v1/auth/sms-codes",Map.of("phone",phone,"scene","REGISTRATION"),null,429);
        var registered=call("POST","/v1/auth/registrations",Map.of("phone",phone,"code","123456",
                "password","TestPass123","confirmPassword","TestPass123"),null,200);
        var token=json.readTree(registered.body()).path("data").path("accessToken").asString();
        assertFalse(token.isBlank());
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM user u JOIN user_profile p ON p.user_id=u.id WHERE u.phone=?",Integer.class,phone));
        assertTrue(jdbc.queryForObject("SELECT password_hash FROM user WHERE phone=?",String.class,phone).startsWith("$2a$10$"));
        Long userId=jdbc.queryForObject("SELECT id FROM user WHERE phone=?",Long.class,phone);
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM event_outbox WHERE aggregate_id=? AND event_type='UserRegistered' AND global_outcome='COMMITTED' AND delivery_state='PENDING'",Integer.class,userId.toString()));
        var eventPayload=json.readTree(jdbc.queryForObject("SELECT payload FROM event_outbox WHERE aggregate_id=? AND event_type='UserRegistered'",String.class,userId.toString()));
        assertEquals(Set.of("userId"),eventPayload.propertyNames());
        call("POST","/v1/auth/sms-codes",Map.of("phone",phone,"scene","REGISTRATION"),null,409);
        call("POST","/v1/auth/registrations",Map.of("phone",phone,"code","123456",
                "password","TestPass123","confirmPassword","TestPass123"),null,400);
        call("DELETE","/v1/auth/session",null,null,401);
        call("DELETE","/v1/auth/session",null,"not-a-session",401);
        call("DELETE","/v1/auth/session",null,token,204);
        call("DELETE","/v1/auth/session",null,token,401);
        for(int i=0;i<4;i++) call("POST","/v1/auth/password-sessions",Map.of("phone",phone,"password","Incorrect9"),null,401);
        var locked=call("POST","/v1/auth/password-sessions",Map.of("phone",phone,"password","Incorrect9"),null,429);
        assertEquals("PASSWORD_LOGIN_LIMITED",json.readTree(locked.body()).path("code").asString());
        call("POST","/v1/auth/password-sessions",Map.of("phone",phone,"password","TestPass123"),null,429);
    }

    @Test void runtimeOpenApiMatchesMigratedOperationsAndRecordsLegacyStatusDrift() throws Exception {
        var response=call("GET","/v3/api-docs",null,null,200);
        var document=json.readTree(response.body());
        var baseline=json.readTree(Files.readString(Path.of("../docs/baseline/openapi-runtime.json")));
        Set<String> ids=new HashSet<>();
        document.path("paths").properties().forEach(path->path.getValue().properties().forEach(method->{
            var expected=baseline.path("paths").path(path.getKey()).path(method.getKey());
            assertEquals(expected.path("operationId"),method.getValue().path("operationId"));
            assertEquals(expected.path("security"),method.getValue().path("security"));
            if(path.getKey().startsWith("/v1/auth/")) {
                assertEquals(expected.path("responses").propertyNames(),method.getValue().path("responses").propertyNames());
            } else {
                assertTrue(expected.path("responses").has("200"),"Record the original documentation discrepancy");
                assertTrue(method.getValue().path("responses").has("204"));
                assertFalse(method.getValue().path("responses").has("200"));
                assertTrue(method.getValue().path("responses").has("401"));
                assertTrue(method.getValue().path("responses").has("404"));
            }
            assertTrue(ids.add(method.getValue().path("operationId").asString()));
        }));
        assertEquals(9,ids.size());
        validateRefs(document,document);
        assertEquals("opaque",document.at("/components/securitySchemes/BearerAuth/bearerFormat").asString());
        call("GET","/doc.html",null,null,200);
        call("GET","/v3/api-docs/swagger-config",null,null,200);
        call("GET","/swagger-ui.html",null,null,404);
        call("GET","/internal/v1/users",null,null,404);
        var target=Path.of("../docs/openapi/identity.json");
        Files.createDirectories(target.getParent()); Files.writeString(target,json.writerWithDefaultPrettyPrinter().writeValueAsString(document)+"\n");
    }
    @Test void securityChangesRevokeEverySessionAndKeepOriginalErrorRules() throws Exception {
        String phone="135"+String.format("%08d",new java.security.SecureRandom().nextInt(100_000_000));
        String newPhone="134"+String.format("%08d",new java.security.SecureRandom().nextInt(100_000_000));
        call("POST","/v1/auth/sms-codes",Map.of("phone",phone,"scene","REGISTRATION"),null,204);
        String first=json.readTree(call("POST","/v1/auth/registrations",Map.of("phone",phone,"code","123456",
            "password","TestPass123","confirmPassword","TestPass123"),null,200).body()).at("/data/accessToken").asString();
        String second=json.readTree(call("POST","/v1/auth/password-sessions",Map.of("phone",phone,"password","TestPass123"),null,200).body()).at("/data/accessToken").asString();
        assertNotEquals(first,second);
        call("POST","/v1/users/me/password-change/sms-codes",null,null,401);
        call("POST","/v1/users/me/phone-change/sms-codes",Map.of("newPhone","bad"),first,400);
        call("POST","/v1/users/me/phone-change/sms-codes",Map.of("newPhone",newPhone),first,204);
        var change=Map.of("currentPassword","TestPass123","newPassword","Changed123","confirmPassword","Changed123","code","123456");
        assertEquals("INVALID_SMS_CODE",json.readTree(call("PUT","/v1/users/me/password",change,first,400).body()).path("code").asString());
        call("POST","/v1/users/me/password-change/sms-codes",null,first,204);
        call("POST","/v1/users/me/password-change/sms-codes",null,first,429);
        call("PUT","/v1/users/me/password",change,first,204);
        assertTrue(cn.hutool.crypto.digest.BCrypt.checkpw("Changed123",jdbc.queryForObject("SELECT password_hash FROM user WHERE phone=?",String.class,phone)));
        call("DELETE","/v1/auth/session",null,first,401);
        call("DELETE","/v1/auth/session",null,second,401);
        call("POST","/v1/auth/password-sessions",Map.of("phone",phone,"password","TestPass123"),null,401);
        String third=json.readTree(call("POST","/v1/auth/password-sessions",Map.of("phone",phone,"password","Changed123"),null,200).body()).at("/data/accessToken").asString();
        call("PUT","/v1/users/me/phone",Map.of("currentPassword","Changed123","newPhone",newPhone,"code","123456"),third,204);
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM user WHERE phone=?",Integer.class,phone));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM user WHERE phone=?",Integer.class,newPhone));
        call("DELETE","/v1/auth/session",null,third,401);
        call("POST","/v1/auth/password-sessions",Map.of("phone",newPhone,"password","Changed123"),null,200);
    }
    @Test void eventFailureRollsBackAccountAndProfileAndAllowsTheOriginalCodeToRetry() throws Exception {
        String phone="137"+String.format("%08d",new java.security.SecureRandom().nextInt(100_000_000));
        call("POST","/v1/auth/sms-codes",Map.of("phone",phone,"scene","REGISTRATION"),null,204);
        org.mockito.Mockito.doThrow(new IllegalStateException("test outbox failure")).when(events).registered(org.mockito.ArgumentMatchers.anyLong());
        var body=Map.of("phone",phone,"code","123456","password","TestPass123","confirmPassword","TestPass123");
        call("POST","/v1/auth/registrations",body,null,500);
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM user WHERE phone=?",Integer.class,phone));
        org.mockito.Mockito.doCallRealMethod().when(events).registered(org.mockito.ArgumentMatchers.anyLong());
        call("POST","/v1/auth/registrations",body,null,200);
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM user u JOIN user_profile p ON p.user_id=u.id WHERE u.phone=?",Integer.class,phone));
    }
    void validateRefs(JsonNode root,JsonNode node) {
        if(node.isObject()) for(var entry:node.properties()) {
            if(entry.getKey().equals("$ref")) assertFalse(root.at(entry.getValue().asString().substring(1)).isMissingNode());
            else validateRefs(root,entry.getValue());
        } else if(node.isArray()) node.forEach(child->validateRefs(root,child));
    }
}
