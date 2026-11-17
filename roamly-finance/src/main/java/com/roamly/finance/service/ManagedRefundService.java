package com.roamly.finance.service;

import com.roamly.finance.client.FinanceRefundReadTradeGateway;
import com.roamly.finance.event.FinanceRefundEventStore;
import com.roamly.finance.exception.FinanceBusinessException;
import com.roamly.finance.repository.FinanceRefundRepository;
import com.roamly.finance.security.FinanceAdminAuthorityService;
import com.roamly.finance.security.FinanceMerchantAfterSalesAuthority;
import com.roamly.finance.transaction.AdminRefundDecisionTransaction;
import com.roamly.finance.transaction.ManagedRefundTransaction;

import com.roamly.finance.dto.AdminRefundDTO;
import com.roamly.finance.dto.MerchantRefundDTO;
import com.roamly.finance.vo.VoucherRefundVO;
import java.util.List;
import org.springframework.stereotype.Service;

/** 商户和管理员代申请退款，业务金额只能来自trade权威快照。 */
@Service
public class ManagedRefundService {
    private final FinanceMerchantAfterSalesAuthority merchants;
    private final FinanceAdminAuthorityService admins;
    private final ManagedRefundTransaction transaction;
    private final AdminRefundDecisionTransaction decisions;
    private final FinanceRefundRepository refunds;
    private final FinanceRefundEventStore events;
    private final FinanceRefundReadTradeGateway reads;
    private final FinanceRefundService views;

    public ManagedRefundService(FinanceMerchantAfterSalesAuthority merchants,
            FinanceAdminAuthorityService admins, ManagedRefundTransaction transaction,
            AdminRefundDecisionTransaction decisions, FinanceRefundRepository refunds,
            FinanceRefundEventStore events, FinanceRefundReadTradeGateway reads,
            FinanceRefundService views) {
        this.merchants = merchants; this.admins = admins; this.transaction = transaction;
        this.decisions = decisions; this.refunds = refunds; this.events = events;
        this.reads = reads; this.views = views;
    }

    /** 当前商户按原字符串ID发起本店售后，输入次序决定首券而不改变金额。 */
    public VoucherRefundVO merchant(MerchantRefundDTO request, String key) {
        var account = merchants.creator();
        requireKey(key);
        long order = identifier(request.orderId(), "orderId");
        var ids = request.voucherIds().stream().map(id -> identifier(id, "voucherId")).toList();
        var outcome = transaction.create("MERCHANT", Long.parseLong(account.id()),
                Long.parseLong(account.shopId()), order, ids, request.reasonCode(), request.description(),
                key, merchants.requestId());
        events.markGlobalCommitted(outcome.xid());
        return view(outcome.refundId());
    }

    /** 管理员代申请在同一个全局事务内立即经过原人工批准状态机。 */
    public VoucherRefundVO admin(AdminRefundDTO request, String key) {
        var account = admins.current();
        requireKey(key);
        var outcome = transaction.create("ADMIN", Long.parseLong(account.id()), null,
                request.orderId(), request.voucherIds(), request.reasonCode(), request.description(),
                key, admins.requestId());
        events.markGlobalCommitted(outcome.xid());
        return view(outcome.refundId());
    }

    /** 失败人工重试复用原退款及渠道键，重复请求返回当前业务事实。 */
    public VoucherRefundVO retry(long id, String key) {
        var account = admins.current();
        requireKey(key);
        var outcome = decisions.decide(id, Long.parseLong(account.id()), true, null, key, admins.requestId());
        if (outcome.changed()) events.markGlobalCommitted(outcome.xid());
        return view(id);
    }

    private VoucherRefundVO view(long id) {
        var refund = refunds.findRefund(id);
        if (refund == null) throw FinanceBusinessException.notFound("REFUND_NOT_FOUND", "退款记录不存在");
        var reference = reads.orderReferences(List.of(refund.orderId())).get(refund.orderId());
        return views.merchantView(refund, refunds.findItems(id),
                reference == null ? null : reference.productTitle(), refunds.findPaymentProvider(refund.orderId()));
    }
    private long identifier(String value, String field) {
        try { long id = Long.parseLong(value); if (id > 0) return id; }
        catch (NumberFormatException ignored) { }
        throw FinanceBusinessException.badRequest("INVALID_ID", field + "必须是正整数字符串");
    }
    private void requireKey(String key) {
        if (key == null || key.isBlank()) throw FinanceBusinessException.badRequest(
                "IDEMPOTENCY_KEY_REQUIRED", "Idempotency-Key 不能为空");
    }
}
