package com.ray.service;

import com.ray.vo.VoucherProductDetailVO;
import com.ray.vo.VoucherProductVO;
import java.util.List;

/** Exposes public voucher-product reads while product remains the sole fact owner. */
public interface VoucherProductService {
    List<VoucherProductVO> listByShop(Long shopId, String status);
    VoucherProductDetailVO getDetail(Long productId);
}
