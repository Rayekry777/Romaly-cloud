package com.roamly.product.service.impl;

import com.roamly.product.service.AdminVoucherReviewQueryService;
import com.roamly.product.transaction.ProductReviewDecisionTransaction;
import com.roamly.product.transaction.ProductPlatformSubsidyTransaction;

import com.roamly.product.dto.PlatformSubsidyUpdateDTO;
import com.roamly.product.dto.VoucherReviewApprovalDTO;
import com.roamly.product.dto.VoucherReviewRejectionDTO;
import com.roamly.product.entity.VoucherProduct;
import com.roamly.product.enums.VoucherSaleStatus;
import com.roamly.product.enums.VoucherProductType;
import com.roamly.product.enums.VoucherReviewStatus;
import com.roamly.product.exception.BusinessException;
import com.roamly.product.result.PageResult;
import com.roamly.product.service.AdminVoucherReviewService;
import com.roamly.product.vo.AdminVoucherReviewDetailVO;
import com.roamly.product.vo.AdminVoucherReviewListItemVO;
import com.roamly.product.vo.AdminVoucherReviewResultVO;
import com.roamly.api.identity.AdminAuthority;
import com.roamly.product.security.ProductAdminAuthorityService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/** 编排管理员权威鉴权与product自有补贴事实更新。 */
@Slf4j
@Service
public class AdminVoucherReviewServiceImpl implements AdminVoucherReviewService {
    private final ProductAdminAuthorityService authorities;
    private final ProductPlatformSubsidyTransaction subsidies;
    private final AdminVoucherReviewQueryService queries;
    private final ProductReviewDecisionTransaction decisions;

    public AdminVoucherReviewServiceImpl(
            ProductAdminAuthorityService authorities, ProductPlatformSubsidyTransaction subsidies,
            AdminVoucherReviewQueryService queries, ProductReviewDecisionTransaction decisions) {
        this.authorities = authorities;
        this.subsidies = subsidies;
        this.queries = queries;
        this.decisions = decisions;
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

    /** {@inheritDoc} */
    @Override
    public AdminVoucherReviewResultVO approve(
            Long productId, String idempotencyKey, VoucherReviewApprovalDTO request) {
        return decide(productId, idempotencyKey, request.version(), null);
    }

    /** {@inheritDoc} */
    @Override
    public AdminVoucherReviewResultVO reject(
            Long productId, String idempotencyKey, VoucherReviewRejectionDTO request) {
        String reason = request.reason() == null ? null : request.reason().trim();
        if (reason == null || reason.isEmpty()) {
            throw new BusinessException(
                    400, "VOUCHER_REVIEW_REASON_REQUIRED", "驳回原因不能为空");
        }
        return decide(productId, idempotencyKey, request.version(), reason);
    }

    private AdminVoucherReviewResultVO decide(
            long productId, String idempotencyKey, int version, String rejectionReason) {
        AdminAuthority authority = authorities.current();
        VoucherProduct product = decisions.decide(authority, productId, version,
                idempotencyKey, rejectionReason, authorities.requestId());
        String reviewerName = product.getReviewerAdminId() == null
                ? null : authorities.reviewerDisplayName(product.getReviewerAdminId());
        VoucherReviewStatus review = VoucherReviewStatus.valueOf(product.getReviewStatus());
        VoucherSaleStatus sale = product.getSaleStatus() == null
                ? null : VoucherSaleStatus.valueOf(product.getSaleStatus());
        log.info("[商品审核] 决策完成，adminId={}，productId={}，decision={}，version={}",
                authority.id(), productId, review.name(), product.getVersion());
        return new AdminVoucherReviewResultVO(product.getId().toString(), review, review.label(),
                sale, sale == null ? null : sale.label(),
                product.getReviewerAdminId() == null ? null : product.getReviewerAdminId().toString(),
                reviewerName, product.getReviewedAt(), product.getVersion());
    }
}
