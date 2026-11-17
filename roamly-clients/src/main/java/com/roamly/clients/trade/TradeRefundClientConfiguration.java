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

/** 将finance退款写入限制为一个精确路径、带XID正文和独立服务身份。 */
public class TradeRefundClientConfiguration {
    private static final List<String> PATHS = List.of(
            "/internal/v1/refunds/reservations", "/internal/v1/refunds/decisions",
            "/internal/v1/refunds/results");

    @Bean Retryer tradeRefundRetryer() { return Retryer.NEVER_RETRY; }
    @Bean Logger.Level tradeRefundLoggerLevel() { return Logger.Level.NONE; }

    @Bean RequestInterceptor tradeRefundSigner(
            @Value("${ray.internal.trade-refund.caller}") String caller,
            @Value("${ray.internal.trade-refund.key-id}") String keyId,
            @Value("${ray.internal.trade-refund.private-key}") String privateKey) {
        return template -> sign(template, caller, keyId, privateKey);
    }

    private void sign(RequestTemplate template, String caller, String keyId, String privateKey) {
        URI uri = URI.create(template.url());
        String key = header(template, "Idempotency-Key");
        String xid = header(template, "TX_XID");
        if (!"POST".equals(template.method()) || !PATHS.contains(uri.getRawPath())
                || uri.getRawQuery() != null || template.body() == null || key == null || xid == null
                || header(template, "Authorization") != null
                || !key.matches("[A-Za-z0-9._:-]{8,128}")
                || !xid.matches("[A-Za-z0-9:._-]{1,128}")) {
            throw new IllegalArgumentException("Trade refund client request not allowed");
        }
        String requestId = header(template, ServiceRequestProof.REQUEST_ID);
        String trace = header(template, "traceparent");
        if (requestId == null || trace == null) {
            throw new IllegalArgumentException("Trade refund request context invalid");
        }
        var request = new ServiceRequestProof.Request("roamly-trade", caller,
                template.method(), uri.getRawPath(), null, requestId, trace, null, xid, key,
                template.body());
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
