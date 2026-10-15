package com.roamly.clients;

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
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;

/** 只允许经营媒体命令、快照和私有内容路径，对实际编码请求逐次签名。 */
public class PlatformMediaClientConfiguration {
    private static final Set<String> PATHS = Set.of(
            "/internal/v1/business-media/application-draft-renewals",
            "/internal/v1/business-media/application-bindings",
            "/internal/v1/business-media/application-snapshots",
            "/internal/v1/business-media/merchant-avatar-bindings",
            "/internal/v1/business-media/merchant-avatar-releases",
            "/internal/v1/review-media/binding-preparations",
            "/internal/v1/review-media/binding-commits",
            "/internal/v1/review-media/binding-rollbacks",
            "/internal/v1/review-media/binding-snapshots");
    private static final Pattern CONTENT_PATH = Pattern.compile(
            "/internal/v1/business-media/applications/[1-9][0-9]*/media/[1-9][0-9]*/content");

    @Bean public Retryer platformMediaRetryer() { return Retryer.NEVER_RETRY; }
    @Bean public Logger.Level platformMediaLoggerLevel() { return Logger.Level.NONE; }

    @Bean public RequestInterceptor platformMediaSigner(
            @Value("${ray.internal.media.caller:${ray.internal.caller}}") String caller,
            @Value("${ray.internal.media.key-id:${ray.internal.key-id}}") String keyId,
            @Value("${ray.internal.media.private-key:${ray.internal.private-key}}") String privateKey) {
        return template -> {
            URI uri = URI.create(template.url());
            boolean content = "GET".equals(template.method()) && CONTENT_PATH.matcher(uri.getRawPath()).matches();
            boolean commandOrSnapshot = "POST".equals(template.method()) && PATHS.contains(uri.getRawPath());
            if ((!commandOrSnapshot && !content) || uri.getRawQuery() != null) {
                throw new IllegalArgumentException("Platform media client path not allowed");
            }
            String requestId = header(template, ServiceRequestProof.REQUEST_ID);
            String traceparent = header(template, "traceparent");
            String idempotencyKey = header(template, "Idempotency-Key");
            boolean command = "POST".equals(template.method())
                    && !uri.getRawPath().endsWith("application-snapshots")
                    && !uri.getRawPath().endsWith("binding-snapshots");
            if (requestId == null || traceparent == null || (command && idempotencyKey == null)
                    || (!command && idempotencyKey != null)) {
                throw new IllegalArgumentException("Platform media request context invalid");
            }
            var request = new ServiceRequestProof.Request(
                    "roamly-platform", caller, template.method(), uri.getRawPath(), null,
                    requestId, traceparent, null, null, idempotencyKey, template.body());
            template.removeHeader(ServiceRequestProof.CALLER);
            template.removeHeader(ServiceRequestProof.TOKEN);
            template.removeHeader("Authorization");
            template.removeHeader("TX_XID");
            template.header(ServiceRequestProof.CALLER, caller);
            template.header(ServiceRequestProof.TOKEN,
                    ServiceRequestProof.sign(privateKey, keyId, request, Clock.systemUTC()));
        };
    }

    private String header(RequestTemplate template, String name) {
        var values = template.headers().entrySet().stream()
                .filter(entry -> entry.getKey().equalsIgnoreCase(name))
                .map(Map.Entry::getValue).findFirst().orElse(List.of());
        if (values.size() > 1) throw new IllegalArgumentException("Ambiguous internal context");
        return values.isEmpty() ? null : values.iterator().next();
    }
}
