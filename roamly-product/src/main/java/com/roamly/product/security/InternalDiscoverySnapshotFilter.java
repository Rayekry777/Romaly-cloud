package com.roamly.product.security;

import com.roamly.product.repository.ProductInternalRequestNonceRepository;

import com.roamly.infrastructure.security.ServiceRequestProof;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.security.PublicKey;
import java.time.Clock;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;

/** Dedicated discovery bootstrap identity; never accepts trade context or request bodies. */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 7)
public class InternalDiscoverySnapshotFilter extends OncePerRequestFilter {
    static final String PATH = "/internal/v1/discovery/bootstrap/products";
    static final String SCOPE = "product.discovery.snapshot-read";
    private final Map<String, PublicKey> keys;
    private final ProductInternalRequestNonceRepository nonces;

    public InternalDiscoverySnapshotFilter(
            @Value("${ray.internal.discovery-trusted-keys:{}}") String configuration,
            ProductInternalRequestNonceRepository nonces) {
        this.nonces = nonces;
        var parsed = JsonMapper.builder().build().readTree(configuration);
        if (!parsed.isObject()) throw new IllegalArgumentException("Discovery trust must be an object");
        var values = new java.util.HashMap<String, PublicKey>();
        for (var entry : parsed.properties()) {
            var value = entry.getValue();
            List<String> scopes = value.path("scopes").valueStream().map(node -> node.asString()).toList();
            if (!entry.getKey().matches("[A-Za-z0-9_-]{1,48}")
                    || !"roamly-discovery".equals(value.path("caller").asString())
                    || !scopes.equals(List.of(SCOPE))) {
                throw new IllegalArgumentException("Invalid discovery service identity");
            }
            values.put(entry.getKey(), ServiceRequestProof.publicKey(value.path("publicKey").asString()));
        }
        keys = Map.copyOf(values);
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !PATH.equals(request.getRequestURI());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
            FilterChain chain) throws ServletException, IOException {
        for (String name : List.of(ServiceRequestProof.TOKEN, ServiceRequestProof.CALLER,
                ServiceRequestProof.REQUEST_ID, "traceparent")) {
            if (Collections.list(request.getHeaders(name)).size() != 1) {
                reject(response, 401, "INVALID_SERVICE_IDENTITY"); return;
            }
        }
        String query = request.getQueryString();
        if (!"GET".equals(request.getMethod()) || query == null
                || !query.matches("afterId=[0-9]{1,19}&limit=[1-9][0-9]{0,2}")
                || request.getInputStream().read() != -1 || request.getHeader("Authorization") != null
                || request.getHeader("TX_XID") != null || request.getHeader("Idempotency-Key") != null) {
            reject(response, 403, "SERVICE_SCOPE_DENIED"); return;
        }
        String token = request.getHeader(ServiceRequestProof.TOKEN);
        String[] parts = token.split("\\.", -1);
        PublicKey key = parts.length == 5 ? keys.get(parts[1]) : null;
        if (key == null || !"roamly-discovery".equals(request.getHeader(ServiceRequestProof.CALLER))) {
            reject(response, 401, "INVALID_SERVICE_IDENTITY"); return;
        }
        var signed = new ServiceRequestProof.Request("roamly-product", "roamly-discovery", "GET", PATH,
                query, request.getHeader(ServiceRequestProof.REQUEST_ID), request.getHeader("traceparent"),
                null, null, null, null);
        String nonce = ServiceRequestProof.verify(token, key, signed, Clock.systemUTC());
        if (nonce == null) { reject(response, 401, "INVALID_SERVICE_IDENTITY"); return; }
        try {
            if (!nonces.claim("roamly-discovery", nonce)) {
                reject(response, 401, "SERVICE_REQUEST_REPLAYED"); return;
            }
        } catch (DataAccessException exception) {
            reject(response, 503, "SERVICE_IDENTITY_UNAVAILABLE"); return;
        }
        request.setAttribute("roamly.service.caller", "roamly-discovery");
        response.setHeader(ServiceRequestProof.REQUEST_ID, signed.requestId());
        response.setHeader("traceparent", signed.traceparent());
        chain.doFilter(request, response);
    }

    private static void reject(HttpServletResponse response, int status, String code) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write("{\"code\":\"" + code
                + "\",\"message\":\"内部发现快照请求未通过验证\",\"fieldErrors\":[]}");
    }
}
