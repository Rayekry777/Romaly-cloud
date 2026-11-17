package com.roamly.discovery.config;

import com.roamly.infrastructure.security.ServiceRequestProof;
import feign.Logger;
import feign.RequestInterceptor;
import feign.RequestTemplate;
import feign.Retryer;
import java.net.URI;
import java.time.Clock;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;

/** Signs only the product discovery snapshot route and disables credential logging/retry. */
public class ProductDiscoverySnapshotConfiguration {
    @Bean Retryer productDiscoveryRetryer() { return Retryer.NEVER_RETRY; }
    @Bean Logger.Level productDiscoveryLogger() { return Logger.Level.NONE; }

    @Bean
    RequestInterceptor productDiscoverySigner(
            @Value("${ray.internal.product-discovery.caller:roamly-discovery}") String caller,
            @Value("${ray.internal.product-discovery.key-id:}") String keyId,
            @Value("${ray.internal.product-discovery.private-key:}") String privateKey) {
        return template -> {
            URI uri = URI.create(template.url());
            String query = uri.getRawQuery();
            if (!"roamly-discovery".equals(caller) || !"GET".equals(template.method())
                    || !InternalDiscoverySnapshotPath.PRODUCTS.equals(uri.getRawPath())
                    || query == null || !query.matches("afterId=[0-9]{1,19}&limit=[1-9][0-9]{0,2}")
                    || template.body() != null || header(template, "Authorization") != null
                    || header(template, "TX_XID") != null || header(template, "Idempotency-Key") != null) {
                throw new IllegalArgumentException("product discovery snapshot request not allowed");
            }
            String requestId = header(template, ServiceRequestProof.REQUEST_ID);
            String trace = header(template, "traceparent");
            if (requestId == null || trace == null || keyId.isBlank() || privateKey.isBlank()) {
                throw new IllegalArgumentException("product discovery identity required");
            }
            var signed = new ServiceRequestProof.Request("roamly-product", caller, "GET",
                    uri.getRawPath(), query, requestId, trace, null, null, null, null);
            template.removeHeader(ServiceRequestProof.CALLER);
            template.removeHeader(ServiceRequestProof.TOKEN);
            template.header(ServiceRequestProof.CALLER, caller);
            template.header(ServiceRequestProof.TOKEN,
                    ServiceRequestProof.sign(privateKey, keyId, signed, Clock.systemUTC()));
        };
    }

    private static String header(RequestTemplate template, String name) {
        List<String> values = template.headers().entrySet().stream()
                .filter(entry -> entry.getKey().equalsIgnoreCase(name))
                .flatMap(entry -> entry.getValue().stream()).toList();
        if (values.size() > 1) throw new IllegalArgumentException("ambiguous snapshot context");
        return values.isEmpty() ? null : values.getFirst();
    }

    private static final class InternalDiscoverySnapshotPath {
        private static final String PRODUCTS = "/internal/v1/discovery/bootstrap/products";
    }
}
