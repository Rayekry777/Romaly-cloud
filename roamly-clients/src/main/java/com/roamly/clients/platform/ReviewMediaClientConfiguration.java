package com.roamly.clients.platform;

import com.roamly.infrastructure.security.ServiceRequestProof;
import feign.Logger;
import feign.RequestInterceptor;
import feign.RequestTemplate;
import feign.Retryer;
import java.net.URI;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;

/** 只允许四个点评媒体POST，且拒绝用户凭据和全局事务上下文。 */
public class ReviewMediaClientConfiguration {
    private static final Set<String> PATHS = Set.of(
            "/internal/v1/review-media/binding-preparations",
            "/internal/v1/review-media/binding-commits",
            "/internal/v1/review-media/binding-rollbacks",
            "/internal/v1/review-media/binding-snapshots");

    @Bean public Retryer reviewMediaRetryer() { return Retryer.NEVER_RETRY; }
    @Bean public Logger.Level reviewMediaLoggerLevel() { return Logger.Level.NONE; }

    @Bean public RequestInterceptor reviewMediaSigner(
            @Value("${ray.internal.review-media.caller:${ray.internal.caller}}") String caller,
            @Value("${ray.internal.review-media.key-id:${ray.internal.key-id}}") String keyId,
            @Value("${ray.internal.review-media.private-key:${ray.internal.private-key}}") String privateKey) {
        return template -> sign(template, caller, keyId, privateKey);
    }

    private void sign(RequestTemplate template, String caller, String keyId, String privateKey) {
        URI uri = URI.create(template.url());
        boolean snapshot = uri.getRawPath().endsWith("binding-snapshots");
        String idempotencyKey = header(template, "Idempotency-Key");
        if (!"POST".equals(template.method()) || !PATHS.contains(uri.getRawPath())
                || uri.getRawQuery() != null || template.body() == null
                || (snapshot && idempotencyKey != null) || (!snapshot && idempotencyKey == null)
                || header(template, "Authorization") != null || header(template, "TX_XID") != null) {
            throw new IllegalArgumentException("Review media client request not allowed");
        }
        String requestId = header(template, ServiceRequestProof.REQUEST_ID);
        String trace = header(template, "traceparent");
        if (requestId == null || trace == null) {
            throw new IllegalArgumentException("Review media request context invalid");
        }
        var request = new ServiceRequestProof.Request("roamly-platform", caller, template.method(),
                uri.getRawPath(), null, requestId, trace, null, null, idempotencyKey, template.body());
        template.removeHeader(ServiceRequestProof.CALLER);
        template.removeHeader(ServiceRequestProof.TOKEN);
        template.header(ServiceRequestProof.CALLER, caller);
        template.header(ServiceRequestProof.TOKEN,
                ServiceRequestProof.sign(privateKey, keyId, request, Clock.systemUTC()));
    }

    private String header(RequestTemplate template, String name) {
        var values = template.headers().entrySet().stream()
                .filter(entry -> entry.getKey().equalsIgnoreCase(name))
                .map(Map.Entry::getValue).findFirst().orElse(List.of());
        if (values.size() > 1) throw new IllegalArgumentException("Ambiguous internal context");
        return values.isEmpty() ? null : values.iterator().next();
    }
}
