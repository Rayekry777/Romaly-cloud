package com.roamly.clients.identity;

import com.roamly.clients.content.ContentUserProfileClient;
import com.roamly.clients.content.ContentUserProfileClientConfiguration;
import com.roamly.clients.merchant.MerchantProfileCityClient;
import com.roamly.clients.merchant.MerchantProfileCityClientConfiguration;

import static org.junit.jupiter.api.Assertions.*;
import com.roamly.infrastructure.security.ServiceRequestProof;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.security.*;
import java.time.Clock;
import java.util.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.context.annotation.Configuration;
import org.springframework.test.context.*;

@SpringBootTest(classes=IdentityProfileClientsRuntimeTest.Config.class,webEnvironment=SpringBootTest.WebEnvironment.NONE)
class IdentityProfileClientsRuntimeTest {
    @Configuration @EnableAutoConfiguration @EnableFeignClients(clients={ContentUserProfileClient.class,MerchantProfileCityClient.class}) static class Config {}
    static final KeyPair KEYS=keys(); static final HttpServer SERVER=server();
    static final String TRACE="00-12345678901234567890123456789012-1234567890123456-01";
    @Autowired ContentUserProfileClient content; @Autowired MerchantProfileCityClient merchant;
    static KeyPair keys() { try { return KeyPairGenerator.getInstance("Ed25519").generateKeyPair(); } catch(Exception e) { throw new IllegalStateException(e); } }
    static HttpServer server() {
        try {
            var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
            server.createContext("/",exchange->{
                try {
                    var h=exchange.getRequestHeaders(); String path=exchange.getRequestURI().getRawPath(); boolean counts=path.contains("profile-counts");
                    var signed=new ServiceRequestProof.Request(counts?"roamly-content":"roamly-merchant","roamly-identity","GET",path,null,
                        h.getFirst(ServiceRequestProof.REQUEST_ID),h.getFirst("traceparent"),null,null,null,null);
                    boolean valid=exchange.getRequestMethod().equals("GET") && exchange.getRequestURI().getRawQuery()==null
                        && exchange.getRequestBody().readAllBytes().length==0 && h.getFirst("Authorization")==null && h.getFirst("TX_XID")==null
                        && h.getFirst("Idempotency-Key")==null && ServiceRequestProof.verify(h.getFirst(ServiceRequestProof.TOKEN),KEYS.getPublic(),signed,Clock.systemUTC())!=null;
                    String body=counts ? ("missing".equals(h.getFirst(ServiceRequestProof.REQUEST_ID)) ? "{\"userId\":\"9007199254740993\",\"fans\":0,\"postCount\":0}"
                        : "{\"userId\":\"9007199254740993\",\"followee\":2,\"fans\":3,\"postCount\":4}") : "{\"code\":\"Ab_9-x\"}";
                    byte[] response=body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type","application/json"); exchange.sendResponseHeaders(valid?200:401,response.length); exchange.getResponseBody().write(response);
                } finally { exchange.close(); }
            }); server.start(); return server;
        } catch(Exception e) { throw new IllegalStateException(e); }
    }
    @DynamicPropertySource static void properties(DynamicPropertyRegistry registry) {
        for (String name:List.of("contentUserProfileClient","merchantProfileCityClient")) registry.add("spring.cloud.openfeign.client.config."+name+".url",()->"http://127.0.0.1:"+SERVER.getAddress().getPort());
        for (String prefix:List.of("profile-counts","profile-city")) {
            registry.add("ray.internal."+prefix+".caller",()->"roamly-identity"); registry.add("ray.internal."+prefix+".key-id",()->"read-v1");
            registry.add("ray.internal."+prefix+".private-key",()->Base64.getEncoder().encodeToString(KEYS.getPrivate().getEncoded()));
        }
    }
    @AfterAll static void stop() { SERVER.stop(0); }
    @Test void realFeignSignaturesDecodeMinimalCountsAndSixteenCharacterCityContract() {
        var counts=content.read("9007199254740993","counts",TRACE); assertEquals("9007199254740993",counts.userId()); assertEquals(2L,counts.followee()); assertEquals(4L,counts.postCount());
        assertEquals("Ab_9-x",merchant.read("Ab_9-x","city",TRACE).code());
    }
    @Test void missingCountsDoNotBecomeZero() { assertThrows(feign.FeignException.class,()->content.read("9007199254740993","missing",TRACE)); }
    @Test void signersRejectContextPathMethodAndBodyAndDoNotUseAuditFallback() {
        var key=Base64.getEncoder().encodeToString(KEYS.getPrivate().getEncoded());
        var signers=List.of(new ContentUserProfileClientConfiguration().contentUserProfileSigner("roamly-identity","read-v1",key),
            new MerchantProfileCityClientConfiguration().merchantProfileCitySigner("roamly-identity","read-v1",key));
        var paths=List.of("/internal/v1/users/1/profile-counts","/internal/v1/cities/Ab_9-x/profile-availability");
        for(int i=0;i<signers.size();i++) for(String variant:List.of("Authorization","TX_XID","Idempotency-Key","body","query","method","path","duplicate")) {
            var template=new feign.RequestTemplate(); template.method(variant.equals("method")?"POST":"GET"); template.uri(variant.equals("path")?"/internal/v1/unknown":paths.get(i));
            template.header(ServiceRequestProof.REQUEST_ID,"read"); template.header("traceparent",TRACE);
            switch(variant) { case "body" -> template.body("{}"); case "query" -> template.query("x","1"); case "duplicate" -> template.header("traceparent",TRACE,"other");
                case "path","method" -> {} default -> template.header(variant,"unexpected"); }
            var signer=signers.get(i); assertThrows(IllegalArgumentException.class,()->signer.apply(template),variant);
        }
        var unconfigured=new ContentUserProfileClientConfiguration().contentUserProfileSigner("roamly-identity","","");
        var template=new feign.RequestTemplate();template.method("GET");template.uri(paths.getFirst());template.header(ServiceRequestProof.REQUEST_ID,"read");template.header("traceparent",TRACE);
        assertThrows(IllegalArgumentException.class,()->unconfigured.apply(template));
    }
}
