package com.ray.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.ray.dto.PlatformSubsidyUpdateDTO;
import com.ray.dto.VoucherReviewApprovalDTO;
import com.ray.dto.VoucherReviewRejectionDTO;
import com.ray.entity.VoucherProduct;
import com.ray.enums.VoucherReviewStatus;
import com.ray.result.PageResult;
import com.ray.vo.AdminVoucherReviewDetailVO;
import com.ray.vo.AdminVoucherReviewResultVO;
import java.time.LocalDateTime;
import java.util.List;
import com.roamly.api.identity.AdminAuthority;
import com.roamly.product.ProductAdminAuthorityService;
import org.junit.jupiter.api.Test;

class AdminVoucherReviewServiceImplTest {
    @Test
    void authorizesBeforeDelegatingPlatformSubsidyCommand() {
        ProductAdminAuthorityService authorities = mock(ProductAdminAuthorityService.class);
        ProductPlatformSubsidyTransaction subsidies = mock(ProductPlatformSubsidyTransaction.class);
        AdminVoucherReviewQueryService queries = mock(AdminVoucherReviewQueryService.class);
        ProductReviewDecisionTransaction decisions = mock(ProductReviewDecisionTransaction.class);
        AdminAuthority authority = new AdminAuthority("7", "PLATFORM_ADMIN", List.of("VOUCHER_REVIEW"));
        when(authorities.current()).thenReturn(authority);
        when(authorities.requestId()).thenReturn("request-subsidy");
        var service = new AdminVoucherReviewServiceImpl(authorities, subsidies, queries, decisions);
        var request = new PlatformSubsidyUpdateDTO(3, 500L);

        service.updatePlatformSubsidy(31L, request);

        verify(subsidies).update(authority, 31L, 3, 500L, "request-subsidy");
    }

    @Test
    void authorizesBeforeDelegatingListAndDetailQueries() {
        ProductAdminAuthorityService authorities = mock(ProductAdminAuthorityService.class);
        ProductPlatformSubsidyTransaction subsidies = mock(ProductPlatformSubsidyTransaction.class);
        AdminVoucherReviewQueryService queries = mock(AdminVoucherReviewQueryService.class);
        ProductReviewDecisionTransaction decisions = mock(ProductReviewDecisionTransaction.class);
        when(authorities.current()).thenReturn(
                new AdminAuthority("7", "PLATFORM_ADMIN", List.of("VOUCHER_REVIEW")));
        when(queries.list(VoucherReviewStatus.PENDING, null, null, "券", 1, 20))
                .thenReturn(new PageResult<>(List.of(), 1, 20, 0));
        AdminVoucherReviewDetailVO detail = mock(AdminVoucherReviewDetailVO.class);
        when(queries.get(31L)).thenReturn(detail);
        var service = new AdminVoucherReviewServiceImpl(authorities, subsidies, queries, decisions);

        service.list(VoucherReviewStatus.PENDING, null, null, "券", 1, 20);
        service.get(31L);

        verify(authorities, org.mockito.Mockito.times(2)).current();
        verify(queries).list(VoucherReviewStatus.PENDING, null, null, "券", 1, 20);
        verify(queries).get(31L);
    }

    @Test
    void authorizesCommitsDecisionAndResolvesStoredReviewerName() {
        ProductAdminAuthorityService authorities = mock(ProductAdminAuthorityService.class);
        ProductPlatformSubsidyTransaction subsidies = mock(ProductPlatformSubsidyTransaction.class);
        AdminVoucherReviewQueryService queries = mock(AdminVoucherReviewQueryService.class);
        ProductReviewDecisionTransaction decisions = mock(ProductReviewDecisionTransaction.class);
        AdminAuthority authority = new AdminAuthority("7", "PLATFORM_ADMIN", List.of("VOUCHER_REVIEW"));
        VoucherProduct committed = new VoucherProduct().setId(31L).setReviewStatus("APPROVED")
                .setReviewerAdminId(9L).setReviewedAt(LocalDateTime.of(2026, 10, 22, 12, 0))
                .setVersion(4);
        when(authorities.current()).thenReturn(authority);
        when(authorities.requestId()).thenReturn("request-review");
        when(decisions.decide(authority, 31L, 3, "review-key-0001", null, "request-review"))
                .thenReturn(committed);
        when(authorities.reviewerDisplayName(9L)).thenReturn("历史审核员");
        var service = new AdminVoucherReviewServiceImpl(authorities, subsidies, queries, decisions);

        AdminVoucherReviewResultVO result = service.approve(
                31L, "review-key-0001", new VoucherReviewApprovalDTO(3));

        assertEquals("31", result.productId());
        assertEquals(VoucherReviewStatus.APPROVED, result.reviewStatus());
        assertEquals("9", result.reviewerAdminId());
        assertEquals("历史审核员", result.reviewerDisplayName());
        assertEquals(4, result.version());
        verify(authorities).reviewerDisplayName(9L);
    }

    @Test
    void trimsRejectionReasonBeforeFingerprintAndPersistence() {
        ProductAdminAuthorityService authorities = mock(ProductAdminAuthorityService.class);
        ProductPlatformSubsidyTransaction subsidies = mock(ProductPlatformSubsidyTransaction.class);
        AdminVoucherReviewQueryService queries = mock(AdminVoucherReviewQueryService.class);
        ProductReviewDecisionTransaction decisions = mock(ProductReviewDecisionTransaction.class);
        AdminAuthority authority = new AdminAuthority("7", "PLATFORM_ADMIN", List.of("VOUCHER_REVIEW"));
        VoucherProduct committed = new VoucherProduct().setId(31L).setReviewStatus("REJECTED")
                .setReviewerAdminId(7L).setVersion(4);
        when(authorities.current()).thenReturn(authority);
        when(authorities.requestId()).thenReturn("request-review");
        when(decisions.decide(authority, 31L, 3, "review-key-0002", "资料不完整", "request-review"))
                .thenReturn(committed);
        var service = new AdminVoucherReviewServiceImpl(authorities, subsidies, queries, decisions);

        service.reject(31L, "review-key-0002", new VoucherReviewRejectionDTO(3, " 资料不完整 "));

        verify(decisions).decide(authority, 31L, 3,
                "review-key-0002", "资料不完整", "request-review");
    }
}
