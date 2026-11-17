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

/** merchant内部客户端的独立签名、禁重试与脱敏日志配置。 */
public class MerchantClientConfiguration {
    @Bean Retryer merchantRetryer() { return Retryer.NEVER_RETRY; }

    @Bean Logger.Level merchantLoggerLevel() { return Logger.Level.NONE; }

    @Bean RequestInterceptor merchantSigner(
            @Value("${ray.internal.merchant-session.caller:${ray.internal.caller}}") String caller,
            @Value("${ray.internal.merchant-session.key-id:${ray.internal.key-id}}") String keyId,
            @Value("${ray.internal.merchant-session.private-key:${ray.internal.private-key}}") String key) {
        return template -> {
            URI uri = URI.create(template.url());
            if (!List.of("/internal/v1/merchants/session", "/internal/v1/merchants/order-reader",
                    "/internal/v1/merchants/redemption-reader").contains(uri.getRawPath())) {
                throw new IllegalArgumentException("Merchant client path not allowed");
            }
            String id = header(template, ServiceRequestProof.REQUEST_ID);
            String trace = header(template, "traceparent");
            if (id == null || trace == null) {
                throw new IllegalArgumentException("Internal request requires request ID and trace context");
            }
            var request = new ServiceRequestProof.Request(
                    "roamly-merchant", caller, template.method(), uri.getRawPath(), uri.getRawQuery(), id, trace,
                    header(template, "Authorization"), header(template, "TX_XID"),
                    header(template, "Idempotency-Key"), template.body());
            template.removeHeader(ServiceRequestProof.CALLER);
            template.removeHeader(ServiceRequestProof.TOKEN);
            template.header(ServiceRequestProof.CALLER, caller);
            template.header(ServiceRequestProof.TOKEN, ServiceRequestProof.sign(key, keyId, request, Clock.systemUTC()));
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
