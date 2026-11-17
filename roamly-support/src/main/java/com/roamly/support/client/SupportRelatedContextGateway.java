package com.roamly.support.client;

import com.roamly.support.exception.SupportBusinessException;
import com.roamly.support.utils.SupportIds;

import com.roamly.api.support.SupportRefundContext;
import com.roamly.api.support.SupportRefundContextQuery;
import com.roamly.api.support.SupportTradeContext;
import com.roamly.api.support.SupportTradeContextQuery;
import com.roamly.api.support.MerchantSupportRefundContextQuery;
import com.roamly.api.support.MerchantSupportTradeContextQuery;
import com.roamly.clients.trade.SupportRefundContextClient;
import com.roamly.clients.trade.SupportTradeContextClient;
import feign.FeignException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/** 通过独立服务身份校验消费者关联资源，并在support侧比较订单链路一致性。 */
@Service
public class SupportRelatedContextGateway {
    private static final Logger log = LoggerFactory.getLogger(SupportRelatedContextGateway.class);
    private final SupportTradeContextClient trade;
    private final SupportRefundContextClient finance;
    private final HttpServletRequest request;
    private final JsonMapper json = JsonMapper.builder().build();

    public SupportRelatedContextGateway(SupportTradeContextClient trade,
            SupportRefundContextClient finance, HttpServletRequest request) {
        this.trade = trade;
        this.finance = finance;
        this.request = request;
    }

    /** 校验全部可选资源的消费者归属与同一订单链路，不返回跨服务实体。 */
    public RelatedIds resolve(long userId, String orderValue, String voucherValue,
            String refundValue, String redemptionValue) {
        Long orderId = SupportIds.parseNullable(orderValue, "orderId");
        Long voucherId = SupportIds.parseNullable(voucherValue, "voucherId");
        Long refundId = SupportIds.parseNullable(refundValue, "refundId");
        Long redemptionId = SupportIds.parseNullable(redemptionValue, "redemptionId");
        Context context = context();
        Set<String> orderLinks = new HashSet<>();
        if (orderId != null || voucherId != null || redemptionId != null) {
            SupportTradeContext result = trade(() -> trade.resolve(
                    new SupportTradeContextQuery(Long.toString(userId), format(orderId),
                            format(voucherId), format(redemptionId)),
                    context.requestId(), context.traceparent()));
            add(orderLinks, result.orderOrderId());
            add(orderLinks, result.voucherOrderId());
            add(orderLinks, result.redemptionOrderId());
        }
        if (refundId != null) {
            SupportRefundContext result = finance(() -> finance.resolve(
                    new SupportRefundContextQuery(Long.toString(userId), refundId.toString()),
                    context.requestId(), context.traceparent()));
            add(orderLinks, result.refundOrderId());
        }
        if (orderLinks.size() > 1) {
            throw SupportBusinessException.badRequest(
                    "RELATED_RESOURCE_MISMATCH",
                    "关联订单、券、退款或核销记录不属于同一业务链路");
        }
        return new RelatedIds(orderId, voucherId, refundId, redemptionId);
    }

    /** 校验全部可选资源的门店归属与同一订单链路，不返回跨服务实体。 */
    public RelatedIds resolveMerchant(long shopId, String orderValue, String voucherValue,
            String refundValue, String redemptionValue) {
        Long orderId = SupportIds.parseNullable(orderValue, "orderId");
        Long voucherId = SupportIds.parseNullable(voucherValue, "voucherId");
        Long refundId = SupportIds.parseNullable(refundValue, "refundId");
        Long redemptionId = SupportIds.parseNullable(redemptionValue, "redemptionId");
        Context context = context();
        Set<String> orderLinks = new HashSet<>();
        if (orderId != null || voucherId != null || redemptionId != null) {
            SupportTradeContext result = trade(() -> trade.resolveMerchant(
                    new MerchantSupportTradeContextQuery(Long.toString(shopId),
                            format(orderId), format(voucherId), format(redemptionId)),
                    context.requestId(), context.traceparent()));
            add(orderLinks, result.orderOrderId());
            add(orderLinks, result.voucherOrderId());
            add(orderLinks, result.redemptionOrderId());
        }
        if (refundId != null) {
            SupportRefundContext result = finance(() -> finance.resolveMerchant(
                    new MerchantSupportRefundContextQuery(
                            Long.toString(shopId), refundId.toString()),
                    context.requestId(), context.traceparent()));
            add(orderLinks, result.refundOrderId());
        }
        if (orderLinks.size() > 1) {
            throw SupportBusinessException.badRequest(
                    "RELATED_RESOURCE_MISMATCH",
                    "关联订单、券、退款或核销记录不属于同一业务链路");
        }
        return new RelatedIds(orderId, voucherId, refundId, redemptionId);
    }

    private <T> T trade(RemoteCall<T> call) {
        try {
            return call.invoke();
        } catch (FeignException exception) {
            throw reviewed(exception, "trade");
        }
    }

    private <T> T finance(RemoteCall<T> call) {
        try {
            return call.invoke();
        } catch (FeignException exception) {
            throw reviewed(exception, "finance");
        }
    }

    private SupportBusinessException reviewed(FeignException exception, String dependency) {
        String code = code(exception);
        if (exception.status() == 404 && "RELATED_RESOURCE_NOT_FOUND".equals(code)) {
            return SupportBusinessException.notFound(
                    "RELATED_RESOURCE_NOT_FOUND", "关联业务不存在或不属于当前账号");
        }
        log.warn("[客服关联资源] 权威依赖调用失败，dependency={}，status={}",
                dependency, exception.status());
        return new SupportBusinessException(
                503, "RELATED_RESOURCE_SERVICE_UNAVAILABLE", "关联业务服务暂不可用");
    }

    private String code(FeignException exception) {
        try {
            return json.readTree(exception.contentUTF8()).path("code").asString();
        } catch (RuntimeException ignored) {
            return "";
        }
    }

    private Context context() {
        String requestId = request.getHeader("X-Roamly-Request-Id");
        if (requestId == null || !requestId.matches("[A-Za-z0-9._:-]{1,128}")) {
            requestId = UUID.randomUUID().toString();
        }
        String trace = request.getHeader("traceparent");
        if (trace == null || !trace.matches(
                "00-(?!0{32}-)[a-f0-9]{32}-(?!0{16}-)[a-f0-9]{16}-0[01]")) {
            trace = "00-" + UUID.randomUUID().toString().replace("-", "")
                    + "-1234567890123456-01";
        }
        return new Context(requestId, trace);
    }

    private void add(Set<String> values, String value) {
        if (value != null) values.add(value);
    }

    private String format(Long value) {
        return value == null ? null : value.toString();
    }

    @FunctionalInterface
    private interface RemoteCall<T> { T invoke(); }
    private record Context(String requestId, String traceparent) {}

    /** 已解析并完成权威归属校验的关联资源ID。 */
    public record RelatedIds(Long orderId, Long voucherId, Long refundId, Long redemptionId) {}
}
