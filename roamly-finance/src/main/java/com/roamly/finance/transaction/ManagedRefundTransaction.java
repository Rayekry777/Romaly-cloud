package com.roamly.finance.transaction;

import com.roamly.finance.client.FinanceManagedRefundTradeGateway;
import com.roamly.finance.event.FinanceRefundEventStore;
import com.roamly.finance.exception.FinanceBusinessException;
import com.roamly.finance.repository.FinanceRefundRepository;

import com.baomidou.mybatisplus.core.incrementer.IdentifierGenerator;
import com.roamly.api.trade.ManagedRefundReservationCommand;
import com.roamly.api.trade.RefundReservationReceipt;
import com.roamly.infrastructure.event.JdbcCommandDeduplication;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import org.apache.seata.core.context.RootContext;
import org.apache.seata.spring.annotation.GlobalTransactional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/** 先锁finance订单守卫，再操作去重与trade权威券，按原规则创建代申请退款。 */
@Component
public class ManagedRefundTransaction {
    private static final String COMMAND = "MANAGED_REFUND_REQUEST";
    private final FinanceManagedRefundTradeGateway trade;
    private final FinanceRefundRepository refunds;
    private final AdminRefundDecisionTransaction decisions;
    private final FinanceRefundEventStore events;
    private final JdbcCommandDeduplication commands;
    private final IdentifierGenerator identifiers;
    private final JsonMapper json;
    private final Clock clock;
    private final String scenario;

    @Autowired
    public ManagedRefundTransaction(FinanceManagedRefundTradeGateway trade,
            FinanceRefundRepository refunds, AdminRefundDecisionTransaction decisions,
            FinanceRefundEventStore events, JdbcTemplate jdbc,
            PlatformTransactionManager transactions, IdentifierGenerator identifiers,
            JsonMapper json, Clock clock, @Value("${ray.refund.mock.outcome:SUCCESS}") String scenario) {
        this(trade, refunds, decisions, events, new JdbcCommandDeduplication(jdbc, transactions),
                identifiers, json, clock, scenario);
    }

    ManagedRefundTransaction(FinanceManagedRefundTradeGateway trade,
            FinanceRefundRepository refunds, AdminRefundDecisionTransaction decisions,
            FinanceRefundEventStore events, JdbcCommandDeduplication commands,
            IdentifierGenerator identifiers, JsonMapper json, Clock clock, String scenario) {
        this.trade = trade; this.refunds = refunds; this.decisions = decisions; this.events = events;
        this.commands = commands; this.identifiers = identifiers; this.json = json; this.clock = clock;
        this.scenario = scenario == null ? "SUCCESS" : scenario.trim().toUpperCase(java.util.Locale.ROOT);
    }

    /** 有效订单先锁守卫再去重；非法订单保留原同键等待与指纹校验，不触碰守卫。 */
    @Transactional
    @GlobalTransactional(name = "roamly-request-managed-refund", timeoutMills = 10_000,
            rollbackFor = Exception.class)
    public Outcome create(String source, long applicantId, Long shopId, long orderId,
            List<Long> requested, String reason, String description, String key, String traceId) {
        if (RootContext.getXID() == null) throw new FinanceBusinessException(503,
                "REFUND_GLOBAL_TRANSACTION_REQUIRED", "退款申请必须在全局事务中提交");
        List<Long> voucherIds = requested.stream().distinct().toList();
        String fingerprint = sha256(json.writeValueAsString(List.of(source, applicantId, orderId,
                voucherIds.stream().sorted(java.util.Comparator.nullsFirst(Long::compareTo)).toList(),
                reason, description == null ? json.nullNode() : json.valueToTree(description))));
        try {
            // 非法订单不写守卫，但仍由原去重门禁等待同键命令，保留并发指纹冲突优先。
            if (orderId > 0) refunds.lockRefundOrder(orderId);
            var result = commands.execute("refund", COMMAND, key, fingerprint, () -> {
                var replay = refunds.findReplay(key);
                if (replay != null) {
                    requireReplay(replay, source, applicantId, orderId, voucherIds, reason, description);
                    return json.createObjectNode().put("refundId", Long.toString(replay.id()))
                            .put("xid", RootContext.getXID());
                }
                if (orderId <= 0) throw FinanceBusinessException.conflict(
                        "REFUND_ORDER_NOT_ELIGIBLE", "订单当前不可退款");
                var active = refunds.lockActiveVoucherIds(orderId).stream().distinct()
                        .filter(voucherIds::contains).sorted().map(String::valueOf).toList();
                long refundId = identifiers.nextId(this).longValue();
                LocalDateTime now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
                var command = new ManagedRefundReservationCommand(Long.toString(refundId), source,
                        Long.toString(applicantId), Long.toString(orderId),
                        shopId == null ? null : Long.toString(shopId),
                        voucherIds.stream().map(id -> id == null ? null : id.toString()).toList(), active, now);
                var receipt = trade.reserve(key, command);
                validateReceipt(refundId, orderId, shopId, voucherIds, receipt);
                String provider = refunds.findPaymentProvider(orderId);
                requireOne(refunds.insertManagedRefund(refundId, receipt, source, applicantId,
                        reason, description, provider, key, now));
                for (var item : receipt.items()) {
                    requireOne(refunds.insertItem(identifiers.nextId(this).longValue(), refundId, item));
                }
                if ("ADMIN".equals(source)) {
                    var decision = decisions.decide(refundId, applicantId, true, null,
                            derivedKey(key, ":approve"), traceId);
                    if (!decision.changed()) throw new IllegalStateException("New admin refund was not approved");
                } else {
                    if ("AUTO_APPROVED".equals(receipt.decisionStatus())) {
                        requireOne(refunds.insertAttempt(identifiers.nextId(this).longValue(), refundId,
                                derivedKey(key, ":execute"), receipt.amount(), scenario));
                    }
                    events.appendRequested(refundId, receipt, traceId, RootContext.getXID());
                }
                return json.createObjectNode().put("refundId", Long.toString(refundId))
                        .put("xid", RootContext.getXID());
            });
            return new Outcome(Long.parseLong(result.path("refundId").asString()), result.path("xid").asString());
        } catch (JdbcCommandDeduplication.FingerprintConflict | DuplicateKeyException exception) {
            throw FinanceBusinessException.conflict("REFUND_IDEMPOTENCY_CONFLICT", "幂等键已用于不同退款请求");
        }
    }

    private void requireReplay(FinanceRefundRepository.Replay original, String source, long applicantId,
            long orderId, List<Long> vouchers, String reason, String description) {
        var existing = refunds.findItems(original.id()).stream().map(FinanceRefundRepository.Item::voucherId)
                .distinct().sorted().toList();
        if (!Objects.equals(original.source(), source) || original.applicantId() != applicantId
                || original.orderId() != orderId || !Objects.equals(original.reason(), reason)
                || !Objects.equals(original.description(), description)
                || !existing.equals(vouchers.stream().sorted(java.util.Comparator.nullsFirst(Long::compareTo)).toList())) {
            throw FinanceBusinessException.conflict("REFUND_IDEMPOTENCY_CONFLICT", "幂等键已用于不同退款请求");
        }
    }

    private void validateReceipt(long id, long orderId, Long shopId, List<Long> vouchers,
            RefundReservationReceipt receipt) {
        try {
            boolean valid = Long.parseLong(receipt.refundId()) == id
                    && Long.parseLong(receipt.orderId()) == orderId
                    && Long.parseLong(receipt.userId()) > 0 && Long.parseLong(receipt.shopId()) > 0
                    && (shopId == null || Long.parseLong(receipt.shopId()) == shopId)
                    && List.of("AUTO_APPROVED", "PENDING_REVIEW").contains(receipt.decisionStatus())
                    && receipt.amount() != null && receipt.amount() >= 0
                    && receipt.items().stream().map(item -> Long.parseLong(item.voucherId())).toList().equals(vouchers)
                    && receipt.items().stream().allMatch(item -> item.saleAmount() != null
                        && item.customerPaidAmount() != null && item.platformSubsidyAmount() != null
                        && item.merchantSubsidyAmount() != null && item.serviceFeeAmount() != null
                        && item.refundableAmount() != null && item.reversedIncomeAmount() != null
                        && item.refundedServiceFeeAmount() != null);
            if (!valid) throw new IllegalArgumentException();
        } catch (RuntimeException exception) {
            throw new FinanceBusinessException(503, "TRADE_AUTHORITY_INVALID_RESPONSE", "交易服务退款快照无效");
        }
    }

    private void requireOne(int changed) {
        if (changed != 1) throw new IllegalStateException("Managed refund write returned no row");
    }
    private String derivedKey(String key, String suffix) {
        return key.length() + suffix.length() <= 128 ? key + suffix : "sha256:" + sha256(key + suffix);
    }
    private String sha256(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException exception) { throw new IllegalStateException(exception); }
    }
    /** 原退款ID和需要确认的全局事务。 */
    public record Outcome(long refundId, String xid) {}
}
