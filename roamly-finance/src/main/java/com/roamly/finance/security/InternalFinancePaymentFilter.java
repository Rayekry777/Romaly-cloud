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

/** 校验trade调用finance支付与核销命令的身份、范围、正文签名和nonce。 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 8)
public class InternalFinancePaymentFilter extends OncePerRequestFilter {
    static final String WRITE_SCOPE = "finance.payment.write";
    static final String REDEMPTION_SCOPE = "finance.redemption.write";
    private static final String CAPTURE_PATH = "/internal/v1/payments/captures";
    private static final String RECOGNITION_PATH = "/internal/v1/redemptions/recognitions";
    private static final String REVERSAL_PATH = "/internal/v1/redemptions/reversals";
    private static final Pattern RESOLUTION_PATH = Pattern.compile(
            "/internal/v1/payments/orders/[1-9][0-9]{0,18}/resolutions/[a-f0-9]{64}");
    private static final int MAX_BODY_BYTES = 2048;

    private record Trust(String caller, PublicKey key, Set<String> scopes) {}

    private final Map<String, Trust> keys;
    private final FinanceInternalRequestNonceRepository nonces;

    /** 解析受信公钥；配置错误直接阻止finance启动。 */
    public InternalFinancePaymentFilter(
            @Value("${ray.internal.payment-trusted-keys:{}}") String configuration,
            FinanceInternalRequestNonceRepository nonces) {
        this.nonces = nonces;
        var parsed = JsonMapper.builder().build().readTree(configuration);
        if (!parsed.isObject()) {
            throw new IllegalArgumentException("Trusted finance payment keys must be an object");
        }
        var values = new HashMap<String, Trust>();
        for (var entry : parsed.properties()) {
            var node = entry.getValue();
            var scopes = new HashSet<String>();
            node.path("scopes").forEach(scope -> scopes.add(scope.asString()));
            String caller = node.path("caller").asString();
            if (!entry.getKey().matches("[A-Za-z0-9_-]{1,48}")
                    || !"roamly-trade".equals(caller) || scopes.size() != 1
                    || !Set.of(WRITE_SCOPE, REDEMPTION_SCOPE).containsAll(scopes)) {
                throw new IllegalArgumentException("Invalid finance payment service identity");
            }
            values.put(entry.getKey(), new Trust(caller,
                    ServiceRequestProof.publicKey(node.path("publicKey").asString()),
                    Set.copyOf(scopes)));
        }
        keys = Map.copyOf(values);
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        return !CAPTURE_PATH.equals(path) && !RECOGNITION_PATH.equals(path)
                && !REVERSAL_PATH.equals(path)
                && !RESOLUTION_PATH.matcher(path).matches();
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
        String path = request.getRequestURI();
        boolean capture = CAPTURE_PATH.equals(path);
        boolean recognition = RECOGNITION_PATH.equals(path);
        boolean reversal = REVERSAL_PATH.equals(path);
        boolean command = capture || recognition || reversal;
        int idempotencyHeaders = Collections.list(request.getHeaders("Idempotency-Key")).size();
        if (command && idempotencyHeaders != 1 || !command && idempotencyHeaders != 0) {
            reject(response, 400, "INVALID_IDEMPOTENCY_KEY");
            return;
        }
        List<String> xids = Collections.list(request.getHeaders("TX_XID"));
        String xid = xids.isEmpty() ? null : xids.getFirst();
        boolean allowedMethod = command ? "POST".equals(request.getMethod()) : "GET".equals(request.getMethod());
        if (!allowedMethod || request.getQueryString() != null
                || request.getHeader("Authorization") != null || xids.stream().distinct().count() > 1
                || xid != null && !xid.matches("[A-Za-z0-9:._-]{1,128}")) {
            reject(response, 403, "SERVICE_SCOPE_DENIED");
            return;
        }
        String idempotencyKey = request.getHeader("Idempotency-Key");
        if (command && !idempotencyKey.matches("[A-Za-z0-9._:-]{8,128}")) {
            reject(response, 400, "INVALID_IDEMPOTENCY_KEY");
            return;
        }
        String token = request.getHeader(ServiceRequestProof.TOKEN);
        String[] fields = token.split("\\.", -1);
        Trust trust = fields.length == 5 ? keys.get(fields[1]) : null;
        if (trust == null || !trust.caller().equals(request.getHeader(ServiceRequestProof.CALLER))) {
            reject(response, 401, "INVALID_SERVICE_IDENTITY");
            return;
        }
        byte[] body = request.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
        if (body.length > MAX_BODY_BYTES) {
            reject(response, 413, "FINANCE_COMMAND_TOO_LARGE");
            return;
        }
        if (!command && body.length != 0) {
            reject(response, 403, "SERVICE_SCOPE_DENIED");
            return;
        }
        var signed = new ServiceRequestProof.Request("roamly-finance", trust.caller(),
                request.getMethod(), path, null,
                request.getHeader(ServiceRequestProof.REQUEST_ID), request.getHeader("traceparent"),
                null, xid, idempotencyKey, body);
        String nonce = ServiceRequestProof.verify(token, trust.key(), signed, Clock.systemUTC());
        if (nonce == null) {
            reject(response, 401, "INVALID_SERVICE_IDENTITY");
            return;
        }
        String requiredScope = recognition || reversal ? REDEMPTION_SCOPE : WRITE_SCOPE;
        if (!trust.scopes().contains(requiredScope)) {
            reject(response, 403, "SERVICE_SCOPE_DENIED");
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
            @Override
            public ServletInputStream getInputStream() {
                var input = new ByteArrayInputStream(body);
                return new ServletInputStream() {
                    @Override public int read() { return input.read(); }
                    @Override public boolean isFinished() { return input.available() == 0; }
                    @Override public boolean isReady() { return true; }
                    @Override public void setReadListener(ReadListener listener) {
                        throw new UnsupportedOperationException("Synchronous finance command only");
                    }
                };
            }

            @Override
            public BufferedReader getReader() {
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
