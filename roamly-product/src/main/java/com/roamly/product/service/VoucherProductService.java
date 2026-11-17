package com.roamly.product.service;

import com.roamly.product.vo.VoucherProductDetailVO;
import com.roamly.product.vo.VoucherProductVO;
import java.util.List;

/** Exposes public voucher-product reads while product remains the sole fact owner. */
public interface VoucherProductService {
    List<VoucherProductVO> listByShop(Long shopId, String status);
    VoucherProductDetailVO getDetail(Long productId);
}
