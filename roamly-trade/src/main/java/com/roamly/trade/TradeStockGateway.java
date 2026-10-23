package com.roamly.trade;

import com.ray.exception.BusinessException;
import com.roamly.api.product.ProductQuantityCommand;
import com.roamly.clients.ProductTradeClient;
import feign.FeignException;
import io.opentelemetry.api.trace.Span;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.apache.seata.core.context.RootContext;
import org.springframework.stereotype.Service;

/** 为无外部HTTP请求的订单任务调用product权威库存命令。 */
@Slf4j
@Service
public class TradeStockGateway {
    private final ProductTradeClient products;

    public TradeStockGateway(ProductTradeClient products) {
        this.products = products;
    }

    /** 在当前Seata事务内幂等返还库存，并返回本次内部链路的请求ID。 */
    public String restore(Long productId, int quantity, String idempotencyKey) {
        String requestId = UUID.randomUUID().toString();
        String traceparent = traceparent();
        try {
            products.restore(productId.toString(), idempotencyKey, RootContext.getXID(), requestId,
                    traceparent, new ProductQuantityCommand(quantity, null));
            return requestId;
        } catch (FeignException exception) {
            log.warn("[订单过期] product库存返还失败，orderProductId={}，status={}",
                    productId, exception.status());
            throw new BusinessException(503, "PRODUCT_AUTHORITY_UNAVAILABLE", "商品服务暂不可用");
        }
    }

    /** 保持XXL-JOB当前Trace ID，避免Feign观测层替换Trace后使服务签名失效。 */
    static String traceparent() {
        var context = Span.current().getSpanContext();
        if (context.isValid()) {
            String flags = context.getTraceFlags().isSampled() ? "01" : "00";
            return "00-" + context.getTraceId() + "-" + context.getSpanId() + "-" + flags;
        }
        return "00-" + UUID.randomUUID().toString().replace("-", "")
                + "-1234567890123456-01";
    }
}
