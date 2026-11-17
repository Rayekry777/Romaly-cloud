package com.roamly.trade.service;

import com.roamly.trade.dto.VoucherOrderSnapshot;

import com.roamly.trade.config.TradePaymentProperties;
import com.roamly.trade.event.TradeOrderEventStore;
import com.roamly.trade.mapper.VoucherOrderMapper;
import com.roamly.trade.security.TradeAuthorityGateway;
import com.roamly.trade.transaction.VoucherPaymentTransaction;

import com.roamly.trade.exception.BusinessException;
import com.roamly.trade.vo.VoucherPaymentVO;
import com.roamly.trade.dto.VoucherPaymentDTO;
import com.roamly.api.finance.PaymentCaptureReceipt;
import com.roamly.api.product.ProductPurchaseSnapshot;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import org.springframework.beans.factory.annotation.Autowired;
import lombok.extern.slf4j.Slf4j;
import java.time.Clock;
import java.time.LocalDateTime;
import org.springframework.stereotype.Service;

/** 提供消费者支付准备能力，并保持单体支付模式和订单状态校验。 */
@Service
@Slf4j
public class VoucherPaymentService {
    private final TradeAuthorityGateway authorities;
    private final VoucherOrderMapper orders;
    private final TradePaymentProperties properties;
    private final Clock clock;
    private final VoucherPaymentTransaction transaction;
    private final TradeOrderEventStore events;

    @Autowired
    public VoucherPaymentService(TradeAuthorityGateway authorities, VoucherOrderMapper orders,
            TradePaymentProperties properties, Clock clock, VoucherPaymentTransaction transaction,
            TradeOrderEventStore events) {
        this.authorities = authorities;
        this.orders = orders;
        this.properties = properties;
        this.clock = clock;
        this.transaction = transaction;
        this.events = events;
    }

    VoucherPaymentService(TradeAuthorityGateway authorities, VoucherOrderMapper orders,
            TradePaymentProperties properties, Clock clock) {
        this(authorities, orders, properties, clock, null, null);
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

    /** 保持单体幂等和状态机，使用Seata提交支付成功后的全部权威事实。 */
    public VoucherPaymentVO pay(Long orderId, VoucherPaymentDTO request, String idempotencyKey) {
        Long userId = parseUserId(authorities.requireConsumer().id());
        VoucherOrderSnapshot order = orders.findOwnedById(orderId, userId);
        if (order == null) throw BusinessException.notFound("ORDER_NOT_FOUND", "订单不存在");
        String resolutionKey = resolutionKey(orderId, idempotencyKey);
        var existing = authorities.resolvePayment(orderId, resolutionKey);
        if (existing.resolved()) return toVo(existing.payment(), order);

        LocalDateTime now = LocalDateTime.now(clock);
        if (!"PENDING_PAYMENT".equals(order.status())) {
            throw BusinessException.conflict("ORDER_STATUS_CONFLICT", "订单当前不可支付");
        }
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
        String scenario = request == null ? "MOCK_SUCCESS" : request.scenario();
        ProductPurchaseSnapshot product = "MOCK_SUCCESS".equals(scenario)
                ? authorities.product(order.productId()) : null;
        VoucherPaymentTransaction.Outcome outcome = transaction.pay(orderId, userId, scenario,
                resolutionKey, product);
        try {
            events.markGlobalCommitted(outcome.xid());
        } catch (RuntimeException exception) {
            // 已提交事实由Outbox恢复任务按XID查询结果，不把消息恢复失败伪装成支付失败。
            log.warn("[订单支付] 全局提交后的Outbox状态待后台恢复，orderId={}，failureType={}",
                    orderId, exception.getClass().getSimpleName());
        }
        return toVo(outcome.payment(), outcome.order());
    }

    private VoucherPaymentVO toVo(PaymentCaptureReceipt payment, VoucherOrderSnapshot order) {
        return new VoucherPaymentVO(payment.provider(), true, "", null,
                payment.transactionId(), payment.orderId(), payment.status(), payment.amount(),
                "SUCCEEDED".equals(payment.status()) ? order.payTime() : null,
                order.paymentExpireTime());
    }

    static String resolutionKey(Long orderId, String publicKey) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest((orderId + "|" + publicKey).getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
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
