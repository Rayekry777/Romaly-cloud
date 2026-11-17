package com.roamly.trade.client;

import com.roamly.trade.exception.BusinessException;
import com.roamly.api.product.ProductQuantityCommand;
import com.roamly.clients.product.ProductTradeClient;
import feign.FeignException;
import io.opentelemetry.api.trace.Span;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.apache.seata.core.context.RootContext;
import org.springframework.stereotype.Service;

/** 为订单关单任务和消费者主动取消调用product权威库存命令。 */
@Slf4j
@Service
public class TradeStockGateway {
    private final ProductTradeClient products;

    public TradeStockGateway(ProductTradeClient products) {
        this.products = products;
    }

    /** 在当前Seata事务内幂等返还库存，并返回本次内部链路的请求ID。 */
    public String restore(Long productId, int quantity, String idempotencyKey) {
        return restore(productId, quantity, idempotencyKey, false);
    }

    /** 主动取消保留单体的商品缺失返库失败码，基础设施故障仍返回503。 */
    public String restoreCanceled(Long productId, int quantity, String idempotencyKey) {
        return restore(productId, quantity, idempotencyKey, true);
    }

    private String restore(Long productId, int quantity, String idempotencyKey, boolean cancellation) {
        String requestId = UUID.randomUUID().toString();
        String traceparent = traceparent();
        try {
            products.restore(productId.toString(), idempotencyKey, RootContext.getXID(), requestId,
                    traceparent, new ProductQuantityCommand(quantity, null));
            return requestId;
        } catch (FeignException exception) {
            if (cancellation && exception.status() == 404 && missingProduct(exception)) {
                throw new BusinessException(500, "ORDER_STOCK_RESTORE_FAILED", "订单库存返还失败");
            }
            log.warn("[订单返库] product库存返还失败，orderProductId={}，status={}",
                    productId, exception.status());
            throw new BusinessException(503, "PRODUCT_AUTHORITY_UNAVAILABLE", "商品服务暂不可用");
        }
    }

    private boolean missingProduct(FeignException exception) {
        try {
            return "VOUCHER_PRODUCT_NOT_FOUND".equals(tools.jackson.databind.json.JsonMapper.builder().build()
                    .readTree(exception.contentUTF8()).path("code").asString());
        } catch (RuntimeException ignored) { return false; }
    }

    /** 保持XXL-JOB当前Trace ID，避免Feign观测层替换Trace后使服务签名失效。 */
    /** 创建内部权威调用需要的W3C追踪头。 */
    public static String traceparent() {
        var context = Span.current().getSpanContext();
        if (context.isValid()) {
            String flags = context.getTraceFlags().isSampled() ? "01" : "00";
            return "00-" + context.getTraceId() + "-" + context.getSpanId() + "-" + flags;
        }
        return "00-" + UUID.randomUUID().toString().replace("-", "")
                + "-1234567890123456-01";
    }
}
