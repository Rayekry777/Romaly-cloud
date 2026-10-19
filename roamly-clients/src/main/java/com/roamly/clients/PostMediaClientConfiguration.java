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
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;

/** 限定动态媒体摘要客户端的单一路径、签名与脱敏行为。 */
public class PostMediaClientConfiguration {
    static final String PATH = "/internal/v1/post-media/summaries";

    @Bean Retryer postMediaRetryer() { return Retryer.NEVER_RETRY; }
    @Bean Logger.Level postMediaLoggerLevel() { return Logger.Level.NONE; }

    @Bean RequestInterceptor postMediaSigner(
            @Value("${ray.internal.post-media.caller:${ray.internal.caller}}") String caller,
            @Value("${ray.internal.post-media.key-id:${ray.internal.key-id}}") String keyId,
            @Value("${ray.internal.post-media.private-key:${ray.internal.private-key}}") String privateKey) {
        return template -> sign(template, caller, keyId, privateKey);
    }

    private void sign(RequestTemplate template, String caller, String keyId, String privateKey) {
        URI uri = URI.create(template.url());
        if (!"POST".equals(template.method()) || !PATH.equals(uri.getRawPath())
                || uri.getRawQuery() != null || template.body() == null
                || header(template, "Authorization") != null || header(template, "TX_XID") != null
                || header(template, "Idempotency-Key") != null) {
            throw new IllegalArgumentException("Post media client request not allowed");
        }
        String requestId = header(template, ServiceRequestProof.REQUEST_ID);
        String trace = header(template, "traceparent");
        if (requestId == null || trace == null) {
            throw new IllegalArgumentException("Post media request context invalid");
        }
        var request = new ServiceRequestProof.Request("roamly-platform", caller, template.method(),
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
