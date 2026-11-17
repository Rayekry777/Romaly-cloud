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

/** 将finance的trade读取权限限制为单一日汇总路径和独立服务身份。 */
public class TradeFinanceClientConfiguration {
    private static final String PATH =
            "/internal/v1/finance/shops/[1-9][0-9]*/days/[0-9]{4}-[0-9]{2}-[0-9]{2}/redemptions";

    @Bean Retryer tradeFinanceRetryer() { return Retryer.NEVER_RETRY; }
    @Bean Logger.Level tradeFinanceLoggerLevel() { return Logger.Level.NONE; }

    @Bean RequestInterceptor tradeFinanceSigner(
            @Value("${ray.internal.trade-finance.caller}") String caller,
            @Value("${ray.internal.trade-finance.key-id}") String keyId,
            @Value("${ray.internal.trade-finance.private-key}") String privateKey) {
        return template -> sign(template, caller, keyId, privateKey);
    }

    private void sign(RequestTemplate template, String caller, String keyId, String privateKey) {
        URI uri = URI.create(template.url());
        String requestId = header(template, ServiceRequestProof.REQUEST_ID);
        String trace = header(template, "traceparent");
        if (!"GET".equals(template.method()) || !uri.getRawPath().matches(PATH)
                || uri.getRawQuery() != null || template.body() != null
                || requestId == null || trace == null
                || header(template, "Authorization") != null
                || header(template, "TX_XID") != null
                || header(template, "Idempotency-Key") != null) {
            throw new IllegalArgumentException("Trade finance client request not allowed");
        }
        var request = new ServiceRequestProof.Request("roamly-trade", caller,
                template.method(), uri.getRawPath(), null, requestId, trace,
                null, null, null, null);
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
