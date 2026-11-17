package com.roamly.finance.client;

import com.roamly.finance.exception.FinanceBusinessException;

import com.roamly.api.trade.RefundExecutionResultCommand;
import com.roamly.api.trade.RefundExecutionResultReceipt;
import com.roamly.clients.trade.TradeRefundClient;
import feign.FeignException;
import io.opentelemetry.api.trace.Span;
import java.util.Set;
import java.util.UUID;
import org.apache.seata.core.context.RootContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/** 为后台退款Worker生成独立链路上下文并调用trade权威结果命令。 */
@Service
public class FinanceRefundTradeGateway {
    private static final Logger log = LoggerFactory.getLogger(FinanceRefundTradeGateway.class);
    private final TradeRefundClient trade;
    private final JsonMapper json;

    /** 创建不依赖HTTP请求作用域的后台trade网关。 */
    public FinanceRefundTradeGateway(TradeRefundClient trade, JsonMapper json) {
        this.trade = trade; this.json = json;
    }

    /** 在当前Seata事务中同步券与订单终态；失败时关闭资金提交。 */
    public RefundExecutionResultReceipt apply(String idempotencyKey,
            RefundExecutionResultCommand command) {
        String xid = RootContext.getXID();
        if (xid == null || xid.isBlank()) {
            throw new FinanceBusinessException(503, "REFUND_GLOBAL_TRANSACTION_REQUIRED",
                    "退款结果必须在全局事务中提交");
        }
        String requestId = UUID.randomUUID().toString();
        String traceparent = traceparent();
        try {
            return trade.applyResult(idempotencyKey, xid, requestId, traceparent, command);
        } catch (FeignException exception) {
            String code = reviewedCode(exception);
            if (exception.status() == 404 && "ORDER_NOT_FOUND".equals(code)) {
                throw FinanceBusinessException.notFound(code, "订单不存在");
            }
            if (exception.status() == 409 && Set.of("REFUND_ORDER_NOT_ELIGIBLE",
                    "VOUCHER_REFUND_STATE_CONFLICT",
                    "REFUND_RESULT_IDEMPOTENCY_CONFLICT").contains(code)) {
                throw FinanceBusinessException.conflict(code, "交易服务退款状态已变化");
            }
            log.warn("[退款执行] trade结果命令失败，status={}，code={}",
                    exception.status(), code);
            throw new FinanceBusinessException(503, "TRADE_AUTHORITY_UNAVAILABLE",
                    "交易服务暂不可用");
        }
    }

    private String reviewedCode(FeignException exception) {
        try { return json.readTree(exception.contentUTF8()).path("code").asString(); }
        catch (RuntimeException ignored) { return ""; }
    }

    /** 保持XXL-JOB活动Trace身份，避免Feign观测层重写后使服务签名失效。 */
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
