package com.roamly.merchant.security;

import com.roamly.infrastructure.security.ServiceRequestProof;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.security.PublicKey;
import java.time.Clock;
import java.time.Duration;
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

/** merchant内部只读接口的服务签名、范围和防重放门禁。 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class InternalServiceFilter extends OncePerRequestFilter {
    static final String SESSION_PATH = "/internal/v1/merchants/session";
    static final String ORDER_READER_PATH = "/internal/v1/merchants/order-reader";
    static final String REDEMPTION_READER_PATH = "/internal/v1/merchants/redemption-reader";
    static final String AFTER_SALES_ACCESS_PATH = "/internal/v1/merchants/after-sales-access";
    static final String AFTER_SALES_READER_PATH = "/internal/v1/merchants/after-sales-reader";
    static final String AFTER_SALES_CREATOR_PATH = "/internal/v1/merchants/after-sales-creator";
    static final String DISCOVERY_CITIES_PATH = "/internal/v1/discovery/cities";
    static final String DISCOVERY_TYPES_PATH = "/internal/v1/discovery/shop-types";
    static final String DISCOVERY_LOCATION_PATH = "/internal/v1/discovery/location-context";
    static final String DISCOVERY_SHOPS_PATH = "/internal/v1/discovery/bootstrap/shops";
    static final Pattern SHOP_CONTENT_PATH = Pattern.compile(
            "/internal/v1/shops/[1-9][0-9]*/content-(?:summary|availability)");
    static final Pattern SHOP_PRODUCT_PATH = Pattern.compile(
            "/internal/v1/shops/[1-9][0-9]*/product-snapshot");
    static final Pattern SHOP_TRADE_PATH = Pattern.compile(
            "/internal/v1/shops/[1-9][0-9]*/trade-(?:availability|summary)");
    static final String SHOP_PRODUCT_REVIEW_PATH = "/internal/v1/shops/product-review-snapshots";
    public static final String POST_PLACEMENT_PATH = "/internal/v1/content/post-placement";
    public static final String CITY_CONTENT_PATH = "/internal/v1/cities/{cityCode}/content-availability";
    static final Pattern CITY_CONTENT_REQUEST_PATH = Pattern.compile(
            "/internal/v1/cities/[0-9]{6}/content-availability");
    private record Trust(String caller, PublicKey key, Set<String> scopes) {}
    private final Map<String, Trust> keys;
    private final StringRedisTemplate redis;

    public InternalServiceFilter(@Value("${ray.internal.trusted-keys}") String configuration,
            StringRedisTemplate redis) {
        this.redis = redis;
        var parsed = JsonMapper.builder().build().readTree(configuration);
        if (!parsed.isObject() || parsed.size() == 0) throw new IllegalArgumentException("Trusted service key required");
        var values = new HashMap<String, Trust>();
        for (var entry : parsed.properties()) {
            var value = entry.getValue();
            String caller = value.path("caller").asString();
            var scopes = new HashSet<String>();
            value.path("scopes").forEach(scope -> scopes.add(scope.asString()));
            if (!entry.getKey().matches("[A-Za-z0-9_-]{1,48}")
                    || !caller.matches("roamly-[a-z-]{1,32}")
                    || scopes.isEmpty() || !Set.of("merchant.session.verify", "merchant.shop.content-read",
                            "merchant.post.placement", "merchant.city.content-read", "merchant.shop.product-read",
                            "merchant.shop.trade-read", "merchant.after-sales.access",
                            "merchant.after-sales.read", "merchant.after-sales.create",
                            "merchant.discovery.reference-read")
                            .containsAll(scopes)) {
                throw new IllegalArgumentException("Invalid merchant service trust");
            }
            values.put(entry.getKey(), new Trust(caller,
                    ServiceRequestProof.publicKey(value.path("publicKey").asString()), Set.copyOf(scopes)));
        }
        keys = Map.copyOf(values);
    }

    @Override protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith("/internal")
                || InternalProfileCityFilter.ROUTE.matcher(request.getRequestURI()).matches();
    }

    @Override protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
            FilterChain chain) throws ServletException, IOException {
        String token = request.getHeader(ServiceRequestProof.TOKEN);
        for (String name : List.of(ServiceRequestProof.TOKEN, ServiceRequestProof.CALLER,
                ServiceRequestProof.REQUEST_ID, "traceparent")) {
            if (Collections.list(request.getHeaders(name)).size() != 1) { reject(response, 401, "INVALID_SERVICE_IDENTITY"); return; }
        }
        for (String name : List.of("Authorization", "TX_XID", "Idempotency-Key")) {
            if (Collections.list(request.getHeaders(name)).size() > 1) { reject(response, 401, "INVALID_SERVICE_IDENTITY"); return; }
        }
        String[] fields = token.split("\\.", -1);
        Trust trust = fields.length == 5 ? keys.get(fields[1]) : null;
        if (trust == null || !trust.caller().equals(request.getHeader(ServiceRequestProof.CALLER))) {
            reject(response, 401, "INVALID_SERVICE_IDENTITY"); return;
        }
        if (!request.getMethod().equals("GET") || request.getInputStream().read() != -1) {
            reject(response, 403, "SERVICE_SCOPE_DENIED"); return;
        }
        var signed = new ServiceRequestProof.Request(
                "roamly-merchant", trust.caller(), request.getMethod(), request.getRequestURI(),
                request.getQueryString(), request.getHeader(ServiceRequestProof.REQUEST_ID),
                request.getHeader("traceparent"), request.getHeader("Authorization"),
                request.getHeader("TX_XID"), request.getHeader("Idempotency-Key"), null);
        String nonce = ServiceRequestProof.verify(token, trust.key(), signed, Clock.systemUTC());
        if (nonce == null) { reject(response, 401, "INVALID_SERVICE_IDENTITY"); return; }
        String path = request.getRequestURI();
        boolean businessReader = ORDER_READER_PATH.equals(path) || REDEMPTION_READER_PATH.equals(path);
        boolean afterSalesAccess = AFTER_SALES_ACCESS_PATH.equals(path);
        boolean afterSalesReader = AFTER_SALES_READER_PATH.equals(path);
        boolean afterSalesCreator = AFTER_SALES_CREATOR_PATH.equals(path);
        boolean session = SESSION_PATH.equals(path) || businessReader;
        boolean shopContent = SHOP_CONTENT_PATH.matcher(path).matches();
        boolean shopProduct = SHOP_PRODUCT_PATH.matcher(path).matches()
                || SHOP_PRODUCT_REVIEW_PATH.equals(path);
        boolean shopTrade = SHOP_TRADE_PATH.matcher(path).matches();
        boolean postPlacement = POST_PLACEMENT_PATH.equals(path);
        boolean cityContent = CITY_CONTENT_REQUEST_PATH.matcher(path).matches();
        boolean discoveryReference = DISCOVERY_CITIES_PATH.equals(path)
                || DISCOVERY_TYPES_PATH.equals(path) || DISCOVERY_LOCATION_PATH.equals(path)
                || DISCOVERY_SHOPS_PATH.equals(path);
        String requiredScope = session ? "merchant.session.verify"
                : shopContent ? "merchant.shop.content-read"
                : shopProduct ? "merchant.shop.product-read"
                : shopTrade ? "merchant.shop.trade-read"
                : postPlacement ? "merchant.post.placement"
                : cityContent ? "merchant.city.content-read"
                : afterSalesAccess ? "merchant.after-sales.access"
                : afterSalesReader ? "merchant.after-sales.read"
                : afterSalesCreator ? "merchant.after-sales.create"
                : discoveryReference ? "merchant.discovery.reference-read" : null;
        if (requiredScope == null || !trust.scopes().contains(requiredScope)
                || (businessReader && (!"roamly-trade".equals(trust.caller()) || request.getQueryString() != null
                        || request.getHeader("Authorization") == null || request.getHeader("TX_XID") != null
                        || request.getHeader("Idempotency-Key") != null))
                || ((afterSalesAccess || afterSalesReader || afterSalesCreator)
                    && (!"roamly-finance".equals(trust.caller()) || request.getQueryString() != null
                        || request.getHeader("Authorization") == null || request.getHeader("TX_XID") != null
                        || request.getHeader("Idempotency-Key") != null))
                || (discoveryReference && (!"roamly-discovery".equals(trust.caller())
                    || !validDiscoveryQuery(path, request.getQueryString())
                    || request.getHeader("Authorization") != null || request.getHeader("TX_XID") != null
                    || request.getHeader("Idempotency-Key") != null))
                || ((shopContent || shopProduct || shopTrade || postPlacement || cityContent) && (request.getHeader("Authorization") != null
                        || request.getHeader("TX_XID") != null
                        || request.getHeader("Idempotency-Key") != null))) {
            reject(response, 403, "SERVICE_SCOPE_DENIED"); return;
        }
        try {
            if (!Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(
                    "roamly:merchant:service-nonce:" + trust.caller() + ":" + nonce, "1", Duration.ofSeconds(65)))) {
                reject(response, 401, "SERVICE_REQUEST_REPLAYED"); return;
            }
        } catch (org.springframework.dao.DataAccessException exception) {
            reject(response, 503, "SERVICE_IDENTITY_UNAVAILABLE"); return;
        }
        response.setHeader(ServiceRequestProof.REQUEST_ID, signed.requestId());
        response.setHeader("traceparent", signed.traceparent());
        request.setAttribute("roamly.service.caller", trust.caller());
        chain.doFilter(request, response);
    }

    private static boolean validDiscoveryQuery(String path, String query) {
        if (DISCOVERY_CITIES_PATH.equals(path) || DISCOVERY_TYPES_PATH.equals(path)) {
            return query == null;
        }
        if (DISCOVERY_SHOPS_PATH.equals(path)) {
            return query != null && query.matches("afterId=[0-9]{1,19}&limit=[1-9][0-9]{0,2}");
        }
        String number = "-?(?:[0-9]{1,3}(?:\\.[0-9]+)?|\\.[0-9]+)(?:[Ee][+-]?[0-9]+)?";
        return query != null && query.matches("longitude=" + number + "&latitude=" + number);
    }

    private void reject(HttpServletResponse response, int status, String code) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        response.setCharacterEncoding("UTF-8");
        response.getWriter().write("{\"code\":\"" + code
                + "\",\"message\":\"内部服务请求未通过验证\",\"fieldErrors\":[]}");
    }
}
