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
class IdentityRuntimeTest extends WechatLoginFixture {
    @Value("${local.server.port}") int port;
    @Autowired JdbcTemplate jdbc;
    @Value("${ray.gateway.forwarding-key}") String forwardingKey;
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

    private String login() throws Exception {
        var response=call("POST","/v1/auth/wechat-sessions",Map.of("code","testCode1234"),null,200);
        return json.readTree(response.body()).at("/data/accessToken").asString();
    }

    private Long testUserId() {
        return jdbc.queryForObject("SELECT user_id FROM user_wechat_identity WHERE openid=?",Long.class,openid);
    }

    @Test void wechatBindingCreatesOnlyOneUserAndRevokesOnlyOneToken() throws Exception {
        String token=login(), second=login();
        assertFalse(token.isBlank());
        assertNotEquals(token,second);
        Long userId=testUserId();
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM user u JOIN user_profile p ON p.user_id=u.id WHERE u.id=? AND u.phone IS NULL",Integer.class,userId));
        assertEquals(1,jdbc.queryForObject("SELECT COUNT(*) FROM event_outbox WHERE aggregate_id=? AND event_type='UserRegistered' AND global_outcome='COMMITTED'",Integer.class,userId.toString()));
        var eventPayload=json.readTree(jdbc.queryForObject("SELECT payload FROM event_outbox WHERE aggregate_id=? AND event_type='UserRegistered'",String.class,userId.toString()));
        assertEquals(Set.of("userId"),eventPayload.propertyNames());
        call("DELETE","/v1/auth/session",null,null,401);
        call("DELETE","/v1/auth/session",null,"not-a-session",401);
        call("DELETE","/v1/auth/session",null,token,204);
        call("DELETE","/v1/auth/session",null,token,401);
        call("GET","/v1/users/me",null,second,200);
        call("DELETE","/v1/auth/session",null,second,204);
    }

    @Test void runtimeOpenApiMatchesDeployedWechatContract() throws Exception {
        var response=call("GET","/v3/api-docs",null,null,200);
        var document=json.readTree(response.body());
        var baseline=json.readTree(Files.readString(Path.of("../docs/openapi/identity-deployed.json")));
        Set<String> ids=new HashSet<>();
        document.path("paths").properties().forEach(path->path.getValue().properties().forEach(method->{
            if(path.getKey().startsWith("/internal/")) return;
            var expected=baseline.path("paths").path(path.getKey()).path(method.getKey());
            assertEquals(expected.path("operationId"),method.getValue().path("operationId"));
            assertEquals(expected.path("security"),method.getValue().path("security"));
            assertEquals(expected.path("responses").propertyNames(),method.getValue().path("responses").propertyNames(),
                    path.getKey()+" "+method.getKey());
            if (path.getKey().equals("/v1/admin/auth/login")) {
                assertTrue(method.getValue().path("security").isEmpty());
                assertTrue(method.getValue().at("/responses/401/content/application~1json/schema/$ref").asString()
                        .endsWith("/ErrorResult"));
            }
            assertTrue(ids.add(method.getValue().path("operationId").asString()));
        }));
        assertEquals(baseline.path("paths").properties().stream()
                .filter(p -> p.getKey().startsWith("/v1/"))
                .mapToInt(p -> p.getValue().size()).sum(),ids.size());
        validateRefs(document,document);
        assertEquals("opaque",document.at("/components/securitySchemes/BearerAuth/bearerFormat").asString());
        call("GET","/doc.html",null,null,200);
        call("GET","/v3/api-docs/swagger-config",null,null,200);
        call("GET","/swagger-ui.html",null,null,404);
        call("GET","/internal/v1/users",null,null,401);
        var target=Path.of("../docs/openapi/identity.json");
        Files.createDirectories(target.getParent()); Files.writeString(target,json.writerWithDefaultPrettyPrinter().writeValueAsString(document)+"\n");
    }
    @Test void signedGatewayAddressRejectsTamperingAndReplay() throws Exception {
        String path="/v1/auth/wechat-sessions";
        String body=json.writeValueAsString(Map.of("code","bad"));
        var signer=new com.roamly.infrastructure.security.GatewayAddressProof(forwardingKey,java.time.Clock.systemUTC());
        String address="203.0.113.10";
        String signature=signer.sign("POST",path,null,address,"signed-request",null);
        var first=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path))
                .header("Content-Type","application/json").header("X-Roamly-Request-Id","signed-request")
                .header(com.roamly.infrastructure.security.GatewayAddressProof.ADDRESS,address)
                .header(com.roamly.infrastructure.security.GatewayAddressProof.PROOF,signature)
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        assertEquals(400,client.send(first,HttpResponse.BodyHandlers.discarding()).statusCode());
        var replay=client.send(first,HttpResponse.BodyHandlers.ofString());
        assertEquals(401,replay.statusCode());
        assertEquals("INVALID_GATEWAY_PROOF",json.readTree(replay.body()).path("code").asString());
        var forged=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path))
            .header("Content-Type","application/json").header("X-Roamly-Request-Id","id")
            .header(com.roamly.infrastructure.security.GatewayAddressProof.ADDRESS,address)
            .header(com.roamly.infrastructure.security.GatewayAddressProof.PROOF,"forged")
            .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        assertEquals("INVALID_GATEWAY_PROOF",json.readTree(client.send(forged,HttpResponse.BodyHandlers.ofString()).body()).path("code").asString());
    }
    @Test void userSummaryAndShanghaiCheckInKeepPublicAndPrivateResponseRules() throws Exception {
        String token=login();
        long userId=testUserId();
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
        String token=login();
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
    @Test void eventFailureRollsBackWechatBindingAndAllowsNewCode() throws Exception {
        org.mockito.Mockito.doThrow(new IllegalStateException("test outbox failure")).when(events).registered(org.mockito.ArgumentMatchers.anyLong());
        call("POST","/v1/auth/wechat-sessions",Map.of("code","testCode5678"),null,500);
        assertEquals(0,jdbc.queryForObject("SELECT COUNT(*) FROM user_wechat_identity WHERE openid=?",Integer.class,openid));
        org.mockito.Mockito.doCallRealMethod().when(events).registered(org.mockito.ArgumentMatchers.anyLong());
        String token=login();
        assertNotNull(testUserId());
        call("DELETE","/v1/auth/session",null,token,204);
    }
    void validateRefs(JsonNode root,JsonNode node) {
        if(node.isObject()) for(var entry:node.properties()) {
            if(entry.getKey().equals("$ref")) assertFalse(root.at(entry.getValue().asString().substring(1)).isMissingNode());
            else validateRefs(root,entry.getValue());
        } else if(node.isArray()) node.forEach(child->validateRefs(root,child));
    }
}
