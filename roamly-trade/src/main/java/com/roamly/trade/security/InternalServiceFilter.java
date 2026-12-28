package com.roamly.trade.security;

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
import java.time.Duration;
import java.util.Arrays;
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
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;

/** 对trade内部查询和退款命令执行调用方、签名、范围及nonce校验。 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class InternalServiceFilter extends OncePerRequestFilter {
    static final String LEARNING_SCOPE = "trade.learning.read";
    static final String VOICE_SCOPE = "trade.voice.propose";
    static final String ELIGIBILITY_SCOPE = "trade.consumption-eligibility.read";
    static final String PRODUCT_ORDER_SCOPE = "trade.product-order.read";
    static final String REFUND_WRITE_SCOPE = "trade.refund.write";
    static final String MANAGED_REFUND_WRITE_SCOPE = "trade.refund.managed.write";
    static final String REFUND_READ_SCOPE = "trade.refund.read";
    static final String FINANCE_SUMMARY_SCOPE = "trade.finance-summary.read";
    static final String SUPPORT_CONTEXT_SCOPE = "trade.support-context.read";
    private static final Set<String> SUPPORT_CONTEXT_PATHS = Set.of(
            "/internal/v1/support/consumer-trade-context",
            "/internal/v1/support/merchant-trade-context");
    private static final Set<String> REFUND_PATHS = Set.of(
            "/internal/v1/refunds/reservations", "/internal/v1/refunds/decisions",
            "/internal/v1/refunds/results");
    private static final String MANAGED_REFUND_PATH =
            "/internal/v1/refunds/managed-reservations";
    private static final Pattern REFUND_CANDIDATE_PATH = Pattern.compile(
            "/internal/v1/refunds/merchant-candidates/shops/[1-9][0-9]*/keys/[0-9]+/[a-f0-9]{64}");
    private static final Pattern REFUND_REFERENCE_PATH = Pattern.compile(
            "/internal/v1/refunds/order-references/[1-9][0-9]*(?:-[1-9][0-9]*){0,99}");
    private static final Pattern REFUND_CODE_PATH = Pattern.compile(
            "/internal/v1/refunds/voucher-code-resolutions/shops/[1-9][0-9]*/hashes/[a-f0-9]{64}");
    private static final Pattern CONSUMER_REFUND_ORDER_PATH = Pattern.compile(
            "/internal/v1/refund-read/consumers/[1-9][0-9]*/vouchers/[1-9][0-9]*/order");
    private static final int MAX_REFUND_BODY = 8192;

    private record Trust(String caller, PublicKey key, Set<String> scopes) {}
    private final Map<String, Trust> keys;
    private final StringRedisTemplate redis;

    public InternalServiceFilter(@Value("${ray.internal.trusted-keys}") String value,
            StringRedisTemplate redis) {
        this.redis = redis;
        var parsed = JsonMapper.builder().build().readTree(value);
        var map = new HashMap<String, Trust>();
        if (!parsed.isObject() || parsed.size() == 0) {
            throw new IllegalArgumentException("At least one trusted service key is required");
        }
        for (var entry : parsed.properties()) {
            var node = entry.getValue();
            var scopes = new HashSet<String>();
            node.path("scopes").forEach(v -> scopes.add(v.asString()));
            String caller = node.path("caller").asString();
            boolean merchant = caller.equals("roamly-merchant")
                    && scopes.equals(Set.of(ELIGIBILITY_SCOPE));
            boolean product = caller.equals("roamly-product")
                    && scopes.equals(Set.of(PRODUCT_ORDER_SCOPE));
            boolean finance = caller.equals("roamly-finance")
                    && (scopes.equals(Set.of(REFUND_WRITE_SCOPE))
                    || scopes.equals(Set.of(MANAGED_REFUND_WRITE_SCOPE))
                    || scopes.equals(Set.of(REFUND_READ_SCOPE))
                    || scopes.equals(Set.of(FINANCE_SUMMARY_SCOPE)));
            boolean voice = caller.equals("roamly-voice") && scopes.equals(Set.of(VOICE_SCOPE));
            boolean support = caller.equals("roamly-support")
                    && scopes.equals(Set.of(SUPPORT_CONTEXT_SCOPE));
            if (!entry.getKey().matches("[A-Za-z0-9_-]{1,48}")
                    || !merchant && !product && !finance && !support && !voice
                        && !(caller.equals("roamly-identity") && scopes.equals(Set.of(LEARNING_SCOPE)))) {
                throw new IllegalArgumentException("Invalid trade service identity");
            }
            map.put(entry.getKey(), new Trust(caller,
                    ServiceRequestProof.publicKey(node.path("publicKey").asString()),
                    Set.copyOf(scopes)));
        }
        keys = Map.copyOf(map);
    }

    @Override protected boolean shouldNotFilter(HttpServletRequest request) {
        // 独立只读端点由 SubscriptionProof 验签并原子去重。
        return !request.getRequestURI().startsWith("/internal")
                || request.getRequestURI().matches("/internal/v1/subscriptions/(PAY|ORDER|VOUCHER)/[1-9][0-9]*/[1-9][0-9]*");
    }

    @Override protected void doFilterInternal(HttpServletRequest request,
            HttpServletResponse response, FilterChain chain) throws ServletException, IOException {
        String path = request.getRequestURI();
        boolean refund = REFUND_PATHS.contains(path);
        boolean managedRefund = MANAGED_REFUND_PATH.equals(path);
        boolean refundCommand = refund || managedRefund;
        boolean refundRead = REFUND_CANDIDATE_PATH.matcher(path).matches()
                || REFUND_REFERENCE_PATH.matcher(path).matches()
                || REFUND_CODE_PATH.matcher(path).matches()
                || CONSUMER_REFUND_ORDER_PATH.matcher(path).matches();
        boolean voice = "/internal/v1/voice/proposals".equals(path);
        boolean supportContext = SUPPORT_CONTEXT_PATHS.contains(path);
        for (String name : List.of(ServiceRequestProof.TOKEN, ServiceRequestProof.CALLER,
                ServiceRequestProof.REQUEST_ID, "traceparent")) {
            if (Collections.list(request.getHeaders(name)).size() != 1) {
                reject(response, 401, "INVALID_SERVICE_IDENTITY"); return;
            }
        }
        response.setHeader(ServiceRequestProof.REQUEST_ID,
                request.getHeader(ServiceRequestProof.REQUEST_ID));
        response.setHeader("traceparent", request.getHeader("traceparent"));
        int idempotencyHeaders = Collections.list(request.getHeaders("Idempotency-Key")).size();
        int xidHeaders = Collections.list(request.getHeaders("TX_XID")).size();
        if (request.getQueryString() != null || (!voice && hasAny(request, "Authorization"))
                || voice && (Collections.list(request.getHeaders("Authorization")).size() != 1
                    || !request.getHeader("Authorization").startsWith("Bearer "))
                || refundCommand && (!"POST".equals(request.getMethod())
                    || idempotencyHeaders != 1 || xidHeaders != 1)
                || (supportContext || voice) && (!"POST".equals(request.getMethod())
                    || idempotencyHeaders != 0 || xidHeaders != 0)
                || !refundCommand && !supportContext && !voice && (!"GET".equals(request.getMethod())
                    || idempotencyHeaders != 0 || xidHeaders != 0)) {
            reject(response, 403, "SERVICE_SCOPE_DENIED"); return;
        }
        String idempotencyKey = refundCommand ? request.getHeader("Idempotency-Key") : null;
        String xid = refundCommand ? request.getHeader("TX_XID") : null;
        if (refundCommand && (!idempotencyKey.matches("[A-Za-z0-9._:-]{8,128}")
                || !xid.matches("[A-Za-z0-9:._-]{1,128}"))) {
            reject(response, 400, "INVALID_REFUND_COMMAND_CONTEXT"); return;
        }

        String token = request.getHeader(ServiceRequestProof.TOKEN);
        String[] fields = token.split("\\.", -1);
        Trust trust = fields.length == 5 ? keys.get(fields[1]) : null;
        if (trust == null || !trust.caller().equals(request.getHeader(ServiceRequestProof.CALLER))) {
            reject(response, 401, "INVALID_SERVICE_IDENTITY"); return;
        }
        boolean bodyRequest = refundCommand || supportContext || voice;
        byte[] body = request.getInputStream().readNBytes(bodyRequest ? MAX_REFUND_BODY + 1 : 1);
        if ((!bodyRequest && body.length != 0) || body.length > MAX_REFUND_BODY) {
            reject(response, bodyRequest ? 413 : 403,
                    bodyRequest ? "INTERNAL_REQUEST_TOO_LARGE" : "SERVICE_SCOPE_DENIED"); return;
        }
        var signed = new ServiceRequestProof.Request("roamly-trade", trust.caller(),
                request.getMethod(), path, null, request.getHeader(ServiceRequestProof.REQUEST_ID),
                request.getHeader("traceparent"), voice ? request.getHeader("Authorization") : null, xid, idempotencyKey, body);
        String nonce = ServiceRequestProof.verify(token, trust.key(), signed, Clock.systemUTC());
        if (nonce == null) { reject(response, 401, "INVALID_SERVICE_IDENTITY"); return; }

        boolean eligibility = path.matches(
                "/internal/v1/consumption-eligibility/users/[1-9][0-9]*/shops/[1-9][0-9]*")
                && trust.caller().equals("roamly-merchant")
                && trust.scopes().contains(ELIGIBILITY_SCOPE);
        boolean productOrder = path.matches("/internal/v1/products/[1-9][0-9]*/order-existence")
                && trust.caller().equals("roamly-product")
                && trust.scopes().contains(PRODUCT_ORDER_SCOPE);
        boolean refundWrite = refund && trust.caller().equals("roamly-finance")
                && trust.scopes().contains(REFUND_WRITE_SCOPE);
        boolean managedRefundWrite = managedRefund && trust.caller().equals("roamly-finance")
                && trust.scopes().contains(MANAGED_REFUND_WRITE_SCOPE);
        boolean refundReader = refundRead && trust.caller().equals("roamly-finance")
                && trust.scopes().contains(REFUND_READ_SCOPE);
        boolean financeSummary = path.matches(
                "/internal/v1/finance/shops/[1-9][0-9]*/days/[0-9]{4}-[0-9]{2}-[0-9]{2}/redemptions")
                && trust.caller().equals("roamly-finance")
                && trust.scopes().contains(FINANCE_SUMMARY_SCOPE);
        boolean supportRead = supportContext && trust.caller().equals("roamly-support")
                && trust.scopes().contains(SUPPORT_CONTEXT_SCOPE);
        if (!eligibility && !productOrder && !refundWrite && !managedRefundWrite && !refundReader
                && !financeSummary && !supportRead
                && !(path.matches("/internal/v1/learning/users/[1-9][0-9]{0,18}/usage")
                    && trust.caller().equals("roamly-identity") && trust.scopes().contains(LEARNING_SCOPE))
                && !(voice && trust.caller().equals("roamly-voice") && trust.scopes().contains(VOICE_SCOPE))) {
            reject(response, 403, "SERVICE_SCOPE_DENIED"); return;
        }
        try {
            if (!Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(
                    "roamly:trade:service-nonce:" + nonce, "1", Duration.ofSeconds(65)))) {
                reject(response, 401, "SERVICE_REQUEST_REPLAYED"); return;
            }
        } catch (org.springframework.dao.DataAccessException exception) {
            reject(response, 503, "SERVICE_IDENTITY_UNAVAILABLE"); return;
        }
        request.setAttribute("roamly.service.caller", trust.caller());
        chain.doFilter(bodyRequest ? withBody(request, body) : request, response);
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
                        throw new UnsupportedOperationException("Synchronous trade command only");
                    }
                };
            }
            @Override public BufferedReader getReader() {
                return new BufferedReader(new InputStreamReader(
                        getInputStream(), StandardCharsets.UTF_8));
            }
        };
    }

    private boolean hasAny(HttpServletRequest request, String... names) {
        return Arrays.stream(names).anyMatch(name -> request.getHeaders(name).hasMoreElements());
    }

    private void reject(HttpServletResponse response, int status, String code) throws IOException {
        response.setStatus(status); response.setContentType("application/json");
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write("{\"code\":\"" + code
                + "\",\"message\":\"内部服务请求未通过验证\",\"fieldErrors\":[]}");
    }
}
