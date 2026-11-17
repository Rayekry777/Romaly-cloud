package com.roamly.product.service.impl;

import com.roamly.product.dto.ProductDraftSnapshot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.roamly.product.dto.MerchantVoucherPackageItemDTO;
import com.roamly.product.dto.MerchantVoucherProductUpdateDTO;
import com.roamly.product.dto.VoucherProductCashRuleDTO;
import com.roamly.product.entity.VoucherProduct;
import com.roamly.product.exception.BusinessException;
import java.util.List;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class ProductDraftValidatorTest {
    private final ProductDraftValidator validator =
            new ProductDraftValidator(JsonMapper.builder().findAndAddModules().build());

    @Test
    void keepsPlatformDiscountOutsideMerchantRequestAndNormalizesSnapshot() {
        VoucherProduct product = product("CASH").setPlatformDiscountAmount(500L);

        ProductDraftSnapshot result = validator.validate(product, request("91", List.of("92"), List.of(),
                new VoucherProductCashRuleDTO(5000L, 5000L, " 规则 ")));

        assertEquals(500L, result.platformDiscountAmount());
        assertEquals(100L, result.merchantSubsidyAmount());
        assertEquals("标题", result.title());
        assertEquals("规则", result.cashRule().description());
    }

    @Test
    void rejectsDuplicateOrCrossPurposeMediaAndSubsidyOverflow() {
        VoucherProduct product = product("CASH").setPlatformDiscountAmount(500L);
        BusinessException sameMedia = assertThrows(BusinessException.class,
                () -> validator.validate(product, request("91", List.of("91"), List.of(), null)));
        assertEquals("VOUCHER_PRODUCT_INCOMPLETE", sameMedia.code());

        MerchantVoucherProductUpdateDTO request = request(null, List.of(), List.of(), null);
        VoucherProduct expensiveDiscount = product("CASH").setPlatformDiscountAmount(5000L);
        assertEquals("VOUCHER_PRODUCT_INCOMPLETE", assertThrows(BusinessException.class,
                () -> validator.validate(expensiveDiscount, request)).code());
    }

    @Test
    void rejectsFieldsThatBelongToAnotherVoucherType() {
        VoucherProduct product = product("DISCOUNT");
        MerchantVoucherProductUpdateDTO request = request(null, List.of(),
                List.of(new MerchantVoucherPackageItemDTO("套餐", 1, "份", 100L)), null);

        assertEquals("VOUCHER_PRODUCT_TYPE_CONFLICT", assertThrows(BusinessException.class,
                () -> validator.validate(product, request)).code());
    }

    @Test
    void acceptsCompletePersistedCashVoucherForSubmission() {
        VoucherProduct product = completeCash().setUsageRulesJson("""
                [{"dayOfWeek":"MONDAY","closed":false,"periods":[{"open":"09:00","close":"18:00"}]},
                 {"dayOfWeek":"TUESDAY","closed":true,"periods":[]},
                 {"dayOfWeek":"WEDNESDAY","closed":true,"periods":[]},
                 {"dayOfWeek":"THURSDAY","closed":true,"periods":[]},
                 {"dayOfWeek":"FRIDAY","closed":true,"periods":[]},
                 {"dayOfWeek":"SATURDAY","closed":true,"periods":[]},
                 {"dayOfWeek":"SUNDAY","closed":true,"periods":[]}]
                """);

        validator.validateComplete(product, List.of());
    }

    @Test
    void rejectsPersistedVoucherWithoutAllSevenUsageDays() {
        VoucherProduct product = completeCash().setUsageRulesJson("""
                [{"dayOfWeek":"MONDAY","closed":false,"periods":[{"open":"09:00","close":"18:00"}]}]
                """);

        BusinessException failure = assertThrows(BusinessException.class,
                () -> validator.validateComplete(product, List.of()));

        assertEquals("VOUCHER_PRODUCT_INCOMPLETE", failure.code());

        product.setUsageRulesJson("[]").setValidityType("UNKNOWN");
        BusinessException invalidValidity = assertThrows(BusinessException.class,
                () -> validator.validateComplete(product, List.of()));
        assertEquals("VOUCHER_PRODUCT_INCOMPLETE", invalidValidity.code());
    }

    private VoucherProduct product(String type) {
        return new VoucherProduct().setId(31L).setShopId(10L).setProductType(type)
                .setPlatformDiscountAmount(0L).setReviewStatus("DRAFT").setVersion(0);
    }

    private VoucherProduct completeCash() {
        return product("CASH").setTitle("代金券").setCoverMediaId(91L).setPriceAmount(4200L)
                .setMarketAmount(5000L).setFaceValueAmount(5000L).setMinimumSpendAmount(5000L)
                .setTotalStock(100).setAvailableStock(100).setSoldCount(0).setPurchaseLimit(1)
                .setSaleBeginTime(LocalDateTime.of(2026, 11, 1, 0, 0))
                .setSaleEndTime(LocalDateTime.of(2026, 12, 1, 0, 0))
                .setValidityType("DAYS_AFTER_PURCHASE").setValidDays(30)
                .setExcludedDatesJson("[]").setReservationRequired(false);
    }

    private MerchantVoucherProductUpdateDTO request(String cover, List<String> details,
            List<MerchantVoucherPackageItemDTO> items, VoucherProductCashRuleDTO cashRule) {
        return new MerchantVoucherProductUpdateDTO(0, " 标题 ", null, cover, details,
                1000L, 5000L, 100L, cashRule == null ? null : 5000L,
                cashRule == null ? null : 5000L, null, 10, 1, null, null, null, null,
                null, null, List.of(), List.of(), false, null, false, true, true,
                items, List.of(), List.of(), cashRule, null, null);
    }
}
