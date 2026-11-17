package com.roamly.gateway.config;

import com.roamly.gateway.security.ExternalBoundaryFilter;

import java.util.Arrays;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.reactive.CorsWebFilter;
import org.springframework.web.cors.reactive.UrlBasedCorsConfigurationSource;

/** Applies an explicit browser-origin allowlist at the only external entry point. */
@Configuration
public class GatewayCorsConfiguration {

    /** Builds fail-closed CORS policy; wildcard origins are never accepted. */
    @Bean
    public CorsWebFilter gatewayCorsWebFilter(
            @Value("${ray.gateway.cors.allowed-origins:}") String configuredOrigins) {
        List<String> origins = Arrays.stream(configuredOrigins.split(","))
                .map(String::trim)
                .filter(value -> !value.isEmpty())
                .distinct()
                .toList();
        if (origins.stream().anyMatch("*"::equals)) {
            throw new IllegalStateException("Gateway CORS requires explicit origins");
        }
        var configuration = new CorsConfiguration();
        configuration.setAllowedOrigins(origins);
        configuration.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        configuration.setAllowedHeaders(List.of("Authorization", "Content-Type", "Idempotency-Key",
                ExternalBoundaryFilter.REQUEST_ID));
        configuration.setExposedHeaders(List.of(ExternalBoundaryFilter.REQUEST_ID));
        configuration.setAllowCredentials(true);
        configuration.setMaxAge(3600L);
        var source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", configuration);
        return new CorsWebFilter(source);
    }
}
