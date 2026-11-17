package com.roamly.finance.service;

import com.roamly.finance.event.FinanceRefundEventStore;
import com.roamly.finance.exception.FinanceBusinessException;
import com.roamly.finance.repository.FinanceRefundRepository;
import com.roamly.finance.security.FinanceAdminAuthorityService;
import com.roamly.finance.security.FinanceAuthorityGateway;
import com.roamly.finance.transaction.AdminRefundDecisionTransaction;
import com.roamly.finance.transaction.FinanceRefundTransaction;

import com.roamly.finance.dto.ConsumerRefundDTO;
import com.roamly.finance.dto.VoucherRefundDTO;
import com.roamly.finance.result.PageResult;
import com.roamly.finance.vo.RefundTimelineEventVO;
import com.roamly.finance.vo.VoucherRefundItemVO;
import com.roamly.finance.vo.VoucherRefundVO;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;

/** 消费者退款编排及消费者、管理端只读查询；identity始终提供权威身份。 */
@Service
public class FinanceRefundService {
    private static final Set<String> REFUND_STATUSES = Set.of(
            "REQUESTED", "PROCESSING", "SUCCEEDED", "FAILED", "REJECTED");
    private final FinanceAuthorityGateway authorities;
    private final FinanceAdminAuthorityService adminAuthorities;
    private final FinanceRefundTransaction transaction;
    private final AdminRefundDecisionTransaction decisions;
    private final FinanceRefundRepository refunds;
    private final FinanceRefundEventStore events;

    public FinanceRefundService(FinanceAuthorityGateway authorities,
            FinanceAdminAuthorityService adminAuthorities,
            FinanceRefundTransaction transaction, AdminRefundDecisionTransaction decisions,
            FinanceRefundRepository refunds,
            FinanceRefundEventStore events) {
        this.authorities = authorities; this.adminAuthorities = adminAuthorities;
        this.transaction = transaction; this.decisions = decisions;
        this.refunds = refunds; this.events = events;
    }

    /** 申请一张已发券的消费者退款。 */
    public VoucherRefundVO requestSingle(long voucherId, VoucherRefundDTO request,
            String idempotencyKey) {
        if (request.quantity() == null || request.quantity() != 1) {
            throw FinanceBusinessException.badRequest("REFUND_QUANTITY_INVALID",
                    "单券退款数量只能为 1");
        }
        long userId = positive(authorities.requireConsumer().id());
        String fingerprint = fingerprint("SINGLE", userId, null, List.of(voucherId),
                request.reasonCode(), request.description());
        var replay = transaction.completedReplay(idempotencyKey, fingerprint);
        if (replay.isPresent()) return result(userId, replay.get(), false);
        long orderId = authorities.resolveConsumerOrder(userId, voucherId);
        return create(userId, orderId, null, List.of(voucherId), request.reasonCode(),
                request.description(), idempotencyKey, "SINGLE", fingerprint);
    }

    /** 按订单内指定券集合申请消费者退款。 */
    public VoucherRefundVO requestOrder(ConsumerRefundDTO request, String idempotencyKey) {
        long userId = positive(authorities.requireConsumer().id());
        return create(userId, request.orderId(), request.orderId(), request.voucherIds(),
                request.reasonCode(), request.description(), idempotencyKey, "ORDER", null);
    }

    /** 按创建时间倒序分页查询当前消费者的退款。 */
    public PageResult<VoucherRefundVO> list(String status, int page, int size) {
        long userId = positive(authorities.requireConsumer().id());
        String normalized = normalizeStatus(status);
        FinanceRefundRepository.RefundPage result = refunds.findRefunds(
                userId, normalized, page, size);
        Map<Long, List<FinanceRefundRepository.Item>> items = refunds.findItemsByRefundIds(
                result.items().stream().map(FinanceRefundRepository.Refund::id).toList());
        List<VoucherRefundVO> views = result.items().stream()
                .map(refund -> toView(refund, items.getOrDefault(refund.id(), List.of())))
                .toList();
        return new PageResult<>(views, page, size, result.total());
    }

    /** 查询当前消费者可见的退款详情，越权与不存在统一返回404。 */
    public VoucherRefundVO get(long refundId) {
        long userId = positive(authorities.requireConsumer().id());
        FinanceRefundRepository.Refund refund = refunds.findRefundForUser(refundId, userId);
        if (refund == null) {
            throw FinanceBusinessException.notFound("REFUND_NOT_FOUND", "退款记录不存在");
        }
        return toView(refund);
    }

    /** 从退款事实和渠道尝试投影当前消费者可见的时间线。 */
    public List<RefundTimelineEventVO> timeline(long refundId) {
        long userId = positive(authorities.requireConsumer().id());
        FinanceRefundRepository.Refund refund = refunds.findRefundForUser(refundId, userId);
        if (refund == null) {
            throw FinanceBusinessException.notFound("REFUND_NOT_FOUND", "退款记录不存在");
        }
        return timeline(refund);
    }

    /** 按状态或独立审核执行队列分页查询管理端退款工作台。 */
    public PageResult<VoucherRefundVO> listAdmin(String status, String queue, int page, int size) {
        adminAuthorities.current();
        String normalizedQueue = normalizeQueue(queue);
        String normalizedStatus = normalizedQueue == null ? normalizeStatus(status) : null;
        FinanceRefundRepository.RefundPage result = refunds.findAdminRefunds(
                normalizedStatus, normalizedQueue, page, size);
        Map<Long, List<FinanceRefundRepository.Item>> items = refunds.findItemsByRefundIds(
                result.items().stream().map(FinanceRefundRepository.Refund::id).toList());
        List<VoucherRefundVO> views = result.items().stream()
                .map(refund -> toView(refund, items.getOrDefault(refund.id(), List.of())))
                .toList();
        return new PageResult<>(views, page, size, result.total());
    }

    /** 查询管理员可见的退款详情。 */
    public VoucherRefundVO getAdmin(long refundId) {
        adminAuthorities.current();
        FinanceRefundRepository.Refund refund = refunds.findRefund(refundId);
        if (refund == null) {
            throw FinanceBusinessException.notFound("REFUND_NOT_FOUND", "退款记录不存在");
        }
        return toView(refund);
    }

    /** 查询管理员可见的退款时间线。 */
    public List<RefundTimelineEventVO> timelineAdmin(long refundId) {
        adminAuthorities.current();
        FinanceRefundRepository.Refund refund = refunds.findRefund(refundId);
        if (refund == null) {
            throw FinanceBusinessException.notFound("REFUND_NOT_FOUND", "退款记录不存在");
        }
        return timeline(refund);
    }

    /** 人工审批或驳回退款，并在全局提交后返回最新finance事实。 */
    public VoucherRefundVO decideAdmin(long refundId, boolean approve, String reason,
            String idempotencyKey) {
        var admin = adminAuthorities.current();
        long adminId = positiveAdmin(admin.id());
        var outcome = decisions.decide(refundId, adminId, approve, reason,
                idempotencyKey, adminAuthorities.requestId());
        if (outcome.changed()) events.markGlobalCommitted(outcome.xid());
        FinanceRefundRepository.Refund refund = refunds.findRefund(outcome.refundId());
        if (refund == null) {
            throw new FinanceBusinessException(500, "REFUND_FACT_MISSING", "退款记录不存在");
        }
        return toView(refund);
    }

    private List<RefundTimelineEventVO> timeline(FinanceRefundRepository.Refund refund) {
        List<RefundTimelineEventVO> timeline = new ArrayList<>();
        addTimeline(timeline, "APPLICATION_CREATED", "已提交退款申请",
                refund.decisionStatus(), refund.description(), refund.requestedTime());
        if (refund.approvedTime() != null) {
            addTimeline(timeline, "REVIEW_COMPLETED", "退款审核完成",
                    refund.decisionStatus(), refund.reviewNote(), refund.approvedTime());
        } else if ("REJECTED".equals(refund.decisionStatus())) {
            addTimeline(timeline, "REVIEW_REJECTED", "退款审核未通过",
                    refund.decisionStatus(), refund.rejectReason(), refund.processedTime());
        }
        for (FinanceRefundRepository.Attempt attempt : refunds.findAttempts(refund.id())) {
            addTimeline(timeline, "EXECUTION_STARTED", "退款渠道开始处理", "PROCESSING",
                    "第 " + Math.max(1, attempt.retryCount()) + " 次 Mock 执行",
                    attempt.startedTime());
            addTimeline(timeline, "EXECUTION_RESULT", executionTitle(attempt.status()),
                    attempt.status(), attempt.failureMessage(), attempt.finishedTime());
        }
        timeline.sort(Comparator.comparing(RefundTimelineEventVO::occurredAt));
        return List.copyOf(timeline);
    }

    private VoucherRefundVO create(long userId, long orderId, Long fingerprintOrderId,
            List<Long> voucherIds, String reason, String description,
            String idempotencyKey, String mode, String knownFingerprint) {
        List<Long> normalized = voucherIds.stream().distinct().sorted().toList();
        String fingerprint = knownFingerprint == null
                ? fingerprint(mode, userId, fingerprintOrderId, normalized, reason, description)
                : knownFingerprint;
        var outcome = transaction.create(userId, orderId, normalized, reason, description,
                idempotencyKey, fingerprint, authorities.requestId());
        return result(userId, outcome, true);
    }

    private VoucherRefundVO result(long userId, FinanceRefundTransaction.Outcome outcome,
            boolean markCommitted) {
        if (markCommitted) events.markGlobalCommitted(outcome.xid());
        FinanceRefundRepository.Refund refund = refunds.findRefund(outcome.refundId());
        if (refund == null || refund.userId() != userId) {
            throw new FinanceBusinessException(500, "REFUND_FACT_MISSING", "退款记录不存在");
        }
        return toView(refund);
    }

    private String fingerprint(String mode, long userId, Long orderId, List<Long> voucherIds,
            String reason, String description) {
        List<Long> normalized = voucherIds.stream().distinct().sorted().toList();
        return sha256(mode + "|" + userId + "|" + (orderId == null ? "" : orderId) + "|"
                + normalized.stream().map(String::valueOf)
                        .reduce((a, b) -> a + "," + b).orElse("")
                + "|" + reason + "|" + (description == null ? "" : description));
    }

    private VoucherRefundVO toView(FinanceRefundRepository.Refund refund) {
        return toView(refund, refunds.findItems(refund.id()));
    }

    private VoucherRefundVO toView(FinanceRefundRepository.Refund refund,
            List<FinanceRefundRepository.Item> refundItems) {
        return toView(refund, refundItems, refund.productTitle(), refund.paymentProvider());
    }

    /** 使用当前商品标题与finance最新支付渠道组装商户售后视图。 */
    VoucherRefundVO merchantView(FinanceRefundRepository.Refund refund,
            List<FinanceRefundRepository.Item> refundItems, String productTitle,
            String paymentProvider) {
        return toView(refund, refundItems, productTitle, paymentProvider);
    }

    /** 复用现有时间线口径组装商户可见事件。 */
    List<RefundTimelineEventVO> merchantTimeline(FinanceRefundRepository.Refund refund) {
        return timeline(refund);
    }

    private VoucherRefundVO toView(FinanceRefundRepository.Refund refund,
            List<FinanceRefundRepository.Item> refundItems, String productTitle,
            String paymentProvider) {
        List<VoucherRefundItemVO> items = refundItems.stream()
                .map(item -> new VoucherRefundItemVO(Long.toString(item.id()),
                        Long.toString(item.voucherId()), item.redeemed(), item.saleAmount(),
                        item.customerPaidAmount(), item.platformSubsidyAmount(),
                        item.merchantSubsidyAmount(), item.serviceFeeAmount(),
                        item.refundableAmount(), item.refundAmount(), item.status(),
                        item.reversedIncomeAmount(), item.refundedServiceFeeAmount()))
                .toList();
        return new VoucherRefundVO(Long.toString(refund.id()),
                Long.toString(refund.voucherId()), Long.toString(refund.orderId()), refund.amount(),
                refund.status(), refund.reason(), reasonLabel(refund.reason()), refund.description(),
                productTitle, paymentProvider, Long.toString(refund.id()),
                Long.toString(refund.orderId()), refund.requestedTime(), refund.processedTime(),
                refund.source(), refund.rejectReason(), refund.failureCode(), refund.failureMessage(),
                refund.providerRefundNo(), refund.decisionStatus(), refund.executionStatus(),
                nullable(refund.ticketId()), refund.executionStartedTime(), refund.lastFailureTime(),
                refund.retryCount(), nullable(refund.currentHandlerId()),
                nullable(refund.reviewerAdminId()), refund.reviewNote(), refund.version(), items);
    }

    private String normalizeStatus(String status) {
        if (status == null || status.isBlank()) return null;
        String normalized = status.toUpperCase(Locale.ROOT);
        if (!REFUND_STATUSES.contains(normalized)) {
            throw FinanceBusinessException.badRequest("INVALID_STATUS", "退款状态无效");
        }
        return normalized;
    }

    private String normalizeQueue(String queue) {
        if (queue == null || queue.isBlank()) return null;
        String normalized = queue.trim().toUpperCase(Locale.ROOT);
        if (!Set.of("PENDING_REVIEW", "WAITING_EXECUTION", "PROCESSING", "FAILED",
                "MANUAL_REQUIRED", "PARTIAL_SUCCESS", "SUCCESS", "REJECTED")
                .contains(normalized)) {
            throw FinanceBusinessException.badRequest(
                    "INVALID_REFUND_QUEUE", "退款工作队列无效");
        }
        return normalized;
    }

    private void addTimeline(List<RefundTimelineEventVO> timeline, String type, String title,
            String status, String description, LocalDateTime occurredAt) {
        if (occurredAt != null) {
            timeline.add(new RefundTimelineEventVO(type, title, status, description, occurredAt));
        }
    }

    private String executionTitle(String status) {
        return switch (status == null ? "" : status) {
            case "SUCCESS" -> "退款执行成功";
            case "MANUAL_REQUIRED" -> "退款转人工处理";
            case "FAILED", "RETRY_WAITING" -> "退款执行失败";
            default -> "退款渠道状态更新";
        };
    }

    private long positive(String value) {
        try {
            long parsed = Long.parseLong(value);
            if (parsed < 1) throw new NumberFormatException();
            return parsed;
        } catch (RuntimeException exception) {
            throw new FinanceBusinessException(503, "CONSUMER_AUTH_SERVICE_UNAVAILABLE",
                    "消费者认证服务暂不可用");
        }
    }

    private long positiveAdmin(String value) {
        try {
            long parsed = Long.parseLong(value);
            if (parsed < 1) throw new NumberFormatException();
            return parsed;
        } catch (RuntimeException exception) {
            throw new FinanceBusinessException(503, "ADMIN_AUTH_SERVICE_UNAVAILABLE",
                    "管理员认证服务暂不可用");
        }
    }

    private String nullable(Long value) { return value == null ? null : value.toString(); }

    private String reasonLabel(String code) {
        if (code == null || code.isBlank()) return code;
        return Map.ofEntries(Map.entry("PLAN_CHANGED", "计划有变没时间消费"),
                Map.entry("BOUGHT_WRONG", "买多了/买错了"),
                Map.entry("SAFETY_CONCERN", "担心安全问题"),
                Map.entry("REGRET", "后悔了，不想要了"),
                Map.entry("MISTOOK_DELIVERY", "误以为是外卖"),
                Map.entry("RULES_UNCLEAR", "没看清使用规则"),
                Map.entry("QUEUE_TOO_LONG", "预约不上/排队太久"),
                Map.entry("CANNOT_CONTACT_SHOP", "联系不上商家"),
                Map.entry("SHOP_NOT_SERVING", "商家营业但不接待"),
                Map.entry("SHOP_EXCEPTION", "商户发起退款"),
                Map.entry("OTHER", "其他")).getOrDefault(code, code);
    }

    private String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
