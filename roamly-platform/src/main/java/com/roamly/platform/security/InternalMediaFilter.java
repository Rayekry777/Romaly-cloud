package com.roamly.platform.security;

import com.roamly.platform.repository.InternalRequestNonceRepository;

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
import java.time.Clock;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;

/** 入驻媒体内部命令的服务身份、范围、正文绑定与多实例防重放门禁。 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 9)
@ConditionalOnProperty(prefix = "ray.storage", name = "enabled", havingValue = "true")
public class InternalMediaFilter extends OncePerRequestFilter {
    public static final String RENEW_PATH = "/internal/v1/business-media/application-draft-renewals";
    public static final String BIND_PATH = "/internal/v1/business-media/application-bindings";
    public static final String SNAPSHOT_PATH = "/internal/v1/business-media/application-snapshots";
    public static final String AVATAR_BIND_PATH = "/internal/v1/business-media/merchant-avatar-bindings";
    public static final String AVATAR_RELEASE_PATH = "/internal/v1/business-media/merchant-avatar-releases";
    public static final String REVIEW_PREPARE_PATH = "/internal/v1/review-media/binding-preparations";
    public static final String REVIEW_COMMIT_PATH = "/internal/v1/review-media/binding-commits";
    public static final String REVIEW_ROLLBACK_PATH = "/internal/v1/review-media/binding-rollbacks";
    public static final String REVIEW_SNAPSHOT_PATH = "/internal/v1/review-media/binding-snapshots";
    public static final String POST_SUMMARY_PATH = "/internal/v1/post-media/summaries";
    public static final String POST_PREPARE_PATH = "/internal/v1/post-media/binding-preparations";
    public static final String POST_COMMIT_PATH = "/internal/v1/post-media/binding-commits";
    public static final String POST_ROLLBACK_PATH = "/internal/v1/post-media/binding-rollbacks";
    public static final String POST_SNAPSHOT_PATH = "/internal/v1/post-media/binding-snapshots";
    public static final String VOUCHER_PREPARE_PATH = "/internal/v1/voucher-media/binding-preparations";
    public static final String VOUCHER_COMMIT_PATH = "/internal/v1/voucher-media/binding-commits";
    public static final String VOUCHER_ROLLBACK_PATH = "/internal/v1/voucher-media/binding-rollbacks";
    public static final String VOUCHER_SNAPSHOT_PATH = "/internal/v1/voucher-media/binding-snapshots";
    public static final String VOUCHER_COPY_PATH = "/internal/v1/voucher-media/copies";
    static final String SUPPORT_UPLOAD_PATH = "/internal/v1/support-media/uploads";
    static final String SUPPORT_CONTENT_PATH = "/internal/v1/support-media/contents";
    static final String SUPPORT_DELETE_PATH = "/internal/v1/support-media/deletions";
    public static final String CONTENT_PATH =
            "/internal/v1/business-media/applications/{applicationId}/media/{mediaId}/content";
    public static final String PRODUCT_CONTENT_PATH =
            "/internal/v1/business-media/voucher-products/{productId}/media/{mediaId}/content";
    public static final String PRODUCT_SUMMARY_PATH =
            "/internal/v1/business-media/voucher-products/{productId}/summaries";
    private static final Pattern CONTENT_REQUEST = Pattern.compile(
            "/internal/v1/business-media/applications/[1-9][0-9]*/media/[1-9][0-9]*/content");
    private static final Pattern PRODUCT_CONTENT_REQUEST = Pattern.compile(
            "/internal/v1/business-media/voucher-products/[1-9][0-9]*/media/[1-9][0-9]*/content");
    private static final Pattern PRODUCT_SUMMARY_REQUEST = Pattern.compile(
            "/internal/v1/business-media/voucher-products/[1-9][0-9]*/summaries");
    private static final Set<String> PATHS = Set.of(
            RENEW_PATH, BIND_PATH, SNAPSHOT_PATH, AVATAR_BIND_PATH, AVATAR_RELEASE_PATH,
            REVIEW_PREPARE_PATH, REVIEW_COMMIT_PATH, REVIEW_ROLLBACK_PATH, REVIEW_SNAPSHOT_PATH,
            POST_SUMMARY_PATH, POST_PREPARE_PATH, POST_COMMIT_PATH, POST_ROLLBACK_PATH, POST_SNAPSHOT_PATH,
            VOUCHER_PREPARE_PATH, VOUCHER_COMMIT_PATH, VOUCHER_ROLLBACK_PATH, VOUCHER_SNAPSHOT_PATH,
            VOUCHER_COPY_PATH, SUPPORT_UPLOAD_PATH, SUPPORT_CONTENT_PATH, SUPPORT_DELETE_PATH);
    private static final Set<String> COMMAND_PATHS = Set.of(
            RENEW_PATH, BIND_PATH, AVATAR_BIND_PATH, AVATAR_RELEASE_PATH,
            REVIEW_PREPARE_PATH, REVIEW_COMMIT_PATH, REVIEW_ROLLBACK_PATH,
            POST_PREPARE_PATH, POST_COMMIT_PATH, POST_ROLLBACK_PATH,
            VOUCHER_PREPARE_PATH, VOUCHER_COMMIT_PATH, VOUCHER_ROLLBACK_PATH, VOUCHER_COPY_PATH,
            SUPPORT_UPLOAD_PATH, SUPPORT_DELETE_PATH);
    private record Trust(String caller, PublicKey key, Set<String> scopes) {}

    private final Map<String, Trust> keys;
    private final InternalRequestNonceRepository nonces;

    public InternalMediaFilter(@Value("${ray.internal.media-trusted-keys:{}}") String configuration,
            InternalRequestNonceRepository nonces) {
        this.nonces = nonces;
        var parsed = JsonMapper.builder().build().readTree(configuration);
        if (!parsed.isObject()) throw new IllegalArgumentException("Trusted media keys must be an object");
        var values = new HashMap<String, Trust>();
        for (var entry : parsed.properties()) {
            var value = entry.getValue();
            String caller = value.path("caller").asString();
            var scopes = new HashSet<String>();
            value.path("scopes").forEach(scope -> scopes.add(scope.asString()));
            if (!entry.getKey().matches("[A-Za-z0-9_-]{1,48}")
                    || !caller.matches("roamly-[a-z-]{1,32}")
                    || !Set.of("platform.media.application", "platform.media.merchant-avatar",
                            "platform.media.review", "platform.media.post-read",
                            "platform.media.post-write", "platform.media.product-read",
                            "platform.media.product-write", "platform.media.support").containsAll(scopes)) {
                throw new IllegalArgumentException("Invalid media service trust");
            }
            values.put(entry.getKey(), new Trust(caller,
                    ServiceRequestProof.publicKey(value.path("publicKey").asString()), Set.copyOf(scopes)));
        }
        keys = Map.copyOf(values);
    }

    @Override protected boolean shouldNotFilter(HttpServletRequest request) {
        return !PATHS.contains(request.getRequestURI())
                && !CONTENT_REQUEST.matcher(request.getRequestURI()).matches()
                && !PRODUCT_CONTENT_REQUEST.matcher(request.getRequestURI()).matches()
                && !PRODUCT_SUMMARY_REQUEST.matcher(request.getRequestURI()).matches();
    }

    @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
            FilterChain chain) throws ServletException, IOException {
        String path = request.getRequestURI();
        boolean command = COMMAND_PATHS.contains(path);
        boolean productContent = PRODUCT_CONTENT_REQUEST.matcher(path).matches();
        boolean productSummary = PRODUCT_SUMMARY_REQUEST.matcher(path).matches();
        boolean content = CONTENT_REQUEST.matcher(path).matches() || productContent;
        boolean support = Set.of(
                SUPPORT_UPLOAD_PATH, SUPPORT_CONTENT_PATH, SUPPORT_DELETE_PATH).contains(path);
        for (String name : List.of(ServiceRequestProof.TOKEN, ServiceRequestProof.CALLER,
                ServiceRequestProof.REQUEST_ID, "traceparent")) {
            if (Collections.list(request.getHeaders(name)).size() != 1) {
                reject(response, 401, "INVALID_SERVICE_IDENTITY"); return;
            }
        }
        int idempotencyValues = Collections.list(request.getHeaders("Idempotency-Key")).size();
        if ((command && idempotencyValues != 1) || (!command && idempotencyValues != 0)) {
            reject(response, 400, "INVALID_IDEMPOTENCY_KEY"); return;
        }
        if (!(content ? "GET" : "POST").equals(request.getMethod()) || request.getQueryString() != null
                || request.getHeader("Authorization") != null || request.getHeader("TX_XID") != null) {
            reject(response, 403, "SERVICE_SCOPE_DENIED"); return;
        }
        String token = request.getHeader(ServiceRequestProof.TOKEN);
        String[] fields = token.split("\\.", -1);
        Trust trust = fields.length == 5 ? keys.get(fields[1]) : null;
        if (trust == null || !trust.caller().equals(request.getHeader(ServiceRequestProof.CALLER))) {
            reject(response, 401, "INVALID_SERVICE_IDENTITY"); return;
        }
        int maxBody = support ? 14_100_000 : 8192;
        byte[] body = content ? new byte[0] : request.getInputStream().readNBytes(maxBody + 1);
        if (body.length > maxBody) { reject(response, 413, "MEDIA_COMMAND_TOO_LARGE"); return; }
        String idempotencyKey = request.getHeader("Idempotency-Key");
        var signed = new ServiceRequestProof.Request(
                "roamly-platform", trust.caller(), request.getMethod(), path, null,
                request.getHeader(ServiceRequestProof.REQUEST_ID), request.getHeader("traceparent"),
                null, null, idempotencyKey, body);
        String nonce = ServiceRequestProof.verify(token, trust.key(), signed, Clock.systemUTC());
        if (nonce == null) { reject(response, 401, "INVALID_SERVICE_IDENTITY"); return; }
        String requiredScope = support
                ? "platform.media.support"
                : productContent || productSummary
                ? "platform.media.product-read"
                : Set.of(VOUCHER_PREPARE_PATH, VOUCHER_COMMIT_PATH, VOUCHER_ROLLBACK_PATH, VOUCHER_COPY_PATH,
                        VOUCHER_SNAPSHOT_PATH).contains(path)
                ? "platform.media.product-write"
                : POST_SUMMARY_PATH.equals(path)
                ? "platform.media.post-read"
                : Set.of(POST_PREPARE_PATH, POST_COMMIT_PATH, POST_ROLLBACK_PATH,
                        POST_SNAPSHOT_PATH).contains(path)
                ? "platform.media.post-write"
                : Set.of(AVATAR_BIND_PATH, AVATAR_RELEASE_PATH).contains(path)
                ? "platform.media.merchant-avatar"
                : Set.of(REVIEW_PREPARE_PATH, REVIEW_COMMIT_PATH, REVIEW_ROLLBACK_PATH,
                        REVIEW_SNAPSHOT_PATH).contains(path)
                        ? "platform.media.review" : "platform.media.application";
        if (!trust.scopes().contains(requiredScope)) {
            reject(response, 403, "SERVICE_SCOPE_DENIED"); return;
        }
        if (command && !idempotencyKey.matches("[A-Za-z0-9._:-]{8,128}")) {
            reject(response, 400, "INVALID_IDEMPOTENCY_KEY"); return;
        }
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
                        throw new UnsupportedOperationException("Synchronous media command only");
                    }
                };
            }
            @Override public BufferedReader getReader() {
                return new BufferedReader(new InputStreamReader(getInputStream(), java.nio.charset.StandardCharsets.UTF_8));
            }
        };
    }

    private void reject(HttpServletResponse response, int status, String code) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write("{\"code\":\"" + code
                + "\",\"message\":\"内部媒体请求未通过验证\",\"fieldErrors\":[]}");
    }
}
