package com.roamly.trade.security;

import com.roamly.trade.dto.VoucherOrderSnapshot;

import com.roamly.trade.exception.BusinessException;
import com.roamly.api.identity.ConsumerSummary;
import com.roamly.api.product.ProductPurchaseSnapshot;
import com.roamly.api.product.ProductRedemptionSnapshot;
import com.roamly.api.merchant.MerchantAuthority;
import com.roamly.api.product.ProductQuantityCommand;
import com.roamly.api.product.ProductQuantityReceipt;
import com.roamly.api.finance.PaymentCaptureCommand;
import com.roamly.api.finance.PaymentCaptureReceipt;
import com.roamly.api.finance.PaymentResolutionReceipt;
import com.roamly.api.finance.RedemptionRecognitionCommand;
import com.roamly.api.finance.RedemptionRecognitionReceipt;
import com.roamly.api.finance.RedemptionReversalCommand;
import com.roamly.api.finance.RedemptionReversalReceipt;
import com.roamly.clients.identity.ConsumerIdentityClient;
import com.roamly.clients.finance.FinancePaymentClient;
import com.roamly.clients.finance.FinanceRedemptionClient;
import com.roamly.clients.product.ProductTradeClient;
import com.roamly.clients.merchant.ShopTradeClient;
import com.roamly.clients.merchant.MerchantClient;
import feign.FeignException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Collections;
import java.util.UUID;
import java.time.LocalDateTime;
import java.util.function.Supplier;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.apache.seata.core.context.RootContext;
import tools.jackson.databind.json.JsonMapper;

/** 以最小签名DTO读取identity、product和merchant的交易权威事实。 */
@Slf4j
@Service
public class TradeAuthorityGateway {
    /** 读取最小批量展示快照；任何越界、重复或无效回执均失败关闭。 */
    public java.util.Map<Long, com.roamly.api.product.ProductOrderPresentation> orderPresentations(
            java.util.List<Long> ids) {
        if (ids.isEmpty()) return java.util.Map.of();
        if (ids.size() > 100 || ids.stream().anyMatch(id -> id == null || id <= 0)) {
            throw new IllegalArgumentException("Order presentation batch out of bounds");
        }
        Context context = context();
        try {
            String key = ids.stream().map(String::valueOf).collect(java.util.stream.Collectors.joining("-"));
            var response = withoutGlobalTransaction(() -> products.orderPresentations(
                    key, context.requestId(), context.traceparent()));
            if (response == null || response.size() > ids.size()) throw new IllegalArgumentException("Invalid presentation reply");
            var expected = new java.util.HashSet<>(ids);
            var result = new java.util.LinkedHashMap<Long, com.roamly.api.product.ProductOrderPresentation>();
            for (var item : response) {
                Long id = item == null ? null : Long.valueOf(item.productId());
                if (!expected.contains(id) || result.putIfAbsent(id, item) != null) {
                    throw new IllegalArgumentException("Unexpected presentation identity");
                }
            }
            return java.util.Map.copyOf(result);
        } catch (RuntimeException exception) {
            log.warn("[消费者订单列表] product展示批次查询失败，failureType={}", exception.getClass().getSimpleName());
            throw new BusinessException(503, "PRODUCT_AUTHORITY_UNAVAILABLE", "商品服务暂不可用");
        }
    }

    /**
     * product展示查询不参与Seata分支；仅在该只读调用期间摘除XID并在异常路径原样恢复。
     */
    private <T> T withoutGlobalTransaction(Supplier<T> read) {
        String suspended = RootContext.getXID();
        if (suspended == null) return read.get();
        RootContext.unbind();
        try {
            return read.get();
        } finally {
            if (RootContext.getXID() != null) RootContext.unbind();
            RootContext.bind(suspended);
        }
    }

    private static final String CONTEXT_ATTRIBUTE = TradeAuthorityGateway.class.getName() + ".context";
    private static final String MERCHANT_ORDER_ATTRIBUTE = TradeAuthorityGateway.class.getName() + ".merchant-order";
    private final ConsumerIdentityClient identity;
    private final ProductTradeClient products;
    private final ShopTradeClient shops;
    private final FinancePaymentClient finance;
    private final FinanceRedemptionClient financeRedemption;
    private final MerchantClient merchants;
    private final HttpServletRequest request;
    private final JsonMapper json = JsonMapper.builder().build();

    public TradeAuthorityGateway(ConsumerIdentityClient identity, ProductTradeClient products,
            ShopTradeClient shops, FinancePaymentClient finance, FinanceRedemptionClient financeRedemption,
            MerchantClient merchants,
            HttpServletRequest request) {
        this.identity = identity;
        this.products = products;
        this.shops = shops;
        this.finance = finance;
        this.financeRedemption = financeRedemption;
        this.merchants = merchants;
        this.request = request;
    }

    /** 校验独立商户会话、账号状态和门店归属；失败时不退化为本地身份判断。 */
    public MerchantAuthority requireMerchantOperator() {
        Context context = context();
        try {
            MerchantAuthority authority = merchants.session(bearer(), context.requestId(), context.traceparent());
            if (!"ACTIVE".equals(authority.status()) || authority.shopId() == null) {
                throw new BusinessException(403, "MERCHANT_ACTIVATION_REQUIRED", "商户账号尚未激活");
            }
            Long.parseLong(authority.id());
            Long.parseLong(authority.shopId());
            return authority;
        } catch (BusinessException exception) {
            throw exception;
        } catch (FeignException exception) {
            if (exception.status() == 401 && "UNAUTHORIZED".equals(reviewedCode(exception))) {
                throw new BusinessException(401, "UNAUTHORIZED", "登录已失效，请重新登录");
            }
            log.warn("[核销预览] merchant会话调用失败，status={}", exception.status());
            throw new BusinessException(503, "MERCHANT_AUTH_SERVICE_UNAVAILABLE", "商户认证服务暂不可用");
        } catch (RuntimeException exception) {
            log.warn("[核销预览] merchant权威摘要无效");
            throw new BusinessException(503, "MERCHANT_AUTH_SERVICE_UNAVAILABLE", "商户认证服务暂不可用");
        }
    }

    /** 订单读取由merchant执行原经营门禁；只透传已审核的业务拒绝码。 */
    public MerchantAuthority requireMerchantOrderReader() {
        return merchantReader(false);
    }

    /** 核销读取保留原经营门禁，核销员无需订单读取权限。 */
    public MerchantAuthority requireMerchantRedemptionReader() {
        return merchantReader(true);
    }

    private MerchantAuthority merchantReader(boolean redemption) {
        String cacheKey = redemption ? TradeAuthorityGateway.class.getName() + ".merchant-redemption" : MERCHANT_ORDER_ATTRIBUTE;
        if (request.getAttribute(cacheKey) instanceof MerchantAuthority existing) return existing;
        Context context = context();
        try {
            MerchantAuthority authority = redemption
                    ? merchants.redemptionReader(bearer(), context.requestId(), context.traceparent())
                    : merchants.orderReader(bearer(), context.requestId(), context.traceparent());
            if (authority == null || !positiveId(authority.id()) || !positiveId(authority.shopId())
                    || !"ACTIVE".equals(authority.status()) || !"ACTIVE".equals(authority.shopStatus())
                    || (!redemption && !authority.permissions().contains("merchant:order:read"))) {
                throw new IllegalArgumentException("Invalid merchant reader authority");
            }
            request.setAttribute(cacheKey, authority);
            return authority;
        } catch (BusinessException exception) {
            throw exception;
        } catch (FeignException exception) {
            String code = reviewedCode(exception);
            String reviewedMessage = "MERCHANT_SHOP_SUSPENDED".equals(code)
                    ? json.readTree(exception.contentUTF8()).path("message").asString() : "";
            String message = switch (code) {
                case "MERCHANT_ACCOUNT_DISABLED" -> "商户账号已停用";
                case "MERCHANT_SHOP_SUSPENDED" -> "所属门店已停用".equals(reviewedMessage)
                        ? "所属门店已停用" : "所属门店当前不可经营";
                case "MERCHANT_ACTIVATION_REQUIRED" -> "商户账号尚未激活";
                case "MERCHANT_FORBIDDEN" -> "当前角色无权执行该操作";
                default -> null;
            };
            if (exception.status() == 403 && message != null) throw new BusinessException(403, code, message);
            if (exception.status() == 409 && "MERCHANT_SHOP_NOT_FOUND".equals(code)) {
                throw BusinessException.conflict(code, "商户账号绑定的门店不存在");
            }
            if (exception.status() == 401 && "UNAUTHORIZED".equals(code)) {
                throw new BusinessException(401, code, "登录已失效，请重新登录");
            }
            log.warn("[商户查询身份] merchant权威校验失败，status={}", exception.status());
            throw new BusinessException(503, "MERCHANT_AUTH_SERVICE_UNAVAILABLE", "商户认证服务暂不可用");
        } catch (RuntimeException exception) {
            log.warn("[商户查询身份] merchant权威摘要无效");
            throw new BusinessException(503, "MERCHANT_AUTH_SERVICE_UNAVAILABLE", "商户认证服务暂不可用");
        }
    }

    private boolean positiveId(String value) {
        return value != null && value.matches("[1-9][0-9]*") && Long.parseLong(value) > 0;
    }

    /** 读取订单当前商品摘要，只有权威业务404才返回空展示。 */
    public com.roamly.api.product.ProductOrderSummary orderProduct(Long productId) {
        Context context = context();
        try {
            var result = products.orderSummary(productId.toString(), context.requestId(), context.traceparent());
            if (result == null || !productId.toString().equals(result.id())) {
                throw new BusinessException(503, "PRODUCT_AUTHORITY_UNAVAILABLE", "商品摘要无效");
            }
            return result;
        } catch (FeignException exception) {
            if (exception.status() == 404 && "VOUCHER_PRODUCT_NOT_FOUND".equals(reviewedCode(exception))) return null;
            log.warn("[管理订单摘要] product权威查询失败，status={}", exception.status());
            throw new BusinessException(503, "PRODUCT_AUTHORITY_UNAVAILABLE", "商品服务暂不可用");
        }
    }

    /** 门店缺失可返回空展示，服务故障和错误签名不得伪装成记录缺失。 */
    public com.roamly.api.merchant.ShopOrderSummary orderShop(Long shopId) {
        Context context = context();
        try {
            var result = shops.orderSummary(shopId.toString(), context.requestId(), context.traceparent());
            if (result == null || !shopId.toString().equals(result.id())) {
                throw new BusinessException(503, "MERCHANT_AUTHORITY_UNAVAILABLE", "门店摘要无效");
            }
            return result;
        } catch (FeignException exception) {
            if (exception.status() == 404 && "SHOP_NOT_FOUND".equals(reviewedCode(exception))) return null;
            log.warn("[管理订单摘要] merchant权威查询失败，status={}", exception.status());
            throw new BusinessException(503, "MERCHANT_AUTHORITY_UNAVAILABLE", "门店服务暂不可用");
        }
    }

    /** 读取product核销展示快照；历史商品缺失时保持单体的空展示字段语义。 */
    public ProductRedemptionSnapshot redemptionProduct(Long productId) {
        Context context = context();
        try {
            return products.redemptionSnapshot(productId.toString(), context.requestId(), context.traceparent());
        } catch (FeignException exception) {
            if (exception.status() == 404) return null;
            log.warn("[核销预览] product展示快照调用失败，status={}", exception.status());
            throw new BusinessException(503, "PRODUCT_AUTHORITY_UNAVAILABLE", "商品服务暂不可用");
        }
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
        requireActiveShop(shopId, true);
    }

    /** 下单时停用或缺失门店保持单体的“当前不可购买”冲突。 */
    public void requireActiveShopForOrder(String shopId) {
        requireActiveShop(shopId, false);
    }

    private void requireActiveShop(String shopId, boolean hideAsMissingProduct) {
        Context context = context();
        try {
            shops.availability(shopId, context.requestId(), context.traceparent());
        } catch (FeignException exception) {
            if (exception.status() == 404) {
                if (hideAsMissingProduct) throw unavailableProduct();
                throw BusinessException.conflict("VOUCHER_PRODUCT_NOT_AVAILABLE", "商品当前不可购买");
            }
            log.warn("[订单确认] merchant门店营业校验失败，status={}", exception.status());
            throw new BusinessException(503, "MERCHANT_AUTHORITY_UNAVAILABLE", "门店服务暂不可用");
        }
    }

    /** 在Seata全局事务内按商品版本预占库存。 */
    public ProductQuantityReceipt reserveStock(Long productId, Integer quantity,
            Integer expectedVersion, String idempotencyKey) {
        Context context = context();
        try {
            return products.reserve(productId.toString(), idempotencyKey, RootContext.getXID(), context.requestId(),
                    context.traceparent(), new ProductQuantityCommand(quantity, expectedVersion));
        } catch (FeignException exception) {
            String code = reviewedCode(exception);
            if (exception.status() == 404) {
                throw BusinessException.notFound("VOUCHER_PRODUCT_NOT_FOUND", "团购商品不存在");
            }
            if (exception.status() == 409 && "VOUCHER_OUT_OF_STOCK".equals(code)) {
                throw BusinessException.conflict("VOUCHER_OUT_OF_STOCK", "商品库存不足或已下架");
            }
            if (exception.status() == 409 && "PRODUCT_COMMAND_IDEMPOTENCY_CONFLICT".equals(code)) {
                throw BusinessException.conflict("ORDER_IDEMPOTENCY_CONFLICT", "Idempotency-Key 已用于其他下单请求");
            }
            log.warn("[团购下单] product库存预占失败，status={}", exception.status());
            throw new BusinessException(503, "PRODUCT_AUTHORITY_UNAVAILABLE", "商品服务暂不可用");
        }
    }

    /** 只读查询当前支付幂等键或订单既有完成支付事实。 */
    public PaymentResolutionReceipt resolvePayment(Long orderId, String resolutionKey) {
        Context context = context();
        try {
            return finance.resolve(orderId.toString(), resolutionKey, RootContext.getXID(),
                    context.requestId(), context.traceparent());
        } catch (FeignException exception) {
            log.warn("[订单支付] finance支付事实查询失败，status={}，code={}",
                    exception.status(), reviewedCode(exception));
            throw new BusinessException(503, "FINANCE_AUTHORITY_UNAVAILABLE", "支付服务暂不可用");
        }
    }

    /** 在当前Seata事务中向finance提交一次支付事实。 */
    public PaymentCaptureReceipt capturePayment(VoucherOrderSnapshot order, String scenario,
            String resolutionKey, LocalDateTime occurredAt) {
        Context context = context();
        var command = new PaymentCaptureCommand(order.id().toString(), order.userId().toString(),
                order.shopId().toString(), order.payAmount(), "MOCK", scenario, occurredAt);
        try {
            return finance.capture(resolutionKey, RootContext.getXID(), context.requestId(),
                    context.traceparent(), command);
        } catch (FeignException exception) {
            String code = reviewedCode(exception);
            if (exception.status() == 409 && "PAYMENT_IDEMPOTENCY_CONFLICT".equals(code)) {
                throw BusinessException.conflict(code, "幂等键已用于不同支付请求");
            }
            if (exception.status() == 409 && "PAYMENT_FACT_CONFLICT".equals(code)) {
                throw BusinessException.conflict("ORDER_STATUS_CONFLICT", "订单已有不一致的支付事实");
            }
            log.warn("[订单支付] finance支付命令失败，status={}，code={}", exception.status(), code);
            throw new BusinessException(503, "FINANCE_AUTHORITY_UNAVAILABLE", "支付服务暂不可用");
        }
    }

    /** 在当前Seata事务中幂等累计订单商品销量。 */
    public void confirmSold(Long productId, int quantity, String idempotencyKey) {
        Context context = context();
        try {
            products.confirmSold(productId.toString(), idempotencyKey, RootContext.getXID(),
                    context.requestId(), context.traceparent(), new ProductQuantityCommand(quantity, null));
        } catch (FeignException exception) {
            log.warn("[订单支付] product销量确认失败，productId={}，status={}", productId, exception.status());
            throw new BusinessException(503, "PRODUCT_AUTHORITY_UNAVAILABLE", "商品服务暂不可用");
        }
    }

    /** 在当前Seata事务中提交一次不可变核销收入与服务费事实。 */
    public RedemptionRecognitionReceipt recognizeRedemption(String idempotencyKey,
            RedemptionRecognitionCommand command) {
        String xid = RootContext.getXID();
        if (xid == null || xid.isBlank()) {
            throw new BusinessException(503, "FINANCE_AUTHORITY_UNAVAILABLE", "核销财务服务暂不可用");
        }
        Context context = context();
        try {
            return financeRedemption.recognize(idempotencyKey, xid, context.requestId(),
                    context.traceparent(), command);
        } catch (FeignException exception) {
            String code = reviewedCode(exception);
            if (exception.status() == 409 && "REDEMPTION_IDEMPOTENCY_CONFLICT".equals(code)) {
                throw BusinessException.conflict(code, "核销财务幂等键已用于不同请求");
            }
            log.warn("[核销确认] finance收入确认失败，status={}，code={}", exception.status(), code);
            throw new BusinessException(503, "FINANCE_AUTHORITY_UNAVAILABLE", "核销财务服务暂不可用");
        }
    }

    /** 在当前Seata事务中校验结算/退款边界并追加核销反向账本。 */
    public RedemptionReversalReceipt reverseRedemption(String idempotencyKey,
            RedemptionReversalCommand command) {
        String xid = RootContext.getXID();
        if (xid == null || xid.isBlank()) {
            throw new BusinessException(503, "FINANCE_AUTHORITY_UNAVAILABLE", "核销财务服务暂不可用");
        }
        Context context = context();
        try {
            return financeRedemption.reverse(idempotencyKey, xid, context.requestId(),
                    context.traceparent(), command);
        } catch (FeignException exception) {
            String code = reviewedCode(exception);
            if (exception.status() == 409 && "REDEMPTION_ALREADY_SETTLED".equals(code)) {
                throw BusinessException.conflict(code, "核销已进入结算，不能撤销");
            }
            if (exception.status() == 409 && "REDEMPTION_REFUND_CONFLICT".equals(code)) {
                throw BusinessException.conflict(code, "核销关联券正在退款或已退款，不能撤销");
            }
            if (exception.status() == 409 && ("REDEMPTION_LEDGER_FACT_MISSING".equals(code)
                    || "REDEMPTION_REVERSAL_IDEMPOTENCY_CONFLICT".equals(code))) {
                throw BusinessException.conflict(code, "核销撤销资金事实冲突");
            }
            log.warn("[核销撤销] finance反向账本失败，status={}，code={}", exception.status(), code);
            throw new BusinessException(503, "FINANCE_AUTHORITY_UNAVAILABLE", "核销财务服务暂不可用");
        }
    }

    /** 当前入口的受控请求ID，用于订单事件链路，不返回认证信息。 */
    public String requestId() { return context().requestId(); }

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
