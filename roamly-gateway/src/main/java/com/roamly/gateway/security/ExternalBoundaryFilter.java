package com.roamly.gateway.security;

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
    private final com.roamly.infrastructure.security.GatewayAddressProof addressProof;
    public ExternalBoundaryFilter(@org.springframework.beans.factory.annotation.Value("${ray.gateway.forwarding-key}") String key) {
        this.addressProof = new com.roamly.infrastructure.security.GatewayAddressProof(key, java.time.Clock.systemUTC());
    }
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
        var peer=exchange.getRequest().getRemoteAddress();
        if (peer==null || peer.getAddress()==null) {
            exchange.getResponse().setStatusCode(HttpStatus.BAD_REQUEST);
            return exchange.getResponse().setComplete();
        }
        String address=peer.getAddress().getHostAddress();
        String path=exchange.getRequest().getURI().getRawPath();
        String downstreamPath=path.startsWith("/api/") ? path.substring(4) : path;
        String proof=addressProof.sign(exchange.getRequest().getMethod().name(),downstreamPath,
            exchange.getRequest().getURI().getRawQuery(),address,requestId,
            exchange.getRequest().getHeaders().getFirst("Authorization"));
        var request=exchange.getRequest().mutate().headers(headers -> {
            INTERNAL_HEADERS.forEach(headers::remove);
            new java.util.ArrayList<>(headers.headerNames()).stream()
                .filter(name -> name.toLowerCase(Locale.ROOT).startsWith("x-roamly-internal-"))
                .forEach(headers::remove);
            headers.set(REQUEST_ID,requestId);
            headers.set(com.roamly.infrastructure.security.GatewayAddressProof.ADDRESS,address);
            headers.set(com.roamly.infrastructure.security.GatewayAddressProof.PROOF,proof);
        }).build();
        return chain.filter(exchange.mutate().request(request).build());
    }
}
