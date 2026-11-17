package com.roamly.clients.product;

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

/** 只允许trade调用固定商品交易快照、订单摘要和数量命令端点。 */
public class ProductTradeClientConfiguration {
    private static final Pattern SNAPSHOT = Pattern.compile(
            "/internal/v1/products/(?:[1-9][0-9]*/(?:(?:purchase|redemption)-snapshot|order-summary)"
                    + "|order-presentations/[1-9][0-9]*(?:-[1-9][0-9]*){0,99})");
    private static final Pattern COMMAND = Pattern.compile(
            "/internal/v1/products/(?:[1-9][0-9]*/(?:stock-reservations|stock-restorations|sales-confirmations)"
                    + "|outbox/global-commits)");

    @Bean Retryer productTradeRetryer() { return Retryer.NEVER_RETRY; }
    @Bean Logger.Level productTradeLoggerLevel() { return Logger.Level.NONE; }

    @Bean RequestInterceptor productTradeSigner(
            @Value("${ray.internal.product-trade.caller:${ray.internal.caller}}") String caller,
            @Value("${ray.internal.product-trade.key-id:${ray.internal.key-id}}") String keyId,
            @Value("${ray.internal.product-trade.private-key:${ray.internal.private-key}}") String privateKey) {
        return template -> sign(template, caller, keyId, privateKey);
    }

    private void sign(RequestTemplate template, String caller, String keyId, String privateKey) {
        URI uri = URI.create(template.url());
        boolean read = "GET".equals(template.method()) && SNAPSHOT.matcher(uri.getRawPath()).matches();
        boolean command = "POST".equals(template.method()) && COMMAND.matcher(uri.getRawPath()).matches()
                && template.body() != null;
        String key = header(template, "Idempotency-Key");
        String transmittedXid = header(template, "TX_XID");
        if ((!read && !command) || uri.getRawQuery() != null || read && template.body() != null
                || command && key == null || read && key != null
                || header(template, "Authorization") != null || read && transmittedXid != null
                || transmittedXid != null && !transmittedXid.matches("[A-Za-z0-9:._-]{1,128}")) {
            throw new IllegalArgumentException("Product trade client request not allowed");
        }
        String requestId = header(template, ServiceRequestProof.REQUEST_ID);
        String trace = header(template, "traceparent");
        if (requestId == null || trace == null) {
            throw new IllegalArgumentException("Product trade request context invalid");
        }
        byte[] body = template.body() == null ? new byte[0] : template.body();
        var request = new ServiceRequestProof.Request("roamly-product", caller, template.method(),
                uri.getRawPath(), null, requestId, trace, null, transmittedXid, key, body);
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
