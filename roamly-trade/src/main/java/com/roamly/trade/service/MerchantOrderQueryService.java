package com.roamly.trade.service;

import com.roamly.trade.repository.MerchantOrderQueryRepository;
import com.roamly.trade.security.TradeAuthorityGateway;

import com.roamly.trade.exception.BusinessException;
import com.roamly.trade.result.PageResult;
import com.roamly.trade.vo.VoucherOrderVO;
import java.util.Locale;
import java.util.Set;
import org.springframework.stereotype.Service;

/** 商户订单按merchant权威返回的当前门店隔离，不接受调用者指定范围。 */
@Service
public class MerchantOrderQueryService {
    private static final Set<String> STATUSES = Set.of("PENDING_PAYMENT", "PAID", "CANCELED", "COMPLETED", "REFUNDING", "REFUNDED");
    private final TradeAuthorityGateway gateway;
    private final MerchantOrderQueryRepository repository;
    public MerchantOrderQueryService(TradeAuthorityGateway gateway, MerchantOrderQueryRepository repository) {
        this.gateway = gateway; this.repository = repository;
    }

    /** 保留分页校验、商户门禁、状态解析顺序以及六状态精确过滤。 */
    public PageResult<VoucherOrderVO> list(String status, int page, int size) {
        if (page < 1 || size < 1 || size > 100) throw BusinessException.badRequest("INVALID_PAGE", "page 必须大于等于1，size 必须在1到100之间");
        var authority = gateway.requireMerchantOrderReader();
        String state = status == null || status.isBlank() ? null : status.trim().toUpperCase(Locale.ROOT);
        if (state != null && !STATUSES.contains(state)) throw BusinessException.badRequest("INVALID_STATUS", "订单状态无效");
        return repository.list(Long.valueOf(authority.shopId()), state, page, size);
    }
}
