package com.roamly.gateway.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

/** Hides API documentation and its static UI resources unless explicitly enabled. */
@Component
public class DocumentationBoundaryFilter implements WebFilter, Ordered {
    private final boolean enabled;

    public DocumentationBoundaryFilter(
            @Value("${ray.gateway.docs.enabled:false}") boolean enabled) {
        this.enabled = enabled;
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 10;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        String path = exchange.getRequest().getURI().getPath();
        boolean swaggerUi = path.equals("/swagger-ui.html") || path.startsWith("/swagger-ui/");
        boolean disabledDocumentation = !enabled && (path.equals("/doc.html")
                || path.startsWith("/v3/api-docs") || path.startsWith("/webjars/"));
        if (swaggerUi || disabledDocumentation) {
            exchange.getResponse().setStatusCode(HttpStatus.NOT_FOUND);
            return exchange.getResponse().setComplete();
        }
        return chain.filter(exchange);
    }
}
