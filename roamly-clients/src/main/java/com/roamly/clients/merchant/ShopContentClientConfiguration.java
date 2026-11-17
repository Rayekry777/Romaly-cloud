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
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;

/** 限定门店内容摘要客户端的只读路径、签名和脱敏行为。 */
public class ShopContentClientConfiguration {
    static final String PATH = "/internal/v1/shops/[1-9][0-9]*/content-summary";
    static final String AVAILABILITY_PATH = "/internal/v1/shops/[1-9][0-9]*/content-availability";
    static final String PLACEMENT_PATH = "/internal/v1/content/post-placement";
    static final String CITY_PATH = "/internal/v1/cities/[0-9]{6}/content-availability";

    @Bean Retryer shopContentRetryer() { return Retryer.NEVER_RETRY; }
    @Bean Logger.Level shopContentLoggerLevel() { return Logger.Level.NONE; }

    @Bean RequestInterceptor shopContentSigner(
            @Value("${ray.internal.shop-content.caller}") String caller,
            @Value("${ray.internal.shop-content.key-id}") String keyId,
            @Value("${ray.internal.shop-content.private-key}") String privateKey) {
        return template -> sign(template, caller, keyId, privateKey);
    }

    private void sign(RequestTemplate template, String caller, String keyId, String privateKey) {
        URI uri = URI.create(template.url());
        boolean summary = uri.getRawPath().matches(PATH);
        boolean availability = uri.getRawPath().matches(AVAILABILITY_PATH);
        boolean placement = PLACEMENT_PATH.equals(uri.getRawPath());
        boolean city = uri.getRawPath().matches(CITY_PATH);
        if (!"GET".equals(template.method()) || (!summary && !availability && !placement && !city)
                || ((summary || availability || city) && uri.getRawQuery() != null)
                || (placement && uri.getRawQuery() == null)
                || template.body() != null
                || header(template, "Authorization") != null || header(template, "TX_XID") != null
                || header(template, "Idempotency-Key") != null) {
            throw new IllegalArgumentException("Shop content client request not allowed");
        }
        String requestId = header(template, ServiceRequestProof.REQUEST_ID);
        String trace = header(template, "traceparent");
        if (requestId == null || trace == null) {
            throw new IllegalArgumentException("Shop content request context invalid");
        }
        var request = new ServiceRequestProof.Request("roamly-merchant", caller, template.method(),
                uri.getRawPath(), uri.getRawQuery(), requestId, trace, null, null, null, null);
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
