package com.roamly.clients.identity;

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

/** 只允许消费者会话校验和最小摘要读取，并使用与管理员查询分离的签名密钥。 */
public class ConsumerIdentityClientConfiguration {
    @Bean public Retryer consumerIdentityRetryer() { return Retryer.NEVER_RETRY; }
    @Bean public Logger.Level consumerIdentityLoggerLevel() { return Logger.Level.NONE; }

    @Bean public RequestInterceptor consumerIdentitySigner(
            @Value("${ray.internal.consumer-identity.caller:${ray.internal.caller}}") String caller,
            @Value("${ray.internal.consumer-identity.key-id:${ray.internal.key-id}}") String keyId,
            @Value("${ray.internal.consumer-identity.private-key:${ray.internal.private-key}}") String privateKey) {
        return template -> sign(template, caller, keyId, privateKey);
    }

    private void sign(RequestTemplate template, String caller, String keyId, String privateKey) {
        URI uri = URI.create(template.url());
        boolean session = "/internal/v1/consumers/session".equals(uri.getRawPath());
        boolean summary = uri.getRawPath().matches("/internal/v1/consumers/[1-9][0-9]*");
        boolean contentProfile = uri.getRawPath().matches(
                "/internal/v1/consumers/[1-9][0-9]*/content-profile");
        String authorization = header(template, "Authorization");
        if (!"GET".equals(template.method()) || (!session && !summary && !contentProfile)
                || uri.getRawQuery() != null || template.body() != null
                || (session && authorization == null) || ((summary || contentProfile) && authorization != null)
                || header(template, "TX_XID") != null || header(template, "Idempotency-Key") != null) {
            throw new IllegalArgumentException("Consumer identity client path not allowed");
        }
        String requestId = header(template, ServiceRequestProof.REQUEST_ID);
        String trace = header(template, "traceparent");
        if (requestId == null || trace == null) {
            throw new IllegalArgumentException("Consumer identity request context invalid");
        }
        var request = new ServiceRequestProof.Request("roamly-identity", caller, template.method(),
                uri.getRawPath(), null, requestId, trace, authorization, null, null, template.body());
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
