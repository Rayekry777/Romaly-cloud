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
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;

/** trade退款只读契约的精确路径签名和禁重试配置。 */
public class TradeRefundReadClientConfiguration {
    private static final Pattern CANDIDATE = Pattern.compile(
            "/internal/v1/refunds/merchant-candidates/shops/[1-9][0-9]*/keys/[0-9]+/[a-f0-9]{64}");
    private static final Pattern REFERENCES = Pattern.compile(
            "/internal/v1/refunds/order-references/[1-9][0-9]*(?:-[1-9][0-9]*){0,99}");
    private static final Pattern CODE = Pattern.compile(
            "/internal/v1/refunds/voucher-code-resolutions/shops/[1-9][0-9]*/hashes/[a-f0-9]{64}");
    private static final Pattern CONSUMER_ORDER = Pattern.compile(
            "/internal/v1/refund-read/consumers/[1-9][0-9]*/vouchers/[1-9][0-9]*/order");

    @Bean Retryer tradeRefundReadRetryer() { return Retryer.NEVER_RETRY; }
    @Bean Logger.Level tradeRefundReadLoggerLevel() { return Logger.Level.NONE; }

    @Bean RequestInterceptor tradeRefundReadSigner(
            @Value("${ray.internal.trade-refund-read.caller:${ray.internal.caller}}") String caller,
            @Value("${ray.internal.trade-refund-read.key-id:${ray.internal.key-id}}") String keyId,
            @Value("${ray.internal.trade-refund-read.private-key:${ray.internal.private-key}}") String key) {
        return template -> sign(template, caller, keyId, key);
    }

    private void sign(RequestTemplate template, String caller, String keyId, String key) {
        URI uri = URI.create(template.url());
        String path = uri.getRawPath();
        if (!"GET".equals(template.method())
                || !CANDIDATE.matcher(path).matches() && !REFERENCES.matcher(path).matches()
                    && !CODE.matcher(path).matches() && !CONSUMER_ORDER.matcher(path).matches()
                || uri.getRawQuery() != null || template.body() != null
                || header(template, "Authorization") != null
                || header(template, "TX_XID") != null
                || header(template, "Idempotency-Key") != null) {
            throw new IllegalArgumentException("Trade refund read request not allowed");
        }
        String requestId = header(template, ServiceRequestProof.REQUEST_ID);
        String trace = header(template, "traceparent");
        if (requestId == null || trace == null) {
            throw new IllegalArgumentException("Trade refund read context invalid");
        }
        var request = new ServiceRequestProof.Request("roamly-trade", caller, "GET", path,
                null, requestId, trace, null, null, null, null);
        template.removeHeader(ServiceRequestProof.CALLER);
        template.removeHeader(ServiceRequestProof.TOKEN);
        template.header(ServiceRequestProof.CALLER, caller);
        template.header(ServiceRequestProof.TOKEN,
                ServiceRequestProof.sign(key, keyId, request, Clock.systemUTC()));
    }

    private String header(RequestTemplate template, String name) {
        var values = template.headers().entrySet().stream()
                .filter(entry -> entry.getKey().equalsIgnoreCase(name))
                .map(Map.Entry::getValue).findFirst().orElse(List.of());
        if (values.size() > 1) throw new IllegalArgumentException("Ambiguous internal context");
        return values.isEmpty() ? null : values.iterator().next();
    }
}
