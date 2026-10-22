package com.ray.service.impl;

import com.ray.dto.PlatformSubsidyUpdateDTO;
import com.ray.service.AdminVoucherReviewService;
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

    public AdminVoucherReviewServiceImpl(
            ProductAdminAuthorityService authorities, ProductPlatformSubsidyTransaction subsidies) {
        this.authorities = authorities;
        this.subsidies = subsidies;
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
