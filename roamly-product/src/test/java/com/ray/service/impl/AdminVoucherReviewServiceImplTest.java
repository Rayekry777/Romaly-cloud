package com.ray.service.impl;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.ray.dto.PlatformSubsidyUpdateDTO;
import com.ray.enums.VoucherReviewStatus;
import com.ray.result.PageResult;
import com.ray.vo.AdminVoucherReviewDetailVO;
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
        AdminAuthority authority = new AdminAuthority("7", "PLATFORM_ADMIN", List.of("VOUCHER_REVIEW"));
        when(authorities.current()).thenReturn(authority);
        when(authorities.requestId()).thenReturn("request-subsidy");
        var service = new AdminVoucherReviewServiceImpl(authorities, subsidies, queries);
        var request = new PlatformSubsidyUpdateDTO(3, 500L);

        service.updatePlatformSubsidy(31L, request);

        verify(subsidies).update(authority, 31L, 3, 500L, "request-subsidy");
    }

    @Test
    void authorizesBeforeDelegatingListAndDetailQueries() {
        ProductAdminAuthorityService authorities = mock(ProductAdminAuthorityService.class);
        ProductPlatformSubsidyTransaction subsidies = mock(ProductPlatformSubsidyTransaction.class);
        AdminVoucherReviewQueryService queries = mock(AdminVoucherReviewQueryService.class);
        when(authorities.current()).thenReturn(
                new AdminAuthority("7", "PLATFORM_ADMIN", List.of("VOUCHER_REVIEW")));
        when(queries.list(VoucherReviewStatus.PENDING, null, null, "券", 1, 20))
                .thenReturn(new PageResult<>(List.of(), 1, 20, 0));
        AdminVoucherReviewDetailVO detail = mock(AdminVoucherReviewDetailVO.class);
        when(queries.get(31L)).thenReturn(detail);
        var service = new AdminVoucherReviewServiceImpl(authorities, subsidies, queries);

        service.list(VoucherReviewStatus.PENDING, null, null, "券", 1, 20);
        service.get(31L);

        verify(authorities, org.mockito.Mockito.times(2)).current();
        verify(queries).list(VoucherReviewStatus.PENDING, null, null, "券", 1, 20);
        verify(queries).get(31L);
    }
}
