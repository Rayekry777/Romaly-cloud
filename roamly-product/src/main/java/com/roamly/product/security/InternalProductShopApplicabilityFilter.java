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
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;

/** 适用门店只读能力使用独立merchant信任目录与多实例nonce，不扩大trade范围。 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 7)
public class InternalProductShopApplicabilityFilter extends OncePerRequestFilter {
    static final String SCOPE = "product.shop-applicability.read";
    private record Trust(PublicKey key) {}
    private final Map<String, Trust> keys;
    private final ProductInternalRequestNonceRepository nonces;

    public InternalProductShopApplicabilityFilter(
            @Value("${ray.internal.product-shop-applicability-trusted-keys:{}}") String configuration,
            ProductInternalRequestNonceRepository nonces) {
        this.nonces = nonces;
        var json = JsonMapper.builder().build().readTree(configuration);
        if (!json.isObject()) throw new IllegalArgumentException("Applicability trust must be an object");
        var parsed = new HashMap<String, Trust>();
        for (var entry : json.properties()) {
            var node = entry.getValue();
            var scopes = new HashSet<String>(); node.path("scopes").forEach(value -> scopes.add(value.asString()));
            if (!entry.getKey().matches("[A-Za-z0-9_-]{1,48}") || !"roamly-merchant".equals(node.path("caller").asString())
                    || !scopes.equals(Set.of(SCOPE))) throw new IllegalArgumentException("Invalid applicability identity");
            parsed.put(entry.getKey(), new Trust(ServiceRequestProof.publicKey(node.path("publicKey").asString())));
        }
        keys = Map.copyOf(parsed);
    }

    @Override protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().matches("/internal/v1/products/[^/]+/applicable-shops");
    }

    @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
            FilterChain chain) throws ServletException, IOException {
        for (String name : List.of(ServiceRequestProof.TOKEN, ServiceRequestProof.CALLER,
                ServiceRequestProof.REQUEST_ID, "traceparent")) {
            if (Collections.list(request.getHeaders(name)).size() != 1) {
                reject(response, 401, "INVALID_SERVICE_IDENTITY"); return;
            }
        }
        if (!"GET".equals(request.getMethod()) || request.getQueryString() != null
                || request.getHeader("Authorization") != null || request.getHeader("TX_XID") != null
                || request.getHeader("Idempotency-Key") != null || request.getInputStream().read() != -1) {
            reject(response, 403, "SERVICE_SCOPE_DENIED"); return;
        }
        String[] fields = request.getHeader(ServiceRequestProof.TOKEN).split("\\.", -1);
        Trust trust = fields.length == 5 ? keys.get(fields[1]) : null;
        if (trust == null || !"roamly-merchant".equals(request.getHeader(ServiceRequestProof.CALLER))) {
            reject(response, 401, "INVALID_SERVICE_IDENTITY"); return;
        }
        var signed = new ServiceRequestProof.Request("roamly-product", "roamly-merchant", "GET",
                request.getRequestURI(), null, request.getHeader(ServiceRequestProof.REQUEST_ID),
                request.getHeader("traceparent"), null, null, null, new byte[0]);
        String nonce = ServiceRequestProof.verify(request.getHeader(ServiceRequestProof.TOKEN), trust.key(), signed, Clock.systemUTC());
        if (nonce == null) { reject(response, 401, "INVALID_SERVICE_IDENTITY"); return; }
        try {
            if (!nonces.claim("roamly-merchant", nonce)) { reject(response, 401, "SERVICE_REQUEST_REPLAYED"); return; }
        } catch (DataAccessException exception) { reject(response, 503, "SERVICE_IDENTITY_UNAVAILABLE"); return; }
        response.setHeader(ServiceRequestProof.REQUEST_ID, signed.requestId());
        response.setHeader("traceparent", signed.traceparent());
        request.setAttribute("roamly.service.caller", "roamly-merchant");
        chain.doFilter(request, response);
    }

    private void reject(HttpServletResponse response, int status, String code) throws IOException {
        response.setStatus(status); response.setContentType("application/json"); response.setCharacterEncoding("UTF-8");
        response.getWriter().write("{\"code\":\"" + code + "\",\"message\":\"内部商品请求未通过验证\",\"fieldErrors\":[]}");
    }
}
