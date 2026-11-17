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

/** 将客服媒体客户端限制为三个固定路径、独立身份和无外部授权头。 */
public class SupportMediaClientConfiguration {
    static final String UPLOAD_PATH = "/internal/v1/support-media/uploads";
    static final String CONTENT_PATH = "/internal/v1/support-media/contents";
    static final String DELETE_PATH = "/internal/v1/support-media/deletions";
    private static final Set<String> PATHS = Set.of(UPLOAD_PATH, CONTENT_PATH, DELETE_PATH);
    private static final Set<String> COMMAND_PATHS = Set.of(UPLOAD_PATH, DELETE_PATH);

    @Bean Retryer supportMediaRetryer() { return Retryer.NEVER_RETRY; }
    @Bean Logger.Level supportMediaLoggerLevel() { return Logger.Level.NONE; }

    @Bean RequestInterceptor supportMediaSigner(
            @Value("${ray.internal.support-media.caller}") String caller,
            @Value("${ray.internal.support-media.key-id}") String keyId,
            @Value("${ray.internal.support-media.private-key}") String privateKey) {
        return template -> sign(template, caller, keyId, privateKey);
    }

    private void sign(RequestTemplate template, String caller, String keyId, String privateKey) {
        URI uri = URI.create(template.url());
        boolean command = COMMAND_PATHS.contains(uri.getRawPath());
        String idempotencyKey = header(template, "Idempotency-Key");
        if (!"POST".equals(template.method()) || !PATHS.contains(uri.getRawPath())
                || uri.getRawQuery() != null || template.body() == null
                || header(template, "Authorization") != null || header(template, "TX_XID") != null
                || command != (idempotencyKey != null)) {
            throw new IllegalArgumentException("Support media client request not allowed");
        }
        String requestId = header(template, ServiceRequestProof.REQUEST_ID);
        String trace = header(template, "traceparent");
        if (requestId == null || trace == null) {
            throw new IllegalArgumentException("Support media request context invalid");
        }
        var request = new ServiceRequestProof.Request("roamly-platform", caller, "POST",
                uri.getRawPath(), null, requestId, trace, null, null,
                idempotencyKey, template.body());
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
