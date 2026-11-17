package com.roamly.clients.product;

import com.roamly.infrastructure.security.ServiceRequestProof;
import feign.Logger;
import feign.RequestInterceptor;
import feign.RequestTemplate;
import feign.Retryer;
import java.net.URI;
import java.time.Clock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;

/** 商品适用门店的独立只读签名，无外部Token、事务上下文和业务幂等键。 */
public class ProductShopApplicabilityClientConfiguration {
    @Bean Retryer productShopApplicabilityRetryer() { return Retryer.NEVER_RETRY; }
    @Bean Logger.Level productShopApplicabilityLogLevel() { return Logger.Level.NONE; }
    @Bean RequestInterceptor productShopApplicabilitySigner(
            @Value("${ray.internal.product-shop-applicability.caller}") String caller,
            @Value("${ray.internal.product-shop-applicability.key-id}") String keyId,
            @Value("${ray.internal.product-shop-applicability.private-key}") String key) {
        return template -> {
            var uri = URI.create(template.url());
            if (!"roamly-merchant".equals(caller) || !"GET".equals(template.method())
                    || !uri.getRawPath().matches("/internal/v1/products/[1-9][0-9]{0,18}/applicable-shops")
                    || uri.getRawQuery() != null || template.body() != null && template.body().length != 0
                    || header(template, "Authorization") != null || header(template, "TX_XID") != null
                    || header(template, "Idempotency-Key") != null) {
                throw new IllegalArgumentException("Product applicability request not allowed");
            }
            String requestId = header(template, ServiceRequestProof.REQUEST_ID);
            String trace = header(template, "traceparent");
            if (requestId == null || trace == null) throw new IllegalArgumentException("Read context required");
            var request = new ServiceRequestProof.Request("roamly-product", caller, "GET", uri.getRawPath(),
                    null, requestId, trace, null, null, null, new byte[0]);
            template.removeHeader(ServiceRequestProof.CALLER); template.removeHeader(ServiceRequestProof.TOKEN);
            template.header(ServiceRequestProof.CALLER, caller);
            template.header(ServiceRequestProof.TOKEN, ServiceRequestProof.sign(key, keyId, request, Clock.systemUTC()));
        };
    }
    private String header(RequestTemplate template, String name) {
        var values = template.headers().entrySet().stream().filter(entry -> entry.getKey().equalsIgnoreCase(name))
                .flatMap(entry -> entry.getValue().stream()).toList();
        if (values.size() > 1) throw new IllegalArgumentException("Ambiguous applicability context");
        return values.isEmpty() ? null : values.getFirst();
    }
}
