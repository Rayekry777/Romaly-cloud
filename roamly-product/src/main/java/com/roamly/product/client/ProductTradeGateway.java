package com.roamly.product.client;

import com.roamly.product.exception.BusinessException;
import com.roamly.clients.trade.TradeProductOrderClient;
import feign.FeignException;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;

/** 读取trade权威商品订单存在性，依赖不可用时失败关闭。 */
@Component
public class ProductTradeGateway {
    private final TradeProductOrderClient client;
    private final HttpServletRequest request;

    public ProductTradeGateway(TradeProductOrderClient client, HttpServletRequest request) {
        this.client = client;
        this.request = request;
    }

    /** 返回指定商品是否已有订单，不使用本地投影替代权威判断。 */
    public boolean hasOrders(Long productId) {
        String requestId = request.getHeader("X-Roamly-Request-Id");
        String traceparent = request.getHeader("traceparent");
        if (requestId == null || requestId.isBlank() || traceparent == null || traceparent.isBlank()) {
            throw new BusinessException(500, "INVALID_REQUEST_CONTEXT", "请求链路上下文缺失");
        }
        try {
            var result = client.query(productId.toString(), requestId, traceparent);
            if (result == null || !productId.toString().equals(result.productId())) {
                throw new IllegalStateException("Trade product order response mismatch");
            }
            return result.hasOrders();
        } catch (FeignException exception) {
            throw unavailable();
        } catch (BusinessException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            throw unavailable();
        }
    }

    private BusinessException unavailable() {
        return new BusinessException(503, "TRADE_SERVICE_UNAVAILABLE", "交易服务暂不可用");
    }
}
