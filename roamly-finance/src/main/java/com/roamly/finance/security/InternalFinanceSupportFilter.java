package com.roamly.finance.security;

import com.roamly.finance.repository.FinanceInternalRequestNonceRepository;

import com.roamly.infrastructure.security.ServiceRequestProof;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.PublicKey;
import java.time.Clock;
import java.util.Collections;
import java.util.HashMap;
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

/** 校验support查询finance退款上下文的身份、范围、正文签名和nonce。 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 7)
public class InternalFinanceSupportFilter extends OncePerRequestFilter {
    static final String SCOPE = "finance.support-context.read";
    static final String PATH = "/internal/v1/support/consumer-refund-context";
    static final String MERCHANT_PATH = "/internal/v1/support/merchant-refund-context";
    private static final Set<String> PATHS = Set.of(PATH, MERCHANT_PATH);
    private static final int MAX_BODY_BYTES = 1024;

    private record Trust(String caller, PublicKey key, Set<String> scopes) {}

    private final Map<String, Trust> keys;
    private final FinanceInternalRequestNonceRepository nonces;

    public InternalFinanceSupportFilter(
            @Value("${ray.internal.support-trusted-keys:{}}") String configuration,
            FinanceInternalRequestNonceRepository nonces) {
        this.nonces = nonces;
        var parsed = JsonMapper.builder().build().readTree(configuration);
        if (!parsed.isObject()) {
            throw new IllegalArgumentException("Trusted finance support keys must be an object");
        }
        var values = new HashMap<String, Trust>();
        for (var entry : parsed.properties()) {
            var node = entry.getValue();
            String caller = node.path("caller").asString();
            Set<String> scopes = node.path("scopes").valueStream()
                    .map(value -> value.asString()).collect(java.util.stream.Collectors.toUnmodifiableSet());
            if (!entry.getKey().matches("[A-Za-z0-9_-]{1,48}")
                    || !"roamly-support".equals(caller) || !scopes.equals(Set.of(SCOPE))) {
                throw new IllegalArgumentException("Invalid finance support service identity");
            }
            values.put(entry.getKey(), new Trust(caller,
                    ServiceRequestProof.publicKey(node.path("publicKey").asString()), scopes));
        }
        keys = Map.copyOf(values);
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !PATHS.contains(request.getRequestURI());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
            FilterChain chain) throws ServletException, IOException {
        for (String name : List.of(ServiceRequestProof.TOKEN, ServiceRequestProof.CALLER,
                ServiceRequestProof.REQUEST_ID, "traceparent")) {
            if (Collections.list(request.getHeaders(name)).size() != 1) {
                reject(response, 401, "INVALID_SERVICE_IDENTITY");
                return;
            }
        }
        if (!"POST".equals(request.getMethod()) || request.getQueryString() != null
                || request.getHeaders("Authorization").hasMoreElements()
                || request.getHeaders("TX_XID").hasMoreElements()
                || request.getHeaders("Idempotency-Key").hasMoreElements()) {
            reject(response, 403, "SERVICE_SCOPE_DENIED");
            return;
        }
        byte[] body = request.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
        if (body.length > MAX_BODY_BYTES) {
            reject(response, 413, "INTERNAL_REQUEST_TOO_LARGE");
            return;
        }
        String token = request.getHeader(ServiceRequestProof.TOKEN);
        String[] fields = token.split("\\.", -1);
        Trust trust = fields.length == 5 ? keys.get(fields[1]) : null;
        if (trust == null || !trust.caller().equals(request.getHeader(ServiceRequestProof.CALLER))
                || !trust.scopes().contains(SCOPE)) {
            reject(response, 401, "INVALID_SERVICE_IDENTITY");
            return;
        }
        String path = request.getRequestURI();
        var signed = new ServiceRequestProof.Request("roamly-finance", trust.caller(), "POST",
                path, null, request.getHeader(ServiceRequestProof.REQUEST_ID),
                request.getHeader("traceparent"), null, null, null, body);
        String nonce = ServiceRequestProof.verify(token, trust.key(), signed, Clock.systemUTC());
        if (nonce == null) {
            reject(response, 401, "INVALID_SERVICE_IDENTITY");
            return;
        }
        try {
            if (!nonces.claim(trust.caller(), nonce)) {
                reject(response, 401, "SERVICE_REQUEST_REPLAYED");
                return;
            }
        } catch (DataAccessException exception) {
            reject(response, 503, "SERVICE_IDENTITY_UNAVAILABLE");
            return;
        }
        request.setAttribute("roamly.service.caller", trust.caller());
        response.setHeader(ServiceRequestProof.REQUEST_ID, signed.requestId());
        response.setHeader("traceparent", signed.traceparent());
        chain.doFilter(withBody(request, body), response);
    }

    private HttpServletRequestWrapper withBody(HttpServletRequest request, byte[] body) {
        return new HttpServletRequestWrapper(request) {
            @Override public ServletInputStream getInputStream() {
                var input = new ByteArrayInputStream(body);
                return new ServletInputStream() {
                    @Override public int read() { return input.read(); }
                    @Override public boolean isFinished() { return input.available() == 0; }
                    @Override public boolean isReady() { return true; }
                    @Override public void setReadListener(ReadListener listener) {
                        throw new UnsupportedOperationException("Synchronous finance query only");
                    }
                };
            }
            @Override public BufferedReader getReader() {
                return new BufferedReader(new InputStreamReader(getInputStream(), StandardCharsets.UTF_8));
            }
        };
    }

    private void reject(HttpServletResponse response, int status, String code) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write("{\"code\":\"" + code
                + "\",\"message\":\"内部资金请求未通过验证\",\"fieldErrors\":[]}");
    }
}
