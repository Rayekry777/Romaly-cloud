package com.roamly.merchant.client;

import com.roamly.merchant.exception.BusinessException;
import com.roamly.api.platform.AuditAppendCommand;
import com.roamly.clients.platform.PlatformAuditClient;
import com.roamly.merchant.security.AdminAuthorityService;
import feign.FeignException;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/** 敏感详情只有在platform确认审计事实后才允许成功返回。 */
@Slf4j
@Service
public class ApplicationReviewAuditGateway {
    private final PlatformAuditClient client;
    private final HttpServletRequest request;
    public ApplicationReviewAuditGateway(PlatformAuditClient client,HttpServletRequest request) {
        this.client=client;this.request=request;
    }

    /** 以当前管理员、申请和请求标识生成稳定幂等键，追加一次敏感查看事实。 */
    public void recordSensitiveView(String adminId,String applicationId) {
        var context=AdminAuthorityService.context(request);
        String key="merchant-view-"+sha256(adminId+"\n"+applicationId+"\n"+context.requestId());
        String traceId=context.requestId().length()<=64 ? context.requestId():sha256(context.requestId());
        var command=new AuditAppendCommand("ADMIN",adminId,"MERCHANT_APPLICATION_SENSITIVE_VIEWED",
            "MERCHANT_APPLICATION",applicationId,"SUCCEEDED",null,traceId);
        try {
            client.append(key,command,context.requestId(),context.traceparent());
        } catch(FeignException exception) {
            log.warn("[入驻审核审计] platform调用失败，status={}",exception.status());
            throw new BusinessException(503,"PLATFORM_AUDIT_SERVICE_UNAVAILABLE","审计服务暂不可用");
        }
    }

    /** 以业务审核幂等键追加稳定的批准或驳回事实，便于提交后失败安全重试。 */
    public void recordDecision(String adminId,String applicationId,String action,
            String reviewIdempotencyKey,String reason) {
        if(!Set.of("MERCHANT_APPLICATION_APPROVED","MERCHANT_APPLICATION_REJECTED").contains(action))
            throw new IllegalArgumentException("Unsupported merchant application audit action");
        var context=AdminAuthorityService.context(request);
        String stable=sha256(action+"\n"+applicationId+"\n"+reviewIdempotencyKey);
        String key="merchant-review-"+stable;
        String safeReason=reason!=null&&reason.length()>500?reason.substring(0,500):reason;
        var command=new AuditAppendCommand("ADMIN",adminId,action,"MERCHANT_APPLICATION",
            applicationId,"SUCCEEDED",safeReason,stable);
        try {
            client.append(key,command,context.requestId(),context.traceparent());
        } catch(FeignException exception) {
            log.warn("[入驻审核审计] platform调用失败，status={}",exception.status());
            throw new BusinessException(503,"PLATFORM_AUDIT_SERVICE_UNAVAILABLE","审计服务暂不可用");
        }
    }

    /** 以门店治理业务幂等键追加稳定的停用或恢复事实，支持本地提交后的安全重试。 */
    public void recordShopGovernance(String adminId,String shopId,String action,
            String governanceIdempotencyKey,String reason) {
        if(!Set.of("SHOP_SUSPENDED","SHOP_ACTIVATED").contains(action))
            throw new IllegalArgumentException("Unsupported shop governance audit action");
        var context=AdminAuthorityService.context(request);
        String stable=sha256(action+"\n"+shopId+"\n"+governanceIdempotencyKey);
        String key="merchant-shop-governance-"+stable;
        String safeReason=reason!=null&&reason.length()>500?reason.substring(0,500):reason;
        var command=new AuditAppendCommand("ADMIN",adminId,action,"SHOP",shopId,"SUCCEEDED",safeReason,stable);
        try {
            client.append(key,command,context.requestId(),context.traceparent());
        } catch(FeignException exception) {
            log.warn("[门店治理审计] platform调用失败，status={}",exception.status());
            throw new BusinessException(503,"PLATFORM_AUDIT_SERVICE_UNAVAILABLE","审计服务暂不可用");
        }
    }

    private String sha256(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch(NoSuchAlgorithmException exception) { throw new IllegalStateException(exception); }
    }
}
