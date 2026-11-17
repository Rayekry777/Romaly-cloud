package com.roamly.trade.service;

import com.roamly.trade.repository.MerchantRedemptionIncomeRepository;
import com.roamly.trade.security.TradeAuthorityGateway;

import com.roamly.trade.exception.BusinessException;
import com.roamly.trade.vo.RedemptionIncomeBreakdownVO;
import org.springframework.stereotype.Service;

/** 商户核销收入明细保持八项历史金额与费率，不重新计算收入或服务费。 */
@Service
public class MerchantRedemptionIncomeService {
    private final TradeAuthorityGateway gateway;
    private final MerchantRedemptionIncomeRepository repository;
    public MerchantRedemptionIncomeService(TradeAuthorityGateway gateway, MerchantRedemptionIncomeRepository repository) {
        this.gateway = gateway; this.repository = repository;
    }

    /** 当前核销读取资格先于自有库查询；缺失及跨店均404。 */
    public RedemptionIncomeBreakdownVO get(Long id) {
        var authority = gateway.requireMerchantRedemptionReader();
        var income = repository.find(id,Long.valueOf(authority.shopId()));
        if (income == null) throw BusinessException.notFound("REDEMPTION_NOT_FOUND","核销记录不存在");
        return income;
    }
}
