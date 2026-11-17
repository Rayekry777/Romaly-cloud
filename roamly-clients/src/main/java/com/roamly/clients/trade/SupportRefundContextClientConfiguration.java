package com.roamly.clients.trade;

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

/** 将support到finance的退款归属查询限制为固定路径白名单和独立签名身份。 */
public class SupportRefundContextClientConfiguration {
    private static final Set<String> ALLOWED_PATHS = Set.of(
            "/internal/v1/support/consumer-refund-context",
            "/internal/v1/support/merchant-refund-context");

    @Bean Retryer supportRefundContextRetryer() { return Retryer.NEVER_RETRY; }
    @Bean Logger.Level supportRefundContextLoggerLevel() { return Logger.Level.NONE; }

    @Bean RequestInterceptor supportRefundContextSigner(
            @Value("${ray.internal.support-refund-context.caller:${ray.internal.caller}}") String caller,
            @Value("${ray.internal.support-refund-context.key-id:${ray.internal.key-id}}") String keyId,
            @Value("${ray.internal.support-refund-context.private-key:${ray.internal.private-key}}") String privateKey) {
        return template -> sign(template, caller, keyId, privateKey);
    }

    private void sign(RequestTemplate template, String caller, String keyId, String privateKey) {
        URI uri = URI.create(template.url());
        if (!"POST".equals(template.method())
                || !ALLOWED_PATHS.contains(uri.getRawPath())
                || uri.getRawQuery() != null || template.body() == null
                || header(template, "Authorization") != null || header(template, "TX_XID") != null
                || header(template, "Idempotency-Key") != null) {
            throw new IllegalArgumentException("Support refund context client request not allowed");
        }
        String requestId = header(template, ServiceRequestProof.REQUEST_ID);
        String trace = header(template, "traceparent");
        if (requestId == null || trace == null) {
            throw new IllegalArgumentException("Support refund context request invalid");
        }
        var request = new ServiceRequestProof.Request("roamly-finance", caller, "POST",
                uri.getRawPath(), null, requestId, trace, null, null, null, template.body());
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
