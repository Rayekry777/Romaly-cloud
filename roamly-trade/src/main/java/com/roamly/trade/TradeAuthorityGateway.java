package com.roamly.trade;

import com.ray.exception.BusinessException;
import com.roamly.api.identity.ConsumerSummary;
import com.roamly.api.product.ProductPurchaseSnapshot;
import com.roamly.clients.ConsumerIdentityClient;
import com.roamly.clients.ProductTradeClient;
import com.roamly.clients.ShopTradeClient;
import feign.FeignException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Collections;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/** 以最小签名DTO读取identity、product和merchant的交易权威事实。 */
@Slf4j
@Service
public class TradeAuthorityGateway {
    private static final String CONTEXT_ATTRIBUTE = TradeAuthorityGateway.class.getName() + ".context";
    private final ConsumerIdentityClient identity;
    private final ProductTradeClient products;
    private final ShopTradeClient shops;
    private final HttpServletRequest request;
    private final JsonMapper json = JsonMapper.builder().build();

    public TradeAuthorityGateway(ConsumerIdentityClient identity, ProductTradeClient products,
            ShopTradeClient shops, HttpServletRequest request) {
        this.identity = identity;
        this.products = products;
        this.shops = shops;
        this.request = request;
    }

    /** 校验消费者会话并返回字符串ID摘要。 */
    public ConsumerSummary requireConsumer() {
        Context context = context();
        try {
            return identity.session(bearer(), context.requestId(), context.traceparent());
        } catch (FeignException exception) {
            if (exception.status() == 401 && "UNAUTHORIZED".equals(reviewedCode(exception))) {
                throw new BusinessException(401, "UNAUTHORIZED", "登录已失效，请重新登录");
            }
            log.warn("[订单确认] identity会话调用失败，status={}", exception.status());
            throw new BusinessException(503, "CONSUMER_AUTH_SERVICE_UNAVAILABLE", "消费者认证服务暂不可用");
        }
    }

    /** 读取product权威购买快照，缺失时收敛为单体公开错误。 */
    public ProductPurchaseSnapshot product(Long productId) {
        Context context = context();
        try {
            return products.snapshot(productId.toString(), context.requestId(), context.traceparent());
        } catch (FeignException exception) {
            if (exception.status() == 404) throw unavailableProduct();
            log.warn("[订单确认] product购买快照调用失败，status={}", exception.status());
            throw new BusinessException(503, "PRODUCT_AUTHORITY_UNAVAILABLE", "商品服务暂不可用");
        }
    }

    /** 要求merchant权威门店存在且营业，不返回展示字段。 */
    public void requireActiveShop(String shopId) {
        Context context = context();
        try {
            shops.availability(shopId, context.requestId(), context.traceparent());
        } catch (FeignException exception) {
            if (exception.status() == 404) throw unavailableProduct();
            log.warn("[订单确认] merchant门店营业校验失败，status={}", exception.status());
            throw new BusinessException(503, "MERCHANT_AUTHORITY_UNAVAILABLE", "门店服务暂不可用");
        }
    }

    private String bearer() {
        var values = Collections.list(request.getHeaders("Authorization"));
        if (values.size() != 1 || !values.getFirst().startsWith("Bearer ")
                || values.getFirst().length() <= 7) {
            throw new BusinessException(401, "UNAUTHORIZED", "登录已失效，请重新登录");
        }
        return values.getFirst();
    }

    private Context context() {
        Object existing = request.getAttribute(CONTEXT_ATTRIBUTE);
        if (existing instanceof Context context) return context;
        String requestId = request.getHeader("X-Roamly-Request-Id");
        if (requestId == null || !requestId.matches("[A-Za-z0-9._:-]{1,128}")) {
            requestId = UUID.randomUUID().toString();
        }
        String trace = request.getHeader("traceparent");
        if (trace == null || !trace.matches("00-(?!0{32}-)[a-f0-9]{32}-(?!0{16}-)[a-f0-9]{16}-0[01]")) {
            trace = "00-" + UUID.randomUUID().toString().replace("-", "") + "-1234567890123456-01";
        }
        Context context = new Context(requestId, trace);
        request.setAttribute(CONTEXT_ATTRIBUTE, context);
        return context;
    }

    private String reviewedCode(FeignException exception) {
        try { return json.readTree(exception.contentUTF8()).path("code").asString(); }
        catch (RuntimeException ignored) { return ""; }
    }

    private BusinessException unavailableProduct() {
        return BusinessException.notFound("VOUCHER_PRODUCT_NOT_FOUND", "团购商品不存在或当前不可购买");
    }

    private record Context(String requestId, String traceparent) {}
}
