package com.roamly.trade;

import com.ray.exception.BusinessException;
import com.ray.vo.VoucherPaymentVO;
import java.time.Clock;
import java.time.LocalDateTime;
import org.springframework.stereotype.Service;

/** 提供消费者支付准备能力，并保持单体支付模式和订单状态校验。 */
@Service
public class VoucherPaymentService {
    private final TradeAuthorityGateway authorities;
    private final VoucherOrderMapper orders;
    private final TradePaymentProperties properties;
    private final Clock clock;

    public VoucherPaymentService(TradeAuthorityGateway authorities, VoucherOrderMapper orders,
            TradePaymentProperties properties, Clock clock) {
        this.authorities = authorities;
        this.orders = orders;
        this.properties = properties;
        this.clock = clock;
    }

    /** 返回订单当前可用的支付渠道和支付期限，不写入任何业务事实。 */
    public VoucherPaymentVO prepare(Long orderId) {
        Long userId = parseUserId(authorities.requireConsumer().id());
        VoucherOrderSnapshot order = orders.findOwnedById(orderId, userId);
        if (order == null) throw BusinessException.notFound("ORDER_NOT_FOUND", "订单不存在");
        if (!"PENDING_PAYMENT".equals(order.status())) {
            throw BusinessException.conflict("ORDER_STATUS_CONFLICT", "订单当前不可支付");
        }
        LocalDateTime now = LocalDateTime.now(clock);
        if (order.paymentExpireTime() != null && !order.paymentExpireTime().isAfter(now)) {
            throw BusinessException.conflict("ORDER_PAYMENT_EXPIRED", "订单支付已超时");
        }
        String mode = properties.getMode();
        if ("DISABLED".equals(mode)) {
            return unavailable(order, mode, "支付渠道暂未启用，订单已保存，可稍后支付");
        }
        if ("WECHAT".equals(mode)) {
            return unavailable(order, mode, "微信支付尚未配置，订单已保存，可稍后支付");
        }
        return new VoucherPaymentVO("MOCK", true, "", null, null, order.id().toString(),
                "PENDING", order.payAmount(), null, order.paymentExpireTime());
    }

    private VoucherPaymentVO unavailable(VoucherOrderSnapshot order, String mode, String message) {
        return new VoucherPaymentVO(mode, false, message, null, null, order.id().toString(),
                "PENDING", order.payAmount(), null, order.paymentExpireTime());
    }

    private Long parseUserId(String value) {
        try {
            long id = Long.parseLong(value);
            if (id <= 0) throw new NumberFormatException();
            return id;
        } catch (NumberFormatException exception) {
            throw new BusinessException(503, "CONSUMER_AUTH_SERVICE_UNAVAILABLE", "消费者认证服务暂不可用");
        }
    }
}
