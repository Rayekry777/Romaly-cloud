package com.roamly.gateway;

import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.core.Ordered;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

/** Removes client-supplied internal authority and rejects internal or ambiguously encoded paths. */
@Component
public class ExternalBoundaryFilter implements WebFilter, Ordered {
    public static final String REQUEST_ID = "X-Roamly-Request-Id";
    private static final List<String> INTERNAL_HEADERS = List.of("X-Roamly-Service-Token", "X-Roamly-Caller",
            "X-Roamly-Actor", "X-Roamly-Actor-Id", "X-Roamly-Actor-Role", "TX_XID", "TX_BRANCH_ID",
            "X-Forwarded-For", "X-Forwarded-Host", "X-Forwarded-Port", "X-Forwarded-Proto", "Forwarded");

    /** Runs before route lookup, including when no route matches. */
    @Override public int getOrder() { return Ordered.HIGHEST_PRECEDENCE; }

    /** Preserves the external bearer for domain validation but never grants internal service identity. */
    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        String raw=exchange.getRequest().getURI().getRawPath().toLowerCase(Locale.ROOT);
        String id=exchange.getRequest().getHeaders().getFirst(REQUEST_ID);
        if (id==null || !id.matches("[A-Za-z0-9._:-]{1,128}")) id=UUID.randomUUID().toString();
        exchange.getResponse().getHeaders().set(REQUEST_ID,id);
        if (raw.startsWith("/internal") || raw.startsWith("/api/internal") || raw.contains("%")
                || raw.contains(";") || raw.contains("\\") || raw.contains("//")
                || raw.contains("/../") || raw.contains("/./")) {
            exchange.getResponse().setStatusCode(HttpStatus.NOT_FOUND);
            return exchange.getResponse().setComplete();
        }
        String requestId=id;
        var request=exchange.getRequest().mutate().headers(headers -> {
            INTERNAL_HEADERS.forEach(headers::remove);
            new java.util.ArrayList<>(headers.headerNames()).stream()
                .filter(name -> name.toLowerCase(Locale.ROOT).startsWith("x-roamly-internal-"))
                .forEach(headers::remove);
            headers.set(REQUEST_ID,requestId);
        }).build();
        return chain.filter(exchange.mutate().request(request).build());
    }
}
