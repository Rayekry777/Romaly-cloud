package com.roamly.gateway.service;

import com.roamly.gateway.config.GatewayCorsConfiguration;
import com.roamly.gateway.security.DocumentationBoundaryFilter;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;

class GatewayPolicyConfigurationTest {

    @Test
    void wildcardCorsOriginIsRejectedAtStartup() {
        var configuration = new GatewayCorsConfiguration();
        assertThrows(IllegalStateException.class,
                () -> configuration.gatewayCorsWebFilter("https://app.example,*"));
    }

    @Test
    void productionBoundaryHidesDocumentationResources() {
        var filter = new DocumentationBoundaryFilter(false);
        for (String path : new String[]{"/doc.html", "/v3/api-docs",
                "/v3/api-docs/identity", "/webjars/knife4j.css",
                "/swagger-ui.html", "/swagger-ui/index.html"}) {
            var exchange = MockServerWebExchange.from(MockServerHttpRequest.get(path).build());
            var continued = new java.util.concurrent.atomic.AtomicBoolean();
            filter.filter(exchange, ignored -> {
                continued.set(true);
                return Mono.empty();
            }).block();
            assertTrue(!continued.get());
            assertTrue(exchange.getResponse().getStatusCode() == HttpStatus.NOT_FOUND);
        }
    }

    @Test
    void swaggerUiRemainsHiddenWhenKnife4jDocumentationIsEnabled() {
        var filter = new DocumentationBoundaryFilter(true);
        for (String path : new String[]{"/swagger-ui.html", "/swagger-ui/index.html"}) {
            var exchange = MockServerWebExchange.from(MockServerHttpRequest.get(path).build());
            filter.filter(exchange, ignored -> Mono.empty()).block();
            assertTrue(exchange.getResponse().getStatusCode() == HttpStatus.NOT_FOUND);
        }
    }
}
