package com.ray.service.impl;

import com.ray.dto.PlatformSubsidyUpdateDTO;
import com.ray.enums.VoucherProductType;
import com.ray.enums.VoucherReviewStatus;
import com.ray.result.PageResult;
import com.ray.service.AdminVoucherReviewService;
import com.ray.vo.AdminVoucherReviewDetailVO;
import com.ray.vo.AdminVoucherReviewListItemVO;
import com.roamly.api.identity.AdminAuthority;
import com.roamly.product.ProductAdminAuthorityService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/** 编排管理员权威鉴权与product自有补贴事实更新。 */
@Slf4j
@Service
public class AdminVoucherReviewServiceImpl implements AdminVoucherReviewService {
    private final ProductAdminAuthorityService authorities;
    private final ProductPlatformSubsidyTransaction subsidies;
    private final AdminVoucherReviewQueryService queries;

    public AdminVoucherReviewServiceImpl(
            ProductAdminAuthorityService authorities, ProductPlatformSubsidyTransaction subsidies,
            AdminVoucherReviewQueryService queries) {
        this.authorities = authorities;
        this.subsidies = subsidies;
        this.queries = queries;
    }

    /** {@inheritDoc} */
    @Override
    public PageResult<AdminVoucherReviewListItemVO> list(
            VoucherReviewStatus status, VoucherProductType productType, String shopId,
            String keyword, int page, int size) {
        authorities.current();
        return queries.list(status, productType, shopId, keyword, page, size);
    }

    /** {@inheritDoc} */
    @Override
    public AdminVoucherReviewDetailVO get(Long productId) {
        authorities.current();
        return queries.get(productId);
    }

    /** {@inheritDoc} */
    @Override
    public void updatePlatformSubsidy(Long productId, PlatformSubsidyUpdateDTO request) {
        AdminAuthority authority = authorities.current();
        subsidies.update(authority, productId, request.version(),
                request.platformDiscountAmount(), authorities.requestId());
        log.info("[平台补贴] 设置成功，adminId={}，productId={}，amount={}，version={}",
                authority.id(), productId, request.platformDiscountAmount(), request.version());
    }
}
