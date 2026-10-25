package com.roamly.trade;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.ray.dto.VoucherRedemptionPreviewDTO;
import com.ray.exception.BusinessException;
import com.roamly.api.merchant.MerchantAuthority;
import com.roamly.api.product.ProductRedemptionSnapshot;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;

class VoucherRedemptionPreviewServiceTest {
    private static final Clock CLOCK = Clock.fixed(
            Instant.parse("2026-10-25T08:30:00Z"), ZoneId.of("Asia/Shanghai"));
    private final TradeVoucherRepository vouchers = mock(TradeVoucherRepository.class);
    private final TradeAuthorityGateway authorities = mock(TradeAuthorityGateway.class);
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    @SuppressWarnings("unchecked")
    private final ValueOperations<String, String> values = mock(ValueOperations.class);
    private VoucherRedemptionPreviewService service;

    @BeforeEach
    void setUp() {
        when(redis.opsForValue()).thenReturn(values);
        service = new VoucherRedemptionPreviewService(vouchers, authorities, redis, CLOCK);
    }

    @Test
    void createsFiveMinutePreviewWithoutChangingBusinessFacts() {
        when(authorities.requireMerchantOperator()).thenReturn(
                new MerchantAuthority("71", "VERIFIER", "ACTIVE", "10", List.of("redemption:write")));
        when(vouchers.findByCodeHash(any())).thenReturn(voucher("UNUSED", 2,
                LocalDateTime.of(2026, 10, 25, 0, 0), LocalDateTime.of(2026, 10, 26, 0, 0)));
        when(authorities.redemptionProduct(31L)).thenReturn(new ProductRedemptionSnapshot(
                "31", "10", "双人餐", "MULTI_USE", "次卡", "共 3 次",
                "购买后 30 天内有效", "不可叠加"));

        var result = service.preview(new VoucherRedemptionPreviewDTO("123456789012"));

        assertEquals("81", result.voucherId());
        assertEquals("9012", result.codeLast4());
        assertEquals(2, result.remainingUseCount());
        assertEquals(LocalDateTime.of(2026, 10, 25, 16, 35), result.expiresAt());
        verify(values).set(org.mockito.ArgumentMatchers.startsWith("roamly:redemption:preview:"),
                eq("81|10|71|MANUAL_CODE"), eq(java.time.Duration.ofMinutes(5)));
    }

    @Test
    void hidesOtherShopVoucherAndRejectsStateAndValidity() {
        when(authorities.requireMerchantOperator()).thenReturn(
                new MerchantAuthority("71", "OWNER", "ACTIVE", "10", List.of()));
        when(vouchers.findByCodeHash(any())).thenReturn(new TradeVoucherRepository.RedemptionVoucher(
                81L, 31L, 11L, "9012", 1, "UNUSED", null, null));
        assertCode("VOUCHER_NOT_FOUND");

        when(vouchers.findByCodeHash(any())).thenReturn(voucher("USED", 0, null, null));
        assertCode("VOUCHER_NOT_REDEEMABLE");

        when(vouchers.findByCodeHash(any())).thenReturn(voucher("UNUSED", 1,
                LocalDateTime.of(2026, 10, 25, 16, 31), null));
        assertCode("VOUCHER_NOT_IN_VALIDITY");
        verifyNoInteractions(values);
    }

    @Test
    void preservesEmptyProductPresentationWhenHistoricalProductIsMissing() {
        when(authorities.requireMerchantOperator()).thenReturn(
                new MerchantAuthority("71", "OWNER", "ACTIVE", "10", List.of()));
        when(vouchers.findByCodeHash(any())).thenReturn(voucher("PARTIALLY_USED", null, null, null));
        when(authorities.redemptionProduct(31L)).thenReturn(null);

        var result = service.preview(new VoucherRedemptionPreviewDTO("123456789012"));

        assertEquals(1, result.remainingUseCount());
        assertEquals(null, result.productTitle());
    }

    private void assertCode(String code) {
        BusinessException exception = assertThrows(BusinessException.class,
                () -> service.preview(new VoucherRedemptionPreviewDTO("123456789012")));
        assertEquals(code, exception.code());
    }

    private TradeVoucherRepository.RedemptionVoucher voucher(String status, Integer remaining,
            LocalDateTime from, LocalDateTime until) {
        return new TradeVoucherRepository.RedemptionVoucher(
                81L, 31L, 10L, "9012", remaining, status, from, until);
    }
}
