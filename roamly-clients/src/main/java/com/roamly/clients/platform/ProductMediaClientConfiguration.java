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
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;

/** 将product媒体读取限制为一个无副作用的签名GET。 */
public class ProductMediaClientConfiguration {
    private static final Pattern CONTENT_PATH = Pattern.compile(
            "/internal/v1/business-media/voucher-products/[1-9][0-9]*/media/[1-9][0-9]*/content");
    private static final Pattern SUMMARY_PATH = Pattern.compile(
            "/internal/v1/business-media/voucher-products/[1-9][0-9]*/summaries");
    private static final java.util.Set<String> COMMAND_PATHS = java.util.Set.of(
            "/internal/v1/voucher-media/copies",
            "/internal/v1/voucher-media/binding-preparations",
            "/internal/v1/voucher-media/binding-commits",
            "/internal/v1/voucher-media/binding-rollbacks");
    private static final String SNAPSHOT_PATH = "/internal/v1/voucher-media/binding-snapshots";

    @Bean Retryer productMediaRetryer() { return Retryer.NEVER_RETRY; }
    @Bean Logger.Level productMediaLoggerLevel() { return Logger.Level.NONE; }

    @Bean RequestInterceptor productMediaSigner(
            @Value("${ray.internal.product-media.caller}") String caller,
            @Value("${ray.internal.product-media.key-id}") String keyId,
            @Value("${ray.internal.product-media.private-key}") String privateKey) {
        return template -> sign(template, caller, keyId, privateKey);
    }

    private void sign(RequestTemplate template, String caller, String keyId, String privateKey) {
        URI uri = URI.create(template.url());
        boolean content = "GET".equals(template.method()) && CONTENT_PATH.matcher(uri.getRawPath()).matches();
        boolean summaries = "POST".equals(template.method()) && SUMMARY_PATH.matcher(uri.getRawPath()).matches()
                && template.body() != null;
        boolean command = "POST".equals(template.method()) && COMMAND_PATHS.contains(uri.getRawPath())
                && template.body() != null;
        boolean snapshot = "POST".equals(template.method()) && SNAPSHOT_PATH.equals(uri.getRawPath())
                && template.body() != null;
        String idempotencyKey = header(template, "Idempotency-Key");
        if ((!content && !summaries && !command && !snapshot)
                || uri.getRawQuery() != null || content && template.body() != null
                || header(template, "Authorization") != null || header(template, "TX_XID") != null
                || command && idempotencyKey == null || !command && idempotencyKey != null) {
            throw new IllegalArgumentException("Product media client request not allowed");
        }
        String requestId = header(template, ServiceRequestProof.REQUEST_ID);
        String traceparent = header(template, "traceparent");
        if (requestId == null || traceparent == null) {
            throw new IllegalArgumentException("Product media request context invalid");
        }
        byte[] body = template.body() == null ? new byte[0] : template.body();
        var request = new ServiceRequestProof.Request("roamly-platform", caller, template.method(),
                uri.getRawPath(), null, requestId, traceparent, null, null, idempotencyKey, body);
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
