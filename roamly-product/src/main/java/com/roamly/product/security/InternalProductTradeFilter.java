package com.roamly.product.security;

import com.roamly.product.repository.ProductInternalRequestNonceRepository;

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
import java.security.PublicKey;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;

/** 对product交易内部接口校验trade身份、权限、正文签名和nonce。 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 8)
public class InternalProductTradeFilter extends OncePerRequestFilter {
    static final String READ_SCOPE = "product.trade.read";
    static final String WRITE_SCOPE = "product.trade.write";
    private static final Pattern SNAPSHOT = Pattern.compile(
            "/internal/v1/products/(?:[1-9][0-9]*/(?:(?:purchase|redemption)-snapshot|order-summary)"
                    + "|order-presentations/[1-9][0-9]*(?:-[1-9][0-9]*){0,99})");
    private static final Pattern RESERVE = Pattern.compile(
            "/internal/v1/products/[1-9][0-9]*/stock-reservations");
    private static final Pattern RESTORE = Pattern.compile(
            "/internal/v1/products/[1-9][0-9]*/stock-restorations");
    private static final Pattern SOLD = Pattern.compile(
            "/internal/v1/products/[1-9][0-9]*/sales-confirmations");
    private static final Pattern GLOBAL_COMMIT = Pattern.compile(
            "/internal/v1/products/outbox/global-commits");
    private record Trust(String caller, PublicKey key, Set<String> scopes) {}

    private final Map<String, Trust> keys;
    private final ProductInternalRequestNonceRepository nonces;

    public InternalProductTradeFilter(
            @Value("${ray.internal.product-trade-trusted-keys:{}}") String configuration,
            ProductInternalRequestNonceRepository nonces) {
        this.nonces = nonces;
        var parsed = JsonMapper.builder().build().readTree(configuration);
        if (!parsed.isObject()) throw new IllegalArgumentException("Trusted product keys must be an object");
        var values = new HashMap<String, Trust>();
        for (var entry : parsed.properties()) {
            var node = entry.getValue();
            var scopes = new HashSet<String>();
            node.path("scopes").forEach(scope -> scopes.add(scope.asString()));
            String caller = node.path("caller").asString();
            if (!entry.getKey().matches("[A-Za-z0-9_-]{1,48}")
                    || !"roamly-trade".equals(caller)
                    || scopes.isEmpty() || !Set.of(READ_SCOPE, WRITE_SCOPE).containsAll(scopes)) {
                throw new IllegalArgumentException("Invalid product trade service identity");
            }
            values.put(entry.getKey(), new Trust(caller,
                    ServiceRequestProof.publicKey(node.path("publicKey").asString()), Set.copyOf(scopes)));
        }
        keys = Map.copyOf(values);
    }

    @Override protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        return !SNAPSHOT.matcher(path).matches() && !RESERVE.matcher(path).matches()
                && !RESTORE.matcher(path).matches() && !SOLD.matcher(path).matches()
                && !GLOBAL_COMMIT.matcher(path).matches();
    }

    @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
            FilterChain chain) throws ServletException, IOException {
        String path = request.getRequestURI();
        boolean read = SNAPSHOT.matcher(path).matches();
        boolean globalCommit = GLOBAL_COMMIT.matcher(path).matches();
        boolean command = !read;
        for (String name : List.of(ServiceRequestProof.TOKEN, ServiceRequestProof.CALLER,
                ServiceRequestProof.REQUEST_ID, "traceparent")) {
            if (Collections.list(request.getHeaders(name)).size() != 1) {
                reject(response, 401, "INVALID_SERVICE_IDENTITY"); return;
            }
        }
        int keys = Collections.list(request.getHeaders("Idempotency-Key")).size();
        if ((command && keys != 1) || (read && keys != 0)) {
            reject(response, 400, "INVALID_IDEMPOTENCY_KEY"); return;
        }
        String xid = request.getHeader("TX_XID");
        if (!(read ? "GET" : "POST").equals(request.getMethod()) || request.getQueryString() != null
                || request.getHeader("Authorization") != null || read && xid != null
                || globalCommit && xid != null
                || xid != null && !xid.matches("[A-Za-z0-9:._-]{1,128}")) {
            reject(response, 403, "SERVICE_SCOPE_DENIED"); return;
        }
        String token = request.getHeader(ServiceRequestProof.TOKEN);
        String[] fields = token.split("\\.", -1);
        Trust trust = fields.length == 5 ? this.keys.get(fields[1]) : null;
        if (trust == null || !trust.caller().equals(request.getHeader(ServiceRequestProof.CALLER))) {
            reject(response, 401, "INVALID_SERVICE_IDENTITY"); return;
        }
        String idempotencyKey = request.getHeader("Idempotency-Key");
        if (command && !idempotencyKey.matches("[A-Za-z0-9._:-]{8,128}")) {
            reject(response, 400, "INVALID_IDEMPOTENCY_KEY"); return;
        }
        byte[] body = read ? request.getInputStream().readNBytes(1) : request.getInputStream().readNBytes(1025);
        if ((read && body.length != 0) || body.length > 1024) {
            reject(response, read ? 403 : 413, read ? "SERVICE_SCOPE_DENIED" : "PRODUCT_COMMAND_TOO_LARGE"); return;
        }
        var signed = new ServiceRequestProof.Request("roamly-product", trust.caller(), request.getMethod(),
                path, null, request.getHeader(ServiceRequestProof.REQUEST_ID), request.getHeader("traceparent"),
                null, xid, idempotencyKey, body);
        String nonce = ServiceRequestProof.verify(token, trust.key(), signed, Clock.systemUTC());
        if (nonce == null) { reject(response, 401, "INVALID_SERVICE_IDENTITY"); return; }
        String required = read ? READ_SCOPE : WRITE_SCOPE;
        if (!trust.scopes().contains(required)) { reject(response, 403, "SERVICE_SCOPE_DENIED"); return; }
        try {
            if (!nonces.claim(trust.caller(), nonce)) {
                reject(response, 401, "SERVICE_REQUEST_REPLAYED"); return;
            }
        } catch (DataAccessException exception) {
            reject(response, 503, "SERVICE_IDENTITY_UNAVAILABLE"); return;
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
                        throw new UnsupportedOperationException("Synchronous product command only");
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
                + "\",\"message\":\"内部商品请求未通过验证\",\"fieldErrors\":[]}");
    }
}
