package com.roamly.finance.transaction;

import com.roamly.finance.event.FinanceRefundEventStore;
import com.roamly.finance.exception.FinanceBusinessException;
import com.roamly.finance.repository.FinanceRefundRepository;
import com.roamly.finance.security.FinanceAuthorityGateway;

import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import com.roamly.api.trade.RefundReservationCommand;
import com.roamly.infrastructure.event.JdbcCommandDeduplication;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import org.apache.seata.core.context.RootContext;
import org.apache.seata.spring.annotation.GlobalTransactional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** 在短Seata事务中按订单守卫、命令去重、trade锁的顺序原子创建退款与执行事实。 */
@Component
public class FinanceRefundTransaction {
    private static final String COMMAND = "CONSUMER_REFUND_REQUEST";
    private final FinanceAuthorityGateway authorities;
    private final FinanceRefundRepository refunds;
    private final FinanceRefundEventStore events;
    private final JdbcCommandDeduplication commands;
    private final IdentifierGenerator identifiers;
    private final JsonMapper json;
    private final Clock clock;
    private final String mockScenario;

    @Autowired
    public FinanceRefundTransaction(FinanceAuthorityGateway authorities,
            FinanceRefundRepository refunds, FinanceRefundEventStore events,
            JdbcTemplate jdbc, PlatformTransactionManager transactions,
            IdentifierGenerator identifiers, JsonMapper json, Clock clock,
            @Value("${ray.refund.mock.outcome:SUCCESS}") String mockScenario) {
        this(authorities, refunds, events, new JdbcCommandDeduplication(jdbc, transactions),
                identifiers, json, clock, mockScenario);
    }

    FinanceRefundTransaction(FinanceAuthorityGateway authorities,
            FinanceRefundRepository refunds, FinanceRefundEventStore events,
            JdbcCommandDeduplication commands, IdentifierGenerator identifiers,
            JsonMapper json, Clock clock, String mockScenario) {
        this.authorities = authorities; this.refunds = refunds; this.events = events;
        this.commands = commands; this.identifiers = identifiers; this.json = json;
        this.clock = clock; this.mockScenario = mockScenario == null
                ? "SUCCESS" : mockScenario.trim().toUpperCase(java.util.Locale.ROOT);
    }

    /**
     * 返回指纹一致且已有全局提交证据的命令结果；未完成命令继续走正常权威路径。
     */
    public Optional<Outcome> completedReplay(String idempotencyKey, String fingerprint) {
        try {
            Optional<tools.jackson.databind.JsonNode> completed = commands.findCompleted(
                    "consumer", COMMAND, idempotencyKey, fingerprint);
            if (completed.isEmpty()) return Optional.empty();
            var result = completed.get();
            long refundId = Long.parseLong(result.path("refundId").asString());
            String xid = result.path("xid").asString();
            if (refundId < 1 || xid.isBlank()) throw new IllegalArgumentException();
            return refunds.hasCommittedGlobalOutcome(refundId, xid)
                    ? Optional.of(new Outcome(refundId, xid)) : Optional.empty();
        } catch (JdbcCommandDeduplication.FingerprintConflict exception) {
            throw FinanceBusinessException.conflict("REFUND_IDEMPOTENCY_CONFLICT",
                    "幂等键已用于不同退款请求");
        } catch (FinanceBusinessException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            throw new FinanceBusinessException(500, "REFUND_COMMAND_RESULT_INVALID",
                    "退款幂等结果无效");
        }
    }

    /** 先取得订单守卫再操作命令去重，避免与持守卫的人工批准形成gap锁反转。 */
    @Transactional
    @GlobalTransactional(name = "roamly-request-consumer-refund", timeoutMills = 10_000,
            rollbackFor = Exception.class)
    public Outcome create(long userId, long orderId, List<Long> voucherIds,
            String reason, String description, String idempotencyKey,
            String fingerprint, String traceId) {
        if (RootContext.getXID() == null) {
            throw new FinanceBusinessException(503, "REFUND_GLOBAL_TRANSACTION_REQUIRED",
                    "退款申请必须在全局事务中提交");
        }
        refunds.lockRefundOrder(orderId);
        try {
            var result = commands.execute("consumer", COMMAND, idempotencyKey, fingerprint, () -> {
                long refundId = identifiers.nextId(this).longValue();
                LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
                var command = new RefundReservationCommand(Long.toString(refundId),
                        Long.toString(userId), Long.toString(orderId),
                        voucherIds.stream().map(String::valueOf).toList(), now);
                var receipt = authorities.reserveRefund(idempotencyKey, command);
                validateReceipt(refundId, userId, orderId, voucherIds, receipt);
                long receiptOrderId = Long.parseLong(receipt.orderId());
                String provider = refunds.findPaymentProvider(receiptOrderId);
                if (refunds.insertRefund(refundId, receipt, reason, description, provider,
                        idempotencyKey, now) != 1) {
                    throw new IllegalStateException("Refund insert returned no row");
                }
                for (var item : receipt.items()) {
                    if (refunds.insertItem(identifiers.nextId(this).longValue(), refundId, item) != 1) {
                        throw new IllegalStateException("Refund item insert returned no row");
                    }
                }
                if (refunds.insertAttempt(identifiers.nextId(this).longValue(), refundId,
                        "refund-exec:" + refundId, receipt.amount(), mockScenario) != 1) {
                    throw new IllegalStateException("Refund attempt insert returned no row");
                }
                String xid = RootContext.getXID();
                events.appendRequested(refundId, receipt, traceId, xid);
                return json.createObjectNode().put("refundId", Long.toString(refundId))
                        .put("xid", xid);
            });
            return new Outcome(Long.parseLong(result.path("refundId").asString()),
                    result.path("xid").asString());
        } catch (JdbcCommandDeduplication.FingerprintConflict exception) {
            throw FinanceBusinessException.conflict("REFUND_IDEMPOTENCY_CONFLICT",
                    "幂等键已用于不同退款请求");
        }
    }

    private void validateReceipt(long refundId, long userId, long requestedOrderId,
            List<Long> voucherIds, com.roamly.api.trade.RefundReservationReceipt receipt) {
        try {
            List<Long> returned = receipt.items().stream()
                    .map(item -> Long.parseLong(item.voucherId())).sorted().toList();
            long itemAmount = receipt.items().stream()
                    .mapToLong(item -> item.refundableAmount()).sum();
            boolean valid = Long.parseLong(receipt.refundId()) == refundId
                    && Long.parseLong(receipt.userId()) == userId
                    && Long.parseLong(receipt.orderId()) > 0
                    && Long.parseLong(receipt.shopId()) > 0
                    && Long.parseLong(receipt.orderId()) == requestedOrderId
                    && returned.equals(voucherIds.stream().sorted().toList())
                    && receipt.amount() >= 0 && receipt.amount() == itemAmount
                    && "AUTO_APPROVED".equals(receipt.decisionStatus());
            if (!valid) throw new IllegalArgumentException();
        } catch (RuntimeException exception) {
            throw new FinanceBusinessException(503, "TRADE_AUTHORITY_INVALID_RESPONSE",
                    "交易服务退款快照无效");
        }
    }

    public record Outcome(long refundId, String xid) {}
}
