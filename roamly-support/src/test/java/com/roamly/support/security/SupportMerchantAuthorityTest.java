package com.roamly.support.security;

import com.roamly.support.exception.SupportBusinessException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.roamly.api.merchant.MerchantAuthority;
import com.roamly.clients.merchant.MerchantClient;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

/** 验证support只接受merchant权威确认的已激活账号和门店。 */
class SupportMerchantAuthorityTest {
    @Test
    void forwardsBearerAndReturnsActiveMerchant() {
        MerchantClient merchant = mock(MerchantClient.class);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer merchant-token");
        request.addHeader("X-Roamly-Request-Id", "support-merchant-test");
        MerchantAuthority expected = new MerchantAuthority(
                "17", "OWNER", "ACTIVE", "27", List.of("SHOP_MANAGE"),
                "负责人", "测试门店", null, "ACTIVE");
        when(merchant.session(eq("Bearer merchant-token"),
                eq("support-merchant-test"), startsWith("00-"))).thenReturn(expected);

        assertEquals(expected, new SupportMerchantAuthority(merchant, request).require());
        verify(merchant).session(eq("Bearer merchant-token"),
                eq("support-merchant-test"), startsWith("00-"));
    }

    @Test
    void rejectsUnactivatedMerchantAuthority() {
        MerchantClient merchant = mock(MerchantClient.class);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer merchant-token");
        request.addHeader("X-Roamly-Request-Id", "support-pending-test");
        when(merchant.session(eq("Bearer merchant-token"), eq("support-pending-test"),
                startsWith("00-"))).thenReturn(new MerchantAuthority(
                        "17", "OWNER", "PENDING", null, List.of()));

        SupportBusinessException error = assertThrows(SupportBusinessException.class,
                () -> new SupportMerchantAuthority(merchant, request).require());

        assertEquals(403, error.status());
        assertEquals("MERCHANT_ACTIVATION_REQUIRED", error.code());
    }

    @Test
    void rejectsSuspendedMerchantShop() {
        MerchantClient merchant = mock(MerchantClient.class);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer merchant-token");
        request.addHeader("X-Roamly-Request-Id", "support-suspended-test");
        when(merchant.session(eq("Bearer merchant-token"), eq("support-suspended-test"),
                startsWith("00-"))).thenReturn(new MerchantAuthority(
                        "17", "OWNER", "ACTIVE", "27", List.of(),
                        "负责人", "测试门店", null, "DISABLED"));

        SupportBusinessException error = assertThrows(SupportBusinessException.class,
                () -> new SupportMerchantAuthority(merchant, request).require());

        assertEquals(403, error.status());
        assertEquals("MERCHANT_SHOP_SUSPENDED", error.code());
    }

    @Test
    void rejectsMissingMerchantShop() {
        MerchantClient merchant = mock(MerchantClient.class);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer merchant-token");
        request.addHeader("X-Roamly-Request-Id", "support-missing-shop-test");
        when(merchant.session(eq("Bearer merchant-token"), eq("support-missing-shop-test"),
                startsWith("00-"))).thenReturn(new MerchantAuthority(
                        "17", "OWNER", "ACTIVE", "27", List.of(),
                        "负责人", null, null, "MISSING"));

        SupportBusinessException error = assertThrows(SupportBusinessException.class,
                () -> new SupportMerchantAuthority(merchant, request).require());

        assertEquals(409, error.status());
        assertEquals("MERCHANT_SHOP_NOT_FOUND", error.code());
    }

    @Test
    void failsClosedDuringRollingUpgradeWithoutShopStatus() {
        MerchantClient merchant = mock(MerchantClient.class);
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer merchant-token");
        request.addHeader("X-Roamly-Request-Id", "support-old-contract-test");
        when(merchant.session(eq("Bearer merchant-token"), eq("support-old-contract-test"),
                startsWith("00-"))).thenReturn(new MerchantAuthority(
                        "17", "OWNER", "ACTIVE", "27", List.of()));

        SupportBusinessException error = assertThrows(SupportBusinessException.class,
                () -> new SupportMerchantAuthority(merchant, request).require());

        assertEquals(503, error.status());
        assertEquals("MERCHANT_AUTH_SERVICE_UNAVAILABLE", error.code());
    }

    @Test
    void rejectsMissingBearerBeforeCallingMerchant() {
        MerchantClient merchant = mock(MerchantClient.class);
        SupportBusinessException error = assertThrows(SupportBusinessException.class,
                () -> new SupportMerchantAuthority(
                        merchant, new MockHttpServletRequest()).require());

        assertEquals(401, error.status());
        assertEquals("UNAUTHORIZED", error.code());
        verifyNoInteractions(merchant);
    }
}
