package com.roamly.merchant.service;

import com.roamly.merchant.dto.MerchantApplicationSaveDTO;
import com.roamly.merchant.vo.MerchantApplicationVO;

/** 维护当前游客的入驻草稿、权威媒体预览和幂等提交。 */
public interface MerchantApplicationService {
    MerchantApplicationVO current();
    MerchantApplicationVO saveDraft(MerchantApplicationSaveDTO request);
    MerchantApplicationVO submit(String idempotencyKey);
}
