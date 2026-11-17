package com.roamly.identity.service;

import static org.junit.jupiter.api.Assertions.*;
import com.roamly.infrastructure.security.ServiceRequestProof;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.security.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.json.JsonMapper;

/** 服务身份与真实会话分离验证，数据库和Redis使用专属VM环境。 */
@EnabledIfEnvironmentVariable(named="RUN_IDENTITY_INTEGRATION",matches="true")
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT)
class IdentityInternalRuntimeTest {
    static final JsonMapper JSON=JsonMapper.builder().build();
    static final KeyPair PAIR=pair();
    static final String PRIVATE=Base64.getEncoder().encodeToString(PAIR.getPrivate().getEncoded());
    static final String TRACE="00-12345678901234567890123456789012-1234567890123456-01";
    @Value("${local.server.port}") int port;
    final HttpClient http=HttpClient.newHttpClient();
    static KeyPair pair() { try { return KeyPairGenerator.getInstance("Ed25519").generateKeyPair(); } catch(Exception e) { throw new IllegalStateException(e); } }
    @DynamicPropertySource static void trust(DynamicPropertyRegistry registry) {
        registry.add("ray.internal.trusted-keys",()->JSON.writeValueAsString(Map.of(
            "full",Map.of("caller","roamly-verification","publicKey",Base64.getEncoder().encodeToString(PAIR.getPublic().getEncoded()),
                "scopes",List.of("identity.consumer.verify","identity.consumer.summary")),
            "limited",Map.of("caller","roamly-limited","publicKey",Base64.getEncoder().encodeToString(PAIR.getPublic().getEncoded()),
                "scopes",List.of("identity.consumer.summary")))));
    }
    HttpRequest signed(String path,String bearer,String key,String caller,Clock clock) {
        String authorization=bearer==null ? null:"Bearer "+bearer;
        String proof=ServiceRequestProof.sign(PRIVATE,key,new ServiceRequestProof.Request("roamly-identity",caller,"GET",path,
            null,"internal-test",TRACE,authorization,null,null,null),clock);
        var builder=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path))
            .header(ServiceRequestProof.TOKEN,proof).header(ServiceRequestProof.CALLER,caller)
            .header(ServiceRequestProof.REQUEST_ID,"internal-test").header("traceparent",TRACE);
        if(authorization!=null) builder.header("Authorization",authorization);
        return builder.build();
    }
    HttpResponse<String> call(HttpRequest request,int expected) throws Exception {
        var result=http.send(request,HttpResponse.BodyHandlers.ofString());assertEquals(expected,result.statusCode(),request.uri().getPath());return result;
    }
    HttpResponse<String> publicCall(String method,String path,Object body,String token,int status) throws Exception {
        var builder=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+path)).header("Content-Type","application/json");
        if(token!=null) builder.header("Authorization","Bearer "+token);
        return call(builder.method(method,body==null ? HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body))).build(),status);
    }
    @Test void onlyTrustedScopedServiceCanReadSessionAndRevocationIsImmediate() throws Exception {
        String phone="130"+String.format("%08d",new SecureRandom().nextInt(100_000_000));
        publicCall("POST","/v1/auth/sms-codes",Map.of("phone",phone,"scene","REGISTRATION"),null,204);
        String token=JSON.readTree(publicCall("POST","/v1/auth/registrations",Map.of("phone",phone,"code","123456",
            "password","Internal123","confirmPassword","Internal123"),null,200).body()).at("/data/accessToken").asString();
        String path="/internal/v1/consumers/session";
        publicCall("GET",path,null,token,401);
        call(signed(path,token,"full","roamly-impostor",Clock.systemUTC()),401);
        call(signed(path,token,"limited","roamly-limited",Clock.systemUTC()),403);
        call(signed(path,token,"full","roamly-verification",Clock.offset(Clock.systemUTC(),Duration.ofMinutes(-2))),401);
        var request=signed(path,token,"full","roamly-verification",Clock.systemUTC());
        var response=call(request,200);var result=JSON.readTree(response.body());
        assertEquals(Set.of("id","nickName","icon"),result.propertyNames());
        assertTrue(result.path("id").isString());
        assertEquals(TRACE,response.headers().firstValue("traceparent").orElseThrow());
        assertEquals("internal-test",response.headers().firstValue(ServiceRequestProof.REQUEST_ID).orElseThrow());
        assertEquals("SERVICE_REQUEST_REPLAYED",JSON.readTree(call(request,401).body()).path("code").asString());
        call(signed("/internal/v1/consumers/"+result.path("id").asString(),null,"limited","roamly-limited",Clock.systemUTC()),200);
        call(signed("/internal/v1/consumers/9223372036854775807",null,"full","roamly-verification",Clock.systemUTC()),404);
        call(signed(path,"not-consumer-session","full","roamly-verification",Clock.systemUTC()),401);
        publicCall("DELETE","/v1/auth/session",null,token,204);
        assertEquals("UNAUTHORIZED",JSON.readTree(call(signed(path,token,"full","roamly-verification",Clock.systemUTC()),401).body()).path("code").asString());
    }
    @Test void runtimeDocumentationRequiresBothIdentitiesAndContainsNoSecretFields() throws Exception {
        var doc=JSON.readTree(publicCall("GET","/v3/api-docs",null,null,200).body());
        var operation=doc.path("paths").path("/internal/v1/consumers/session").path("get");
        assertEquals(1,operation.path("security").size());
        assertEquals(Set.of("ServiceIdentity","BearerAuth"),operation.path("security").get(0).propertyNames());
        assertEquals(Set.of("id","nickName","icon"),doc.at("/components/schemas/ConsumerSummary/properties").propertyNames());
        Files.writeString(Path.of("../docs/openapi/identity-internal-runtime.json"),JSON.writerWithDefaultPrettyPrinter().writeValueAsString(doc)+"\n");
    }
}
