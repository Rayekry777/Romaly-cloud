package com.roamly.trade.service;

import com.roamly.trade.mapper.ConsumptionEligibilityMapper;

import com.roamly.api.trade.ConsumptionEligibility;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 提供点评等履约后能力所需的只读核销资格。 */
@Service
public class ConsumptionEligibilityService {
    private final ConsumptionEligibilityMapper mapper;
    public ConsumptionEligibilityService(ConsumptionEligibilityMapper mapper) { this.mapper=mapper; }

    /** 按消费者和门店返回trade权威的最近核销券快照。 */
    @Transactional(readOnly=true)
    public ConsumptionEligibility query(Long userId,Long shopId) {
        Long voucherId=mapper.latestRedeemedVoucherId(userId,shopId);
        return new ConsumptionEligibility(voucherId!=null,voucherId==null?null:voucherId.toString());
    }
}
