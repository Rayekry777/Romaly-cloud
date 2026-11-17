package com.roamly.clients.merchant;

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

/** 商户售后权威查询的精确路径、禁重试和脱敏日志配置。 */
public class MerchantAfterSalesClientConfiguration {
    private static final Set<String> PATHS = Set.of(
            "/internal/v1/merchants/after-sales-access",
            "/internal/v1/merchants/after-sales-reader",
            "/internal/v1/merchants/after-sales-creator");

    @Bean Retryer merchantAfterSalesRetryer() { return Retryer.NEVER_RETRY; }
    @Bean Logger.Level merchantAfterSalesLoggerLevel() { return Logger.Level.NONE; }

    @Bean RequestInterceptor merchantAfterSalesSigner(
            @Value("${ray.internal.merchant-after-sales.caller:${ray.internal.caller}}") String caller,
            @Value("${ray.internal.merchant-after-sales.key-id:${ray.internal.key-id}}") String keyId,
            @Value("${ray.internal.merchant-after-sales.private-key:${ray.internal.private-key}}") String key) {
        return template -> sign(template, caller, keyId, key);
    }

    private void sign(RequestTemplate template, String caller, String keyId, String key) {
        URI uri = URI.create(template.url());
        if (!"GET".equals(template.method()) || !PATHS.contains(uri.getRawPath())
                || uri.getRawQuery() != null || template.body() != null
                || header(template, "Authorization") == null
                || header(template, "TX_XID") != null
                || header(template, "Idempotency-Key") != null) {
            throw new IllegalArgumentException("Merchant after-sales client request not allowed");
        }
        String requestId = header(template, ServiceRequestProof.REQUEST_ID);
        String trace = header(template, "traceparent");
        if (requestId == null || trace == null) {
            throw new IllegalArgumentException("Merchant after-sales request context invalid");
        }
        var request = new ServiceRequestProof.Request("roamly-merchant", caller,
                template.method(), uri.getRawPath(), null, requestId, trace,
                header(template, "Authorization"), null, null, null);
        template.removeHeader(ServiceRequestProof.CALLER);
        template.removeHeader(ServiceRequestProof.TOKEN);
        template.header(ServiceRequestProof.CALLER, caller);
        template.header(ServiceRequestProof.TOKEN,
                ServiceRequestProof.sign(key, keyId, request, Clock.systemUTC()));
    }

    private String header(RequestTemplate template, String name) {
        var values = template.headers().entrySet().stream()
                .filter(entry -> entry.getKey().equalsIgnoreCase(name))
                .map(Map.Entry::getValue).findFirst().orElse(List.of());
        if (values.size() > 1) throw new IllegalArgumentException("Ambiguous internal context");
        return values.isEmpty() ? null : values.iterator().next();
    }
}
