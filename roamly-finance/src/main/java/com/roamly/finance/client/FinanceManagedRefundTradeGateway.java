package com.roamly.finance.client;

import com.roamly.finance.exception.FinanceBusinessException;
import com.roamly.finance.security.FinanceMerchantAfterSalesAuthority;

import com.roamly.api.trade.ManagedRefundReservationCommand;
import com.roamly.api.trade.RefundReservationReceipt;
import com.roamly.clients.trade.TradeManagedRefundClient;
import feign.FeignException;
import java.util.Set;
import org.apache.seata.core.context.RootContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

/** 以独立最小scope在Seata事务中预占商户或管理员选择的退款券。 */
@Service
public class FinanceManagedRefundTradeGateway {
    private static final Logger log = LoggerFactory.getLogger(FinanceManagedRefundTradeGateway.class);
    private final TradeManagedRefundClient trade;
    private final FinanceMerchantAfterSalesAuthority context;
    private final JsonMapper json = JsonMapper.builder().build();

    public FinanceManagedRefundTradeGateway(TradeManagedRefundClient trade,
            FinanceMerchantAfterSalesAuthority context) {
        this.trade = trade; this.context = context;
    }

    /** 只透传已审核的业务错误和消息，未知响应或依赖异常统一失败关闭。 */
    public RefundReservationReceipt reserve(String key, ManagedRefundReservationCommand command) {
        String xid = RootContext.getXID();
        if (xid == null || xid.isBlank()) throw unavailable();
        try {
            return trade.reserve(key, xid, context.requestId(), context.traceparent(), command);
        } catch (FeignException exception) {
            try {
                var body = json.readTree(exception.contentUTF8());
                String code = body.path("code").asString();
                String message = body.path("message").asString();
                if (exception.status() == 404 && "REFUND_NOT_FOUND".equals(code)) {
                    throw FinanceBusinessException.notFound(code, "订单不属于当前门店");
                }
                if (exception.status() == 409 && Set.of("REFUND_ORDER_NOT_ELIGIBLE",
                        "VOUCHER_REFUND_NOT_ALLOWED", "VOUCHER_REFUND_STATE_CONFLICT",
                        "REFUND_RESERVATION_IDEMPOTENCY_CONFLICT").contains(code)) {
                    Set<String> messages = Set.of("订单当前不可退款", "存在不可退款的券",
                            "券当前状态不可退款", "该券已有退款记录", "退款商品不存在",
                            "商品规则不支持退款", "用户券状态已变化", "幂等键已用于不同退款请求");
                    if (messages.contains(message)) throw FinanceBusinessException.conflict(code, message);
                }
            } catch (FinanceBusinessException known) { throw known; }
            catch (RuntimeException ignored) { /* 无效下游正文不得作为业务成功。 */ }
            log.warn("[代申请退款] trade权威调用失败，status={}", exception.status());
            throw unavailable();
        } catch (RuntimeException exception) {
            log.warn("[代申请退款] trade权威调用异常");
            throw unavailable();
        }
    }

    private FinanceBusinessException unavailable() {
        return new FinanceBusinessException(503, "TRADE_AUTHORITY_UNAVAILABLE", "交易服务暂不可用");
    }
}
