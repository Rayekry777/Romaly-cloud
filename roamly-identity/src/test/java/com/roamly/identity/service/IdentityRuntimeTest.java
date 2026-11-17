package com.roamly.identity.service;

import com.roamly.identity.event.OutboxConsumerRegistrationEvents;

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
    @Value("${ray.gateway.forwarding-key}") String forwardingKey;
    @Autowired org.springframework.data.redis.core.StringRedisTemplate redis;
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
            if(path.getKey().startsWith("/internal/")) return;
            var expected=baseline.path("paths").path(path.getKey()).path(method.getKey());
            assertEquals(expected.path("operationId"),method.getValue().path("operationId"));
            assertEquals(expected.path("security"),method.getValue().path("security"));
            if(path.getKey().startsWith("/v1/auth/")) {
                var actualResponses=method.getValue().path("responses").propertyNames();
                var expectedResponses=expected.path("responses").propertyNames();
                assertTrue(actualResponses.containsAll(expectedResponses), path.getKey()+" "+method.getKey()+" actual="+actualResponses+" expected="+expectedResponses);
                var allowed = new java.util.HashSet<String>(expectedResponses);
                allowed.add("404");
                assertTrue(actualResponses.equals(expectedResponses)||
                    actualResponses.equals(new java.util.HashSet<String>(expectedResponses) {{ add("404"); }}) ||
                    actualResponses.equals(allowed));
            } else if(path.getKey().startsWith("/v1/users/me/phone") || path.getKey().startsWith("/v1/users/me/password")) {
                assertTrue(expected.path("responses").has("200"),"Record the original documentation discrepancy");
                assertTrue(method.getValue().path("responses").has("204"));
                assertFalse(method.getValue().path("responses").has("200"));
                assertTrue(method.getValue().path("responses").has("401"));
                assertTrue(method.getValue().path("responses").has("404"));
            } else if(path.getKey().startsWith("/v1/users/")) {
                assertTrue(method.getValue().path("responses").has("200") || method.getValue().path("responses").has("204"));
            } else {
                var actualResponses=method.getValue().path("responses").propertyNames();
                var expectedResponses=expected.path("responses").propertyNames();
                assertTrue(actualResponses.containsAll(expectedResponses), path.getKey()+" "+method.getKey()+" actual="+actualResponses+" expected="+expectedResponses);
                var allowed = new java.util.HashSet<String>(expectedResponses);
                if (path.getKey().startsWith("/v1/admin/")) {
                    allowed.addAll(java.util.Set.of("403", "409", "429"));
                }
                allowed.add("404");
                assertTrue(allowed.containsAll(actualResponses), path.getKey()+" "+method.getKey()
                    +" unexpected responses="+actualResponses+" allowed="+allowed);
                if (path.getKey().equals("/v1/admin/auth/login")) {
                    assertTrue(method.getValue().path("responses").has("401"));
                    assertTrue(method.getValue().path("security").isEmpty(), "Login accepts credentials without a prior session");
                    assertTrue(method.getValue().at("/responses/401/content/application~1json/schema/$ref").asString()
                        .endsWith("/ErrorResult"));
                }
            }
            assertTrue(ids.add(method.getValue().path("operationId").asString()));
        }));
        assertEquals(30,ids.size());
        validateRefs(document,document);
        assertEquals("opaque",document.at("/components/securitySchemes/BearerAuth/bearerFormat").asString());
        call("GET","/doc.html",null,null,200);
        call("GET","/v3/api-docs/swagger-config",null,null,200);
        call("GET","/swagger-ui.html",null,null,404);
        call("GET","/internal/v1/users",null,null,401);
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
    @Test void signedGatewayAddressPreservesLoginWindowsAndRejectsTamperingAndReplay() throws Exception {
        String phone="132"+String.format("%08d",new java.security.SecureRandom().nextInt(100_000_000));
        String path="/v1/auth/password-sessions";
        String body=json.writeValueAsString(Map.of("phone",phone,"password","Incorrect123"));
        var signer=new com.roamly.infrastructure.security.GatewayAddressProof(forwardingKey,java.time.Clock.systemUTC());
        String address="203.0.113.10";
        String key="roamly:consumer:password-failure:"+cn.hutool.crypto.digest.DigestUtil.sha256Hex(phone+"|"+address).substring(0,32);
        HttpRequest first=null;
        for(int i=0;i<5;i++) {
            String signature=signer.sign("POST",path,null,address,"signed-request",null);
            var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path))
                .header("Content-Type","application/json").header("X-Roamly-Request-Id","signed-request")
                .header(com.roamly.infrastructure.security.GatewayAddressProof.ADDRESS,address)
                .header(com.roamly.infrastructure.security.GatewayAddressProof.PROOF,signature)
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
            if(first==null) first=request;
            assertEquals(i==4 ? 429:401,client.send(request,HttpResponse.BodyHandlers.ofString()).statusCode());
        }
        assertEquals("5",redis.opsForValue().get(key));
        var replay=client.send(first,HttpResponse.BodyHandlers.ofString());
        assertEquals(401,replay.statusCode());
        assertEquals("INVALID_GATEWAY_PROOF",json.readTree(replay.body()).path("code").asString());
        String different="203.0.113.11";
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path))
            .header("Content-Type","application/json").header("X-Roamly-Request-Id","different-request")
            .header(com.roamly.infrastructure.security.GatewayAddressProof.ADDRESS,different)
            .header(com.roamly.infrastructure.security.GatewayAddressProof.PROOF,signer.sign("POST",path,null,different,"different-request",null))
            .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        assertEquals("AUTHENTICATION_FAILED",json.readTree(client.send(request,HttpResponse.BodyHandlers.ofString()).body()).path("code").asString());
        var forged=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path))
            .header("Content-Type","application/json").header("X-Roamly-Request-Id","id")
            .header(com.roamly.infrastructure.security.GatewayAddressProof.ADDRESS,address)
            .header(com.roamly.infrastructure.security.GatewayAddressProof.PROOF,"forged")
            .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        assertEquals("INVALID_GATEWAY_PROOF",json.readTree(client.send(forged,HttpResponse.BodyHandlers.ofString()).body()).path("code").asString());
        // No signed gateway metadata means direct TCP identity; arbitrary XFF never selects the failed-login key.
        var direct=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path))
            .header("Content-Type","application/json").header("X-Forwarded-For",address)
            .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        assertEquals("AUTHENTICATION_FAILED",json.readTree(client.send(direct,HttpResponse.BodyHandlers.ofString()).body()).path("code").asString());
        assertEquals("5",redis.opsForValue().get(key));
    }
    @Test void userSummaryAndShanghaiCheckInKeepPublicAndPrivateResponseRules() throws Exception {
        String phone="138"+String.format("%08d",new java.security.SecureRandom().nextInt(100_000_000));
        call("POST","/v1/auth/sms-codes",Map.of("phone",phone,"scene","REGISTRATION"),null,204);
        var registration=call("POST","/v1/auth/registrations",Map.of("phone",phone,"code","123456",
            "password","UserSummary123","confirmPassword","UserSummary123"),null,200);
        String token=json.readTree(registration.body()).at("/data/accessToken").asString();
        long userId=jdbc.queryForObject("SELECT id FROM user WHERE phone=?",Long.class,phone);
        var me=json.readTree(call("GET","/v1/users/me",null,token,200).body());
        assertEquals(Long.toString(userId),me.at("/data/id").asString());
        assertEquals(Set.of("id","nickName","icon"),me.at("/data").propertyNames());
        var publicSummary=json.readTree(call("GET","/v1/users/"+userId,null,null,200).body());
        assertEquals(Long.toString(userId),publicSummary.at("/data/id").asString());
        call("PUT","/v1/users/me/check-ins/today",null,token,204);
        call("PUT","/v1/users/me/check-ins/today",null,token,204);
        assertTrue(json.readTree(call("GET","/v1/users/me/check-ins/streak",null,token,200).body()).at("/data/days").asInt()>=1);
    }
    @Test void privateProfileAndNicknameKeepOwnTableRulesAndDailyLimit() throws Exception {
        String phone="136"+String.format("%08d",new java.security.SecureRandom().nextInt(100_000_000));
        call("POST","/v1/auth/sms-codes",Map.of("phone",phone,"scene","REGISTRATION"),null,204);
        String token=json.readTree(call("POST","/v1/auth/registrations",Map.of("phone",phone,"code","123456",
            "password","Profile123","confirmPassword","Profile123"),null,200).body()).at("/data/accessToken").asString();
        var before=json.readTree(call("GET","/v1/users/me/profile",null,token,200).body());
        assertEquals("UNDISCLOSED",before.at("/data/gender").asString());
        call("PUT","/v1/users/me/profile",Map.of("gender","FEMALE","birthday","1990-01-01"),token,200);
        var changed=json.readTree(call("GET","/v1/users/me/profile",null,token,200).body());
        assertEquals("FEMALE",changed.at("/data/gender").asString());
        call("PUT","/v1/users/me/profile",Map.of("gender","MALE","birthday","2999-01-01"),token,400);
        call("PUT","/v1/users/me/nickname",Map.of("nickName","新昵称"),token,200);
        var limited=call("PUT","/v1/users/me/nickname",Map.of("nickName","再次昵称"),token,429);
        assertEquals("NICKNAME_CHANGE_LIMITED",json.readTree(limited.body()).path("code").asString());
    }
    @Test void adminLoginDomainIsSeparateAndSupportsCurrentLogoutAndPasswordChange() throws Exception {
        String username="admin-runtime-"+System.nanoTime();
        jdbc.update("INSERT INTO admin_user (username,password_hash,display_name,role,status,force_password_change,version) VALUES (?,?,?,?,?,?,?)",
            username,"$2a$10$G6hLqHvzx2zpA.jIIqth4eDd.A3zafy5cFx8SflOvSl4vRKcaktxO","运行时管理员","PLATFORM_ADMIN","ACTIVE",0,0);
        var login=json.readTree(call("POST","/v1/admin/auth/login",Map.of("username",username,"password","Roamly123"),null,200).body());
        String token=login.at("/data/token").asString();
        assertFalse(token.isBlank());
        var me=json.readTree(call("GET","/v1/admin/auth/me",null,token,200).body());
        assertEquals(username,me.at("/data/username").asString());
        assertEquals("PLATFORM_ADMIN",me.at("/data/role").asString());
        assertEquals(401,client.send(HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/v1/users/me"))
            .header("Authorization","Bearer "+token).GET().build(),HttpResponse.BodyHandlers.ofString()).statusCode());
        call("POST","/v1/admin/auth/logout",null,token,204);
        call("GET","/v1/admin/auth/me",null,token,401);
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
