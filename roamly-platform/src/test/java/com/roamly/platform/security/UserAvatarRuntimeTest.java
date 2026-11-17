package com.roamly.platform.security;

import com.roamly.platform.service.UserAvatarMediaService;

import com.roamly.platform.config.PlatformWebConfiguration;
import com.roamly.platform.config.UserAvatarWebConfiguration;
import com.roamly.platform.controller.internal.InternalUserAvatarController;
import com.roamly.platform.exception.GlobalExceptionHandler;
import com.roamly.platform.repository.InternalRequestNonceRepository;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.roamly.api.platform.UserAvatarBindingCommand;
import com.roamly.api.platform.UserAvatarBindingSnapshot;
import com.roamly.infrastructure.security.ServiceRequestProof;
import java.net.URI;
import java.net.http.*;
import java.security.*;
import java.time.Clock;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.*;
import org.springframework.test.context.*;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(classes=UserAvatarRuntimeTest.Config.class,webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties={"spring.config.name=avatar-runtime-test","ray.storage.enabled=true","spring.cloud.nacos.discovery.enabled=false","springdoc.swagger-ui.enabled=false"})
class UserAvatarRuntimeTest {
    static final KeyPair KEYS=keys();
    static final String OP="11111111-1111-1111-1111-111111111111",TRACE="00-12345678901234567890123456789012-1234567890123456-01";
    @Configuration @EnableAutoConfiguration(exclude=org.springframework.boot.jdbc.autoconfigure.DataSourceAutoConfiguration.class)
    @Import({InternalUserAvatarController.class,InternalUserAvatarFilter.class,UserAvatarWebConfiguration.class,PlatformWebConfiguration.class,GlobalExceptionHandler.class})
    static class Config {
        @Bean InternalRequestNonceRepository nonces() { var mock=mock(InternalRequestNonceRepository.class);when(mock.claim(anyString(),anyString())).thenReturn(true);return mock; }
        @Bean UserAvatarMediaService service() {
            var mock=mock(UserAvatarMediaService.class);when(mock.prepare(any())).thenReturn(new UserAvatarBindingSnapshot(OP,"7","PREPARED","11","/media/user/avatar/7/new.png",null));return mock;
        }
    }
    static KeyPair keys() { try { return KeyPairGenerator.getInstance("Ed25519").generateKeyPair(); } catch(Exception error) { throw new IllegalStateException(error); } }
    @DynamicPropertySource static void properties(DynamicPropertyRegistry properties) {
        properties.add("ray.internal.user-avatar-trusted-keys",()->JsonMapper.builder().build().writeValueAsString(Map.of("avatar-v1",Map.of(
            "caller","roamly-identity","publicKey",Base64.getEncoder().encodeToString(KEYS.getPublic().getEncoded()),"scopes",List.of("platform.media.user-avatar")))));
    }
    @Value("${local.server.port}") int port;
    @org.springframework.beans.factory.annotation.Autowired UserAvatarMediaService service;
    final HttpClient http=HttpClient.newHttpClient();
    HttpResponse<String> call(String path,String body,Map<String,String> headers) throws Exception {
        var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).header("Content-Type","application/json");headers.forEach(request::header);
        return http.send(request.method(body==null?"GET":"POST",body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(body)).build(),HttpResponse.BodyHandlers.ofString());
    }
    Map<String,String> sign(String path,String body,String phase) {
        var headers=new HashMap<String,String>();String requestId="avatar-test-"+UUID.randomUUID();String key=OP+"."+phase;
        var signed=new ServiceRequestProof.Request("roamly-platform","roamly-identity","POST",path,null,requestId,TRACE,null,null,key,body.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        headers.put(ServiceRequestProof.CALLER,"roamly-identity");headers.put(ServiceRequestProof.REQUEST_ID,requestId);headers.put("traceparent",TRACE);headers.put("Idempotency-Key",key);
        headers.put(ServiceRequestProof.TOKEN,ServiceRequestProof.sign(Base64.getEncoder().encodeToString(KEYS.getPrivate().getEncoded()),"avatar-v1",signed,Clock.systemUTC()));return headers;
    }
    @Test void signedBodyReachesControllerButUnsignedAndEncodedAliasesDoNot() throws Exception {
        String body="{\"operationId\":\""+OP+"\",\"ownerUserId\":\"7\",\"mediaId\":\"11\"}";
        assertEquals(401,call(InternalUserAvatarFilter.PREPARE,"{",Map.of()).statusCode());
        assertEquals(401,call("/internal/v1/%75ser-avatar-media/binding-preparations","{",Map.of()).statusCode());
        var headers=sign(InternalUserAvatarFilter.PREPARE,body,"prepare");
        assertEquals(200,call(InternalUserAvatarFilter.PREPARE,body,headers).statusCode());
        assertEquals(401,call(InternalUserAvatarFilter.PREPARE,body+" ",headers).statusCode());
        verify(service).prepare(new UserAvatarBindingCommand(OP,"7","11",null));verifyNoMoreInteractions(service);
    }
    @Test void actualOpenApiHasFourServiceSecuredOperationsAndNoVerifiedAttribute() throws Exception {
        var response=call("/v3/api-docs",null,Map.of());assertEquals(200,response.statusCode());var doc=JsonMapper.builder().build().readTree(response.body());
        for(String path:InternalUserAvatarFilter.PATHS) {
            var operation=doc.path("paths").path(path).path("post");assertFalse(operation.isMissingNode());
            assertEquals("ServiceIdentity",operation.path("security").get(0).propertyNames().iterator().next());
            assertTrue(operation.path("responses").has("409"));assertTrue(operation.path("responses").has("503"));
            assertFalse(operation.toString().contains("verifiedPath"));assertFalse(operation.toString().contains("verified-path"));
        }
        assertEquals(200,call("/doc.html",null,Map.of()).statusCode());assertEquals(404,call("/swagger-ui.html",null,Map.of()).statusCode());
    }
}
