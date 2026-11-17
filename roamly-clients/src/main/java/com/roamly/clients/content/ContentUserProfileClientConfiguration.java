package com.roamly.clients.content;

import com.roamly.infrastructure.security.ServiceRequestProof;
import feign.*;
import java.net.URI;
import java.time.Clock;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;

/** 资料读取独立签名，精确限定方法路径，禁止凭据日志与自动重试。 */
public class ContentUserProfileClientConfiguration {
    @Bean Retryer contentUserProfileRetryer() { return Retryer.NEVER_RETRY; }
    @Bean Logger.Level contentUserProfileLoggerLevel() { return Logger.Level.NONE; }
    /** 创建只允许资料统计权威查询的签名器。 */
    @Bean public RequestInterceptor contentUserProfileSigner(
            @Value("${ray.internal.profile-counts.caller:roamly-identity}") String caller,
            @Value("${ray.internal.profile-counts.key-id:}") String keyId,
            @Value("${ray.internal.profile-counts.private-key:}") String key) {
        return template -> {
            URI uri = URI.create(template.url());
            if (!"roamly-identity".equals(caller) || !"GET".equals(template.method())
                    || !uri.getRawPath().matches("/internal/v1/users/[1-9][0-9]*/profile-counts") || uri.getRawQuery() != null
                    || template.body() != null || header(template,"Authorization") != null
                    || header(template,"TX_XID") != null || header(template,"Idempotency-Key") != null) {
                throw new IllegalArgumentException("Profile read request not allowed");
            }
            String requestId = header(template,ServiceRequestProof.REQUEST_ID), trace = header(template,"traceparent");
            if (requestId == null || trace == null || keyId.isBlank() || key.isBlank())
                throw new IllegalArgumentException("Independent profile identity required");
            var signed = new ServiceRequestProof.Request("roamly-content",caller,"GET",uri.getRawPath(),null,
                    requestId,trace,null,null,null,null);
            template.removeHeader(ServiceRequestProof.CALLER); template.removeHeader(ServiceRequestProof.TOKEN);
            template.header(ServiceRequestProof.CALLER,caller);
            template.header(ServiceRequestProof.TOKEN,ServiceRequestProof.sign(key,keyId,signed,Clock.systemUTC()));
        };
    }
    private static String header(RequestTemplate template,String name) {
        var values = template.headers().entrySet().stream().filter(e -> e.getKey().equalsIgnoreCase(name))
                .flatMap(e -> e.getValue().stream()).toList();
        if (values.size() > 1) throw new IllegalArgumentException("Ambiguous read context");
        return values.isEmpty() ? null : values.getFirst();
    }
}
