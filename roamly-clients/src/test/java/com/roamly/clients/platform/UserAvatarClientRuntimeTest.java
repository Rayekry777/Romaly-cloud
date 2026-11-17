package com.roamly.clients.platform;

import static org.junit.jupiter.api.Assertions.*;
import com.roamly.api.platform.UserAvatarBindingCommand;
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

@SpringBootTest(classes=UserAvatarClientRuntimeTest.Config.class,webEnvironment=SpringBootTest.WebEnvironment.NONE)
class UserAvatarClientRuntimeTest {
    @Configuration @EnableAutoConfiguration @EnableFeignClients(clients=UserAvatarMediaClient.class) static class Config {}
    static final KeyPair KEYS=keys();static final HttpServer SERVER=server();
    static final String OP="11111111-1111-1111-1111-111111111111",TRACE="00-12345678901234567890123456789012-1234567890123456-01";
    @Autowired UserAvatarMediaClient client;
    static KeyPair keys() { try { return KeyPairGenerator.getInstance("Ed25519").generateKeyPair(); } catch(Exception error) { throw new IllegalStateException(error); } }
    static HttpServer server() {
        try {
            var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
            server.createContext("/",exchange->{
                try {
                    String path=exchange.getRequestURI().getRawPath();var headers=exchange.getRequestHeaders();byte[] body=exchange.getRequestBody().readAllBytes();
                    var signed=new ServiceRequestProof.Request("roamly-platform","roamly-identity","POST",path,null,
                        headers.getFirst(ServiceRequestProof.REQUEST_ID),headers.getFirst("traceparent"),null,null,headers.getFirst("Idempotency-Key"),body);
                    boolean snapshot=path.endsWith("snapshots");String key=headers.getFirst("Idempotency-Key");
                    boolean valid="POST".equals(exchange.getRequestMethod())&&headers.getFirst("Authorization")==null&&headers.getFirst("TX_XID")==null
                        &&(snapshot?key==null:key!=null)&&ServiceRequestProof.verify(headers.getFirst(ServiceRequestProof.TOKEN),KEYS.getPublic(),signed,Clock.systemUTC())!=null;
                    String state=path.endsWith("commits")?"COMMITTED":path.endsWith("rollbacks")?"ROLLED_BACK":"PREPARED";
                    String response="{\"operationId\":\""+OP+"\",\"ownerUserId\":\"9007199254740993\",\"state\":\""+state+"\",\"mediaId\":\"11\",\"storagePath\":\"/media/user/avatar/9007199254740993/a.png\"}";
                    byte[] bytes=response.getBytes(java.nio.charset.StandardCharsets.UTF_8);exchange.getResponseHeaders().set("Content-Type","application/json");exchange.sendResponseHeaders(valid?200:401,bytes.length);exchange.getResponseBody().write(bytes);
                } finally { exchange.close(); }
            });server.start();return server;
        } catch(Exception error) { throw new IllegalStateException(error); }
    }
    @DynamicPropertySource static void properties(DynamicPropertyRegistry properties) {
        properties.add("ray.platform.user-avatar-url",()->"http://127.0.0.1:"+SERVER.getAddress().getPort());
        properties.add("ray.internal.user-avatar.key-id",()->"avatar-v1");properties.add("ray.internal.user-avatar.private-key",()->Base64.getEncoder().encodeToString(KEYS.getPrivate().getEncoded()));
    }
    @AfterAll static void stop() { SERVER.stop(0); }
    @Test void actualFeignSignsFourBodiesAndKeepsLongIdsAsStrings() {
        var command=new UserAvatarBindingCommand(OP,"9007199254740993","11",null);
        assertEquals("PREPARED",client.prepare(command,OP+".prepare","prepare",TRACE).state());
        assertEquals("COMMITTED",client.commit(command,OP+".commit","commit",TRACE).state());
        assertEquals("ROLLED_BACK",client.rollback(command,OP+".rollback","rollback",TRACE).state());
        assertEquals("9007199254740993",client.snapshot(command,"snapshot",TRACE).ownerUserId());
    }
    @Test void dedicatedSignerRejectsOtherMediaScopesAndExternalContexts() {
        var signer=new UserAvatarMediaClientConfiguration().userAvatarSigner("avatar-v1",Base64.getEncoder().encodeToString(KEYS.getPrivate().getEncoded()));
        for(String variant:List.of("Authorization","TX_XID","method","path","query","missing-key","duplicate")) {
            var template=new feign.RequestTemplate();template.method(variant.equals("method")?"GET":"POST");
            template.uri(variant.equals("path")?"/internal/v1/review-media/binding-preparations":UserAvatarMediaClientConfiguration.PREFIX+"preparations");
            template.body("{}");template.header(ServiceRequestProof.REQUEST_ID,"request");template.header("traceparent",TRACE);
            if(!variant.equals("missing-key")) template.header("Idempotency-Key",OP+".prepare");
            if(variant.equals("query")) template.query("x","1");
            if(variant.equals("duplicate")) template.header("traceparent",TRACE,"other");
            if(variant.equals("Authorization")||variant.equals("TX_XID")) template.header(variant,"forbidden");
            assertThrows(IllegalArgumentException.class,()->signer.apply(template),variant);
        }
    }
}
