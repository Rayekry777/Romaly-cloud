package com.ray.service.impl;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.ray.dto.PlatformSubsidyUpdateDTO;
import com.roamly.api.identity.AdminAuthority;
import com.roamly.product.ProductAdminAuthorityService;
import java.util.List;
import org.junit.jupiter.api.Test;

class AdminVoucherReviewServiceImplTest {
    @Test
    void authorizesBeforeDelegatingPlatformSubsidyCommand() {
        ProductAdminAuthorityService authorities = mock(ProductAdminAuthorityService.class);
        ProductPlatformSubsidyTransaction subsidies = mock(ProductPlatformSubsidyTransaction.class);
        AdminAuthority authority = new AdminAuthority("7", "PLATFORM_ADMIN", List.of("VOUCHER_REVIEW"));
        when(authorities.current()).thenReturn(authority);
        when(authorities.requestId()).thenReturn("request-subsidy");
        var service = new AdminVoucherReviewServiceImpl(authorities, subsidies);
        var request = new PlatformSubsidyUpdateDTO(3, 500L);

        service.updatePlatformSubsidy(31L, request);

        verify(subsidies).update(authority, 31L, 3, 500L, "request-subsidy");
    }
}
