package com.ray.service;

import com.ray.dto.MerchantApplicationSaveDTO;
import com.ray.vo.MerchantApplicationVO;

/** 维护当前游客的入驻草稿、权威媒体预览和幂等提交。 */
public interface MerchantApplicationService {
    MerchantApplicationVO current();
    MerchantApplicationVO saveDraft(MerchantApplicationSaveDTO request);
    MerchantApplicationVO submit(String idempotencyKey);
}
