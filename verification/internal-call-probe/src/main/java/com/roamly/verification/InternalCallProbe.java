package com.roamly.verification;

import com.roamly.clients.IdentityClient;
import feign.FeignException;
import java.net.URI;
import java.net.http.*;
import java.security.SecureRandom;
import java.util.*;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.*;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.context.annotation.Bean;
import tools.jackson.databind.json.JsonMapper;

/** 一次性真实内部调用验收进程，无服务器监听，不提供业务成功占位接口。 */
@SpringBootApplication
@EnableFeignClients(clients=IdentityClient.class)
public class InternalCallProbe {
    private final JsonMapper json=JsonMapper.builder().build();
    private final HttpClient http=HttpClient.newBuilder().connectTimeout(java.time.Duration.ofSeconds(3)).build();
    @Value("${ray.verification.gateway-url}") String gateway;
    public static void main(String[] args) {
        try(var app=SpringApplication.run(InternalCallProbe.class,args)) { }
        catch(Exception exception) {
            // Feign errors include token-bearing request headers; never print raw exceptions in this probe.
            LoggerFactory.getLogger(InternalCallProbe.class).error("[内部验收] 调用未通过，异常类型={}",exception.getClass().getSimpleName());
            System.exit(1);
        }
    }
    /** 经公开网关注册真实账号，再经Nacos/Feign校验内部身份、最小字段和注销。 */
    @Bean ApplicationRunner verify(IdentityClient identity) {
        return args->{
            String phone="139"+String.format("%08d",new SecureRandom().nextInt(100_000_000));
            request("POST","/api/v1/auth/sms-codes",Map.of("phone",phone,"scene","REGISTRATION"),null,204);
            String token=json.readTree(request("POST","/api/v1/auth/registrations",Map.of("phone",phone,"code","123456",
                "password","Internal123","confirmPassword","Internal123"),null,200)).at("/data/accessToken").asString();
            String requestId=UUID.randomUUID().toString();
            String trace="00-"+UUID.randomUUID().toString().replace("-","")+"-1234567890123456-01";
            var session=identity.session("Bearer "+token,requestId,trace);
            if(!session.id().matches("[1-9][0-9]*")) throw new IllegalStateException("User ID contract failed");
            if(!session.equals(identity.summary(session.id(),requestId,trace))) throw new IllegalStateException("Authoritative summary mismatch");
            request("GET","/internal/v1/consumers/session",null,token,404);
            request("GET","/api/internal/v1/consumers/session",null,token,404);
            request("DELETE","/api/v1/auth/session",null,token,204);
            try { identity.session("Bearer "+token,requestId,trace);throw new IllegalStateException("Revoked token accepted"); }
            catch(FeignException exception) { if(exception.status()!=401) throw new IllegalStateException("Unexpected revoked status"); }
            try { identity.summary("9223372036854775807",requestId,trace);throw new IllegalStateException("Missing account accepted"); }
            catch(FeignException exception) { if(exception.status()!=404) throw new IllegalStateException("Unexpected missing status"); }
            LoggerFactory.getLogger(InternalCallProbe.class).warn("[内部验收] PASS: Nacos/Feign服务签名、最小摘要、注销即时失效及Gateway拒绝internal");
        };
    }
    private String request(String method,String path,Object body,String token,int expected) throws Exception {
        var builder=HttpRequest.newBuilder(URI.create(gateway+path)).timeout(java.time.Duration.ofSeconds(10))
            .header("Content-Type","application/json");
        if(token!=null) builder.header("Authorization","Bearer "+token);
        var response=http.send(builder.method(method,body==null ? HttpRequest.BodyPublishers.noBody():
            HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build(),HttpResponse.BodyHandlers.ofString());
        if(response.statusCode()!=expected) throw new IllegalStateException("HTTP status mismatch at "+path);
        return response.body();
    }
}
