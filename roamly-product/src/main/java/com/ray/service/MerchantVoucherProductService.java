package com.ray.service;

import com.ray.result.PageResult;
import com.ray.vo.MerchantVoucherProductVO;

/** 提供当前商户门店的团购券事实查询。 */
public interface MerchantVoucherProductService {
    /** 按审核状态、券型和关键词分页查询当前门店商品。 */
    PageResult<MerchantVoucherProductVO> list(
            String reviewStatus, String productType, String keyword, int page, int size);

    /** 查询当前门店商品完整草稿或只读事实。 */
    MerchantVoucherProductVO get(Long productId);
}
