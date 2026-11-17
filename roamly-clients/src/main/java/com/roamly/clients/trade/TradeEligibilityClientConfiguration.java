package com.roamly.clients.trade;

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

/** 仅允许trade点评资格GET，并使用独立只读服务身份。 */
public class TradeEligibilityClientConfiguration {
    @Bean public Retryer tradeEligibilityRetryer() { return Retryer.NEVER_RETRY; }
    @Bean public Logger.Level tradeEligibilityLoggerLevel() { return Logger.Level.NONE; }

    @Bean public RequestInterceptor tradeEligibilitySigner(
            @Value("${ray.internal.trade.caller:${ray.internal.caller}}") String caller,
            @Value("${ray.internal.trade.key-id:${ray.internal.key-id}}") String keyId,
            @Value("${ray.internal.trade.private-key:${ray.internal.private-key}}") String privateKey) {
        return template -> sign(template, caller, keyId, privateKey);
    }

    private void sign(RequestTemplate template, String caller, String keyId, String privateKey) {
        URI uri = URI.create(template.url());
        if (!"GET".equals(template.method())
                || !uri.getRawPath().matches(
                    "/internal/v1/consumption-eligibility/users/[1-9][0-9]*/shops/[1-9][0-9]*")
                || uri.getRawQuery() != null || template.body() != null
                || header(template, "Authorization") != null || header(template, "TX_XID") != null
                || header(template, "Idempotency-Key") != null) {
            throw new IllegalArgumentException("Trade eligibility client request not allowed");
        }
        String requestId = header(template, ServiceRequestProof.REQUEST_ID);
        String trace = header(template, "traceparent");
        if (requestId == null || trace == null) {
            throw new IllegalArgumentException("Trade eligibility request context invalid");
        }
        var request = new ServiceRequestProof.Request("roamly-trade", caller, template.method(),
                uri.getRawPath(), null, requestId, trace, null, null, null, null);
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
