package com.roamly.clients.merchant;

import com.roamly.infrastructure.security.ServiceRequestProof;
import feign.*;
import java.net.URI;
import java.time.Clock;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;

/** 资料读取独立签名，精确限定方法路径，禁止凭据日志与自动重试。 */
public class MerchantProfileCityClientConfiguration {
    @Bean Retryer merchantProfileCityRetryer() { return Retryer.NEVER_RETRY; }
    @Bean Logger.Level merchantProfileCityLoggerLevel() { return Logger.Level.NONE; }
    /** 创建只允许城市资料权威查询的签名器。 */
    @Bean public RequestInterceptor merchantProfileCitySigner(
            @Value("${ray.internal.profile-city.caller:roamly-identity}") String caller,
            @Value("${ray.internal.profile-city.key-id:}") String keyId,
            @Value("${ray.internal.profile-city.private-key:}") String key) {
        return template -> {
            URI uri = URI.create(template.url());
            if (!"roamly-identity".equals(caller) || !"GET".equals(template.method())
                    || !uri.getRawPath().matches("/internal/v1/cities/[A-Za-z0-9_-]{1,16}/profile-availability") || uri.getRawQuery() != null
                    || template.body() != null || header(template,"Authorization") != null
                    || header(template,"TX_XID") != null || header(template,"Idempotency-Key") != null) {
                throw new IllegalArgumentException("Profile read request not allowed");
            }
            String requestId = header(template,ServiceRequestProof.REQUEST_ID), trace = header(template,"traceparent");
            if (requestId == null || trace == null || keyId.isBlank() || key.isBlank())
                throw new IllegalArgumentException("Independent profile identity required");
            var signed = new ServiceRequestProof.Request("roamly-merchant",caller,"GET",uri.getRawPath(),null,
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
