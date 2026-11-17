package com.roamly.verification;

import com.roamly.clients.identity.IdentityClient;
import com.roamly.clients.platform.PlatformAuditClient;
import com.roamly.clients.merchant.MerchantClient;
import com.roamly.api.platform.AuditAppendCommand;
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
@EnableFeignClients(clients={IdentityClient.class,PlatformAuditClient.class,MerchantClient.class})
public class InternalCallProbe {
    private final JsonMapper json=JsonMapper.builder().build();
    private final HttpClient http=HttpClient.newBuilder().connectTimeout(java.time.Duration.ofSeconds(3)).build();
    @Value("${ray.verification.gateway-url}") String gateway;
    @Value("${ray.verification.mode:consumer}") String mode;
    @Value("${ray.verification.admin-token:}") String adminToken;
    @Value("${ray.verification.finance-token:}") String financeToken;
    @Value("${ray.verification.forced-token:}") String forcedToken;
    @Value("${ray.verification.disabled-token:}") String disabledToken;
    @Value("${ray.verification.admin-id:}") String adminId;
    public static void main(String[] args) {
        try(var app=SpringApplication.run(InternalCallProbe.class,args)) { }
        catch(Exception exception) {
            // Feign errors include token-bearing request headers; never print raw exceptions in this probe.
            LoggerFactory.getLogger(InternalCallProbe.class).error("[内部验收] 调用未通过，异常类型={}",exception.getClass().getSimpleName());
            System.exit(1);
        }
    }
    /** 经公开网关注册真实账号，再经Nacos/Feign校验内部身份、最小字段和注销。 */
    @Bean ApplicationRunner verify(IdentityClient identity,PlatformAuditClient audit,MerchantClient merchant) {
        return args->{
          try {
            if (mode.equals("audit")) { verifyAudit(audit); return; }
            if (mode.equals("admin")) { verifyAdmin(identity); return; }
            if (mode.equals("admin-summary")) { verifyAdminSummary(identity); return; }
            if (mode.equals("merchant")) { verifyMerchant(merchant); return; }
            if (!mode.equals("consumer")) throw new IllegalStateException("Unknown verification mode");
            String phone="139"+String.format("%08d",new SecureRandom().nextInt(100_000_000));
            request("POST","/api/v1/auth/sms-codes",Map.of("phone",phone,"scene","REGISTRATION"),null,204);
            String token=json.readTree(request("POST","/api/v1/auth/registrations",Map.of("phone",phone,"code","123456",
                "password","Internal123","confirmPassword","Internal123"),null,200)).at("/data/accessToken").asString();
            String requestId=UUID.randomUUID().toString();
            String trace="00-"+UUID.randomUUID().toString().replace("-","")+"-1234567890123456-01";
            var session=identity.session("Bearer "+token,requestId,trace);
            denied(()->identity.adminSession("Bearer "+token,"AUDIT_READ",requestId,trace),403,"SERVICE_SCOPE_DENIED");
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
          } catch (FeignException exception) {
            // Spring logs runner failures before main catches them; discard request-bearing causes here.
            throw new IllegalStateException("Internal verification failed with HTTP " + exception.status());
          }
        };
    }
    private void verifyMerchant(MerchantClient merchant) throws Exception {
        String phone="138"+String.format("%08d",new SecureRandom().nextInt(100_000_000));
        request("POST","/api/v1/merchant/auth/sms-codes",Map.of("phone",phone,"scene","REGISTRATION"),null,204);
        String token=json.readTree(request("POST","/api/v1/merchant/auth/registrations",Map.of("phone",phone,
            "code","123456","password","Internal123","confirmPassword","Internal123"),null,200))
            .at("/data/accessToken").asString();
        String requestId=UUID.randomUUID().toString();
        String trace="00-"+UUID.randomUUID().toString().replace("-","")+"-1234567890123456-01";
        var authority=merchant.session("Bearer "+token,requestId,trace);
        if(!authority.id().matches("[1-9][0-9]*") || !authority.role().equals("VISITOR")
                || !authority.status().equals("NOT_APPLIED") || authority.shopId()!=null
                || !authority.permissions().equals(List.of("merchant:profile:read","merchant:onboarding:write")))
            throw new IllegalStateException("Merchant authority mismatch");
        request("GET","/internal/v1/merchants/session",null,token,404);
        request("GET","/api/internal/v1/merchants/session",null,token,404);
        request("POST","/api/v1/merchant/auth/logout",null,token,204);
        denied(()->merchant.session("Bearer "+token,requestId,trace),401,"UNAUTHORIZED");
        LoggerFactory.getLogger(InternalCallProbe.class).warn("[内部验收] PASS: 商户Nacos/Feign最小权限、注销即时失效及Gateway隔离");
    }
    private void verifyAudit(PlatformAuditClient audit) throws Exception {
        String key=UUID.randomUUID().toString(),requestId=UUID.randomUUID().toString();
        String trace="00-"+UUID.randomUUID().toString().replace("-","")+"-1234567890123456-01";
        var command=new AuditAppendCommand("ADMIN",null,"ADMIN_LOGIN","ADMIN_USER",key,"FAILED","内部调用验收",requestId);
        var receipt=audit.append(key,command,requestId,trace);
        if(!receipt.auditId().matches("[1-9][0-9]*") || !receipt.equals(audit.append(key,command,requestId,trace)))
            throw new IllegalStateException("Audit idempotent receipt differs");
        denied(()->audit.append(key,new AuditAppendCommand("ADMIN",null,"ADMIN_LOGIN","ADMIN_USER",key,"FAILED","不同内容",requestId),requestId,trace),409,"AUDIT_IDEMPOTENCY_CONFLICT");
        request("POST","/internal/v1/audit-logs",Map.of(),null,404);
        request("POST","/api/internal/v1/audit-logs",Map.of(),null,404);
        LoggerFactory.getLogger(InternalCallProbe.class).warn("[内部验收] PASS: 审计Nacos/Feign追加、稳定回执、幂等冲突与Gateway隔离");
    }
    private void verifyAdmin(IdentityClient identity) throws Exception {
        if (List.of(adminToken,financeToken,forcedToken,disabledToken).stream().anyMatch(String::isBlank))
            throw new IllegalStateException("Missing administrator verification fixture");
        String requestId=UUID.randomUUID().toString();
        String trace="00-"+UUID.randomUUID().toString().replace("-","")+"-1234567890123456-01";
        var admin=identity.adminSession("Bearer "+adminToken,"AUDIT_READ",requestId,trace);
        if(!admin.id().matches("[1-9][0-9]*") || !admin.role().equals("PLATFORM_ADMIN")
                || !admin.permissions().contains("AUDIT_READ")) throw new IllegalStateException("Admin authority mismatch");
        denied(()->identity.adminSession("Bearer "+financeToken,"AUDIT_READ",requestId,trace),403,"ADMIN_FORBIDDEN");
        var finance=identity.adminSession("Bearer "+financeToken,"TRADE_READ",requestId,trace);
        if(!finance.role().equals("FINANCE")) throw new IllegalStateException("Finance authority mismatch");
        denied(()->identity.adminSession("Bearer "+forcedToken,"AUDIT_READ",requestId,trace),403,"PASSWORD_CHANGE_REQUIRED");
        denied(()->identity.adminSession("Bearer "+disabledToken,"AUDIT_READ",requestId,trace),401,"UNAUTHORIZED");
        denied(()->identity.session("Bearer "+adminToken,requestId,trace),403,"SERVICE_SCOPE_DENIED");
        request("GET","/internal/v1/admins/session?permission=AUDIT_READ",null,adminToken,404);
        request("GET","/api/internal/v1/admins/session?permission=AUDIT_READ",null,adminToken,404);
        request("POST","/api/v1/admin/auth/logout",null,adminToken,204);
        denied(()->identity.adminSession("Bearer "+adminToken,"AUDIT_READ",requestId,trace),401,"UNAUTHORIZED");
        LoggerFactory.getLogger(InternalCallProbe.class).warn("[内部验收] PASS: 管理员权限、强制改密、停用、注销、独立服务范围及Gateway隔离");
    }
    private void verifyAdminSummary(IdentityClient identity) throws Exception {
        if (!adminId.matches("[1-9][0-9]*")) throw new IllegalStateException("Missing administrator summary fixture");
        String requestId=UUID.randomUUID().toString();
        String trace="00-"+UUID.randomUUID().toString().replace("-","")+"-1234567890123456-01";
        var summary=identity.adminSummary(adminId,requestId,trace);
        if(!summary.id().equals(adminId) || !summary.displayName().equals("入驻审核历史")
                || !summary.role().equals("MERCHANT_REVIEWER") || !summary.status().equals("DISABLED"))
            throw new IllegalStateException("Administrator summary mismatch");
        denied(()->identity.adminSummary("9223372036854775807",requestId,trace),404,"ADMIN_NOT_FOUND");
        denied(()->identity.adminSession("Bearer rejected","MERCHANT_APPLICATION_REVIEW",requestId,trace),
            401,"UNAUTHORIZED");
        denied(()->identity.summary(adminId,requestId,trace),403,"SERVICE_SCOPE_DENIED");
        request("GET","/internal/v1/admins/"+adminId,null,null,404);
        request("GET","/api/internal/v1/admins/"+adminId,null,null,404);
        LoggerFactory.getLogger(InternalCallProbe.class).warn(
            "[内部验收] PASS: 管理员历史摘要、审核会话范围、消费者范围拒绝及Gateway隔离");
    }
    private void denied(Runnable action,int status,String code) {
        try { action.run(); }
        catch(FeignException exception) {
            if(exception.status()!=status || !json.readTree(exception.contentUTF8()).path("code").asString().equals(code))
                throw new IllegalStateException("Internal rejection contract mismatch");
            return;
        }
        throw new IllegalStateException("Internal request unexpectedly accepted");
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
