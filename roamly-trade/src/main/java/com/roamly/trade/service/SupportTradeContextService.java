package com.roamly.trade.service;

import com.roamly.trade.repository.SupportTradeContextRepository;

import com.roamly.trade.exception.BusinessException;
import com.roamly.api.support.MerchantSupportTradeContextQuery;
import com.roamly.api.support.SupportTradeContext;
import com.roamly.api.support.SupportTradeContextQuery;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 校验客服关联交易资源的消费者归属，并仅返回订单链路ID。 */
@Service
public class SupportTradeContextService {
    private final SupportTradeContextRepository repository;

    public SupportTradeContextService(SupportTradeContextRepository repository) {
        this.repository = repository;
    }

    /** 查询订单、券和核销资源；任一缺失或越权均隐藏为同一404。 */
    @Transactional(readOnly = true)
    public SupportTradeContext resolve(String caller, SupportTradeContextQuery query) {
        if (!"roamly-support".equals(caller)) {
            throw new BusinessException(403, "SERVICE_SCOPE_DENIED", "调用范围不允许");
        }
        long userId = Long.parseLong(query.userId());
        Long order = query.orderId() == null ? null
                : repository.findOrder(userId, Long.parseLong(query.orderId()));
        Long voucher = query.voucherId() == null ? null
                : repository.findVoucherOrder(userId, Long.parseLong(query.voucherId()));
        Long redemption = query.redemptionId() == null ? null
                : repository.findRedemptionOrder(userId, Long.parseLong(query.redemptionId()));
        if (query.orderId() != null && order == null
                || query.voucherId() != null && voucher == null
                || query.redemptionId() != null && redemption == null) {
            throw BusinessException.notFound(
                    "RELATED_RESOURCE_NOT_FOUND", "关联业务资源不存在");
        }
        return new SupportTradeContext(format(order), format(voucher), format(redemption));
    }

    /** 按权威门店查询商户关联资源；任一缺失或越权均隐藏为同一404。 */
    @Transactional(readOnly = true)
    public SupportTradeContext resolveMerchant(
            String caller, MerchantSupportTradeContextQuery query) {
        requireSupport(caller);
        long shopId = Long.parseLong(query.shopId());
        Long order = query.orderId() == null ? null
                : repository.findMerchantOrder(shopId, Long.parseLong(query.orderId()));
        Long voucher = query.voucherId() == null ? null
                : repository.findMerchantVoucherOrder(shopId, Long.parseLong(query.voucherId()));
        Long redemption = query.redemptionId() == null ? null
                : repository.findMerchantRedemptionOrder(
                        shopId, Long.parseLong(query.redemptionId()));
        if (query.orderId() != null && order == null
                || query.voucherId() != null && voucher == null
                || query.redemptionId() != null && redemption == null) {
            throw BusinessException.notFound(
                    "RELATED_RESOURCE_NOT_FOUND", "关联业务资源不存在");
        }
        return new SupportTradeContext(format(order), format(voucher), format(redemption));
    }

    private void requireSupport(String caller) {
        if (!"roamly-support".equals(caller)) {
            throw new BusinessException(403, "SERVICE_SCOPE_DENIED", "调用范围不允许");
        }
    }

    private String format(Long value) {
        return value == null ? null : value.toString();
    }
}
