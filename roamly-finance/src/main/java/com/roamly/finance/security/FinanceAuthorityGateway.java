package com.roamly.finance.security;

import com.roamly.finance.exception.FinanceBusinessException;

import com.roamly.api.identity.ConsumerSummary;
import com.roamly.api.trade.RefundReservationCommand;
import com.roamly.api.trade.RefundReservationReceipt;
import com.roamly.api.trade.RefundDecisionCommand;
import com.roamly.api.trade.RefundDecisionReceipt;
import com.roamly.clients.identity.ConsumerIdentityClient;
import com.roamly.clients.trade.TradeRefundClient;
import com.roamly.clients.trade.TradeRefundReadClient;
import feign.FeignException;
import jakarta.servlet.http.HttpServletRequest;
import java.util.Collections;
import java.util.UUID;
import java.util.Set;
import org.apache.seata.core.context.RootContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/** 以最小签名DTO读取消费者会话并调用trade退款权威命令。 */
@Service
public class FinanceAuthorityGateway {
    private static final String CONTEXT_ATTRIBUTE = FinanceAuthorityGateway.class.getName() + ".context";
    private static final Logger log = LoggerFactory.getLogger(FinanceAuthorityGateway.class);
    private final ConsumerIdentityClient identity;
    private final TradeRefundClient trade;
    private final TradeRefundReadClient reads;
    private final HttpServletRequest request;
    private final JsonMapper json = JsonMapper.builder().build();

    public FinanceAuthorityGateway(ConsumerIdentityClient identity, TradeRefundClient trade,
            TradeRefundReadClient reads, HttpServletRequest request) {
        this.identity = identity; this.trade = trade; this.reads = reads; this.request = request;
    }

    /** 在写事务外以只读服务身份解析消费者自有券所属订单。 */
    public long resolveConsumerOrder(long userId, long voucherId) {
        Context context = context();
        try {
            var response = reads.resolveConsumerOrder(Long.toString(userId), Long.toString(voucherId),
                    context.requestId(), context.traceparent());
            if (response == null) throw new IllegalArgumentException();
            long orderId = Long.parseLong(response.orderId());
            if (orderId < 1) throw new IllegalArgumentException();
            return orderId;
        } catch (FeignException exception) {
            if (exception.status() == 404 && "USER_VOUCHER_NOT_FOUND".equals(reviewedCode(exception))) {
                throw FinanceBusinessException.notFound("USER_VOUCHER_NOT_FOUND", "用户券不存在");
            }
            log.warn("[退款申请] trade券所属订单解析失败，status={}", exception.status());
            throw new FinanceBusinessException(503, "TRADE_AUTHORITY_UNAVAILABLE", "交易服务暂不可用");
        } catch (FinanceBusinessException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            log.warn("[退款申请] trade券所属订单回执无效");
            throw new FinanceBusinessException(503, "TRADE_AUTHORITY_UNAVAILABLE", "交易服务暂不可用");
        }
    }

    /** 校验消费者会话；账号或权威依赖不可用时不退化为本地身份判断。 */
    public ConsumerSummary requireConsumer() {
        Context context = context();
        try {
            return identity.session(bearer(), context.requestId(), context.traceparent());
        } catch (FeignException exception) {
            if (exception.status() == 401 && "UNAUTHORIZED".equals(reviewedCode(exception))) {
                throw FinanceBusinessException.unauthorized("UNAUTHORIZED", "登录已失效，请重新登录");
            }
            log.warn("[退款申请] identity会话调用失败，status={}", exception.status());
            throw new FinanceBusinessException(503, "CONSUMER_AUTH_SERVICE_UNAVAILABLE",
                    "消费者认证服务暂不可用");
        }
    }

    /** 在当前Seata事务中预占trade订单和券；只映射已审查的稳定错误。 */
    public RefundReservationReceipt reserveRefund(String idempotencyKey,
            RefundReservationCommand command) {
        String xid = RootContext.getXID();
        if (xid == null || xid.isBlank()) {
            throw new FinanceBusinessException(503, "TRADE_AUTHORITY_UNAVAILABLE",
                    "交易服务暂不可用");
        }
        Context context = context();
        try {
            return trade.reserve(idempotencyKey, xid, context.requestId(),
                    context.traceparent(), command);
        } catch (FeignException exception) {
            String code = reviewedCode(exception);
            if (exception.status() == 404 && ("ORDER_NOT_FOUND".equals(code)
                    || "USER_VOUCHER_NOT_FOUND".equals(code))) {
                throw FinanceBusinessException.notFound(code,
                        "USER_VOUCHER_NOT_FOUND".equals(code) ? "用户券不存在" : "订单不存在");
            }
            if (exception.status() == 409 && ("REFUND_ORDER_NOT_ELIGIBLE".equals(code)
                    || "VOUCHER_REFUND_NOT_ALLOWED".equals(code)
                    || "VOUCHER_REFUND_STATE_CONFLICT".equals(code)
                    || "REFUND_RESERVATION_IDEMPOTENCY_CONFLICT".equals(code))) {
                throw FinanceBusinessException.conflict(code, switch (code) {
                    case "REFUND_ORDER_NOT_ELIGIBLE" -> "订单当前不可退款";
                    case "VOUCHER_REFUND_STATE_CONFLICT" -> "用户券状态已变化";
                    case "REFUND_RESERVATION_IDEMPOTENCY_CONFLICT" -> "幂等键已用于不同退款请求";
                    default -> "存在不可退款的券";
                });
            }
            log.warn("[退款申请] trade券预占失败，status={}，code={}", exception.status(), code);
            throw new FinanceBusinessException(503, "TRADE_AUTHORITY_UNAVAILABLE",
                    "交易服务暂不可用");
        }
    }

    /** 在当前Seata事务中同步退款审核结果；资金与履约命令失败时关闭入口。 */
    public RefundDecisionReceipt decideRefund(String idempotencyKey,
            RefundDecisionCommand command) {
        String xid = RootContext.getXID();
        if (xid == null || xid.isBlank()) {
            throw new FinanceBusinessException(503, "TRADE_AUTHORITY_UNAVAILABLE",
                    "交易服务暂不可用");
        }
        Context context = context();
        try {
            return trade.decide(idempotencyKey, xid, context.requestId(),
                    context.traceparent(), command);
        } catch (FeignException exception) {
            String code = reviewedCode(exception);
            if (exception.status() == 404 && "ORDER_NOT_FOUND".equals(code)) {
                throw FinanceBusinessException.notFound(code, "订单不存在");
            }
            if (exception.status() == 409 && Set.of("REFUND_ORDER_NOT_ELIGIBLE",
                    "VOUCHER_REFUND_STATE_CONFLICT",
                    "REFUND_DECISION_IDEMPOTENCY_CONFLICT").contains(code)) {
                throw FinanceBusinessException.conflict(code, switch (code) {
                    case "REFUND_ORDER_NOT_ELIGIBLE" -> "订单当前不可退款";
                    case "REFUND_DECISION_IDEMPOTENCY_CONFLICT" -> "幂等键已用于不同退款审核命令";
                    default -> "退款券状态已变化";
                });
            }
            log.warn("[退款审核] trade状态命令失败，status={}，code={}", exception.status(), code);
            throw new FinanceBusinessException(503, "TRADE_AUTHORITY_UNAVAILABLE",
                    "交易服务暂不可用");
        }
    }

    public String requestId() { return context().requestId(); }

    private String bearer() {
        var values = Collections.list(request.getHeaders("Authorization"));
        if (values.size() != 1 || !values.getFirst().startsWith("Bearer ")
                || values.getFirst().length() <= 7) {
            throw FinanceBusinessException.unauthorized("UNAUTHORIZED", "登录已失效，请重新登录");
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
        if (trace == null || !trace.matches(
                "00-(?!0{32}-)[a-f0-9]{32}-(?!0{16}-)[a-f0-9]{16}-0[01]")) {
            trace = "00-" + UUID.randomUUID().toString().replace("-", "")
                    + "-1234567890123456-01";
        }
        Context context = new Context(requestId, trace);
        request.setAttribute(CONTEXT_ATTRIBUTE, context);
        return context;
    }

    private String reviewedCode(FeignException exception) {
        try { return json.readTree(exception.contentUTF8()).path("code").asString(); }
        catch (RuntimeException ignored) { return ""; }
    }

    private record Context(String requestId, String traceparent) {}
}
