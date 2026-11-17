package com.roamly.product.service;

import com.roamly.product.dto.MerchantVoucherProductCreateDTO;
import com.roamly.product.dto.MerchantVoucherProductOffSaleDTO;
import com.roamly.product.dto.MerchantVoucherProductSubmitDTO;
import com.roamly.product.dto.MerchantVoucherProductUpdateDTO;
import com.roamly.product.result.PageResult;
import com.roamly.product.vo.MerchantVoucherProductVO;

/** 提供当前商户门店的团购券创建与事实查询。 */
public interface MerchantVoucherProductService {
    /** 按审核状态、券型和关键词分页查询当前门店商品。 */
    PageResult<MerchantVoucherProductVO> list(
            String reviewStatus, String productType, String keyword, int page, int size);

    /** 创建券型固定、库存为零的门店空草稿。 */
    MerchantVoucherProductVO create(MerchantVoucherProductCreateDTO request);

    /** 查询当前门店商品完整草稿或只读事实。 */
    MerchantVoucherProductVO get(Long productId);

    /** 以乐观锁完整覆盖可编辑草稿，并恢复为待提交审核状态。 */
    MerchantVoucherProductVO update(Long productId, MerchantVoucherProductUpdateDTO request);

    /** 删除从未提交且没有订单的草稿。 */
    void delete(Long productId);

    /** 复制完整商品事实和独立媒体对象，并重置审核、销售和销量生命周期。 */
    MerchantVoucherProductVO copy(Long productId);

    /** 校验完整性并按商品版本和幂等键提交审核。 */
    MerchantVoucherProductVO submit(
            Long productId, String idempotencyKey, MerchantVoucherProductSubmitDTO request);

    /** 幂等下架已审核商品。 */
    MerchantVoucherProductVO offSale(
            Long productId, String idempotencyKey, MerchantVoucherProductOffSaleDTO request);
}
