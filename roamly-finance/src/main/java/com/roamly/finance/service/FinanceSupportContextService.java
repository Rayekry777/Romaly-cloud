package com.roamly.finance.service;

import com.roamly.finance.exception.FinanceBusinessException;
import com.roamly.finance.repository.FinanceSupportContextRepository;

import com.roamly.api.support.MerchantSupportRefundContextQuery;
import com.roamly.api.support.SupportRefundContext;
import com.roamly.api.support.SupportRefundContextQuery;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 校验客服关联退款的消费者归属，并仅返回订单链路ID。 */
@Service
public class FinanceSupportContextService {
    private final FinanceSupportContextRepository repository;

    public FinanceSupportContextService(FinanceSupportContextRepository repository) {
        this.repository = repository;
    }

    /** 查询退款对应订单；缺失或越权均隐藏为同一404。 */
    @Transactional(readOnly = true)
    public SupportRefundContext resolve(String caller, SupportRefundContextQuery query) {
        if (!"roamly-support".equals(caller)) {
            throw new FinanceBusinessException(403, "SERVICE_SCOPE_DENIED", "调用范围不允许");
        }
        Long orderId = repository.findRefundOrder(
                Long.parseLong(query.userId()), Long.parseLong(query.refundId()));
        if (orderId == null) {
            throw FinanceBusinessException.notFound(
                    "RELATED_RESOURCE_NOT_FOUND", "关联业务资源不存在");
        }
        return new SupportRefundContext(orderId.toString());
    }

    /** 按权威门店查询退款订单链路；缺失或越权均隐藏为同一404。 */
    @Transactional(readOnly = true)
    public SupportRefundContext resolveMerchant(
            String caller, MerchantSupportRefundContextQuery query) {
        requireSupport(caller);
        Long orderId = repository.findMerchantRefundOrder(
                Long.parseLong(query.shopId()), Long.parseLong(query.refundId()));
        if (orderId == null) {
            throw FinanceBusinessException.notFound(
                    "RELATED_RESOURCE_NOT_FOUND", "关联业务资源不存在");
        }
        return new SupportRefundContext(orderId.toString());
    }

    private void requireSupport(String caller) {
        if (!"roamly-support".equals(caller)) {
            throw new FinanceBusinessException(
                    403, "SERVICE_SCOPE_DENIED", "调用范围不允许");
        }
    }
}
