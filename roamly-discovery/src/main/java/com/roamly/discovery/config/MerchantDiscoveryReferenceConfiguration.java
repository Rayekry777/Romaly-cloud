package com.roamly.discovery.config;

import feign.Logger;
import feign.RequestInterceptor;
import feign.Retryer;
import com.roamly.infrastructure.security.ServiceRequestProof;
import java.net.URI;
import java.time.Clock;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;

/** Fails closed if the discovery client is ever pointed at a non-reference merchant route. */
public class MerchantDiscoveryReferenceConfiguration {
    private static final Set<String> GET_ROUTES = Set.of(
            "/internal/v1/discovery/cities", "/internal/v1/discovery/shop-types");
    private static final Set<String> FORBIDDEN_HEADERS = Set.of(
            "authorization", "x-roamly-service-token", "tx_xid", "idempotency-key");

    @Bean
    Retryer retryer() {
        return Retryer.NEVER_RETRY;
    }

    @Bean
    Logger.Level loggerLevel() {
        return Logger.Level.NONE;
    }

    @Bean
    RequestInterceptor discoveryReferenceBoundary(
            @Value("${ray.internal.discovery-reference.caller:roamly-discovery}") String caller,
            @Value("${ray.internal.discovery-reference.key-id:}") String keyId,
            @Value("${ray.internal.discovery-reference.private-key:}") String privateKey) {
        return template -> {
            String path = URI.create(template.url()).getPath();
            URI uri = URI.create(template.url());
            String query = uri.getRawQuery();
            boolean reference = GET_ROUTES.contains(path) && query == null;
            boolean location = "/internal/v1/discovery/location-context".equals(path)
                    && validLocationQuery(query);
            boolean bootstrap = "/internal/v1/discovery/bootstrap/shops".equals(path)
                    && validPageQuery(query);
            boolean allowed = "GET".equals(template.method()) && (reference || location || bootstrap)
                    && template.body() == null && "roamly-discovery".equals(caller);
            if (!allowed) {
                throw new IllegalStateException("merchant discovery reference route is not allowlisted");
            }
            if (template.headers().keySet().stream()
                    .map(header -> header.toLowerCase(Locale.ROOT)).anyMatch(FORBIDDEN_HEADERS::contains)) {
                throw new IllegalStateException("caller credentials are forbidden on merchant reference requests");
            }
            String requestId = header(template, ServiceRequestProof.REQUEST_ID);
            String traceparent = header(template, "traceparent");
            if (requestId == null || traceparent == null || keyId.isBlank() || privateKey.isBlank()) {
                throw new IllegalStateException("independent discovery service identity is required");
            }
            var signed = new ServiceRequestProof.Request("roamly-merchant", caller, "GET", path, query,
                    requestId, traceparent, null, null, null, null);
            template.removeHeader(ServiceRequestProof.CALLER);
            template.removeHeader(ServiceRequestProof.TOKEN);
            template.header(ServiceRequestProof.CALLER, caller);
            template.header(ServiceRequestProof.TOKEN,
                    ServiceRequestProof.sign(privateKey, keyId, signed, Clock.systemUTC()));
        };
    }

    private static boolean validLocationQuery(String query) {
        String number = "-?(?:[0-9]{1,3}(?:\\.[0-9]+)?|\\.[0-9]+)(?:[Ee][+-]?[0-9]+)?";
        return query != null && query.matches("longitude=" + number + "&latitude=" + number);
    }

    private static boolean validPageQuery(String query) {
        return query != null && query.matches("afterId=[0-9]{1,19}&limit=[1-9][0-9]{0,2}");
    }

    private static String header(feign.RequestTemplate template, String name) {
        List<String> values = template.headers().entrySet().stream()
                .filter(entry -> entry.getKey().equalsIgnoreCase(name))
                .flatMap(entry -> entry.getValue().stream()).toList();
        if (values.size() > 1) {
            throw new IllegalStateException("ambiguous internal request context");
        }
        return values.isEmpty() ? null : values.getFirst();
    }
}
