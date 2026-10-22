package com.ray.service.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.ray.dto.MerchantVoucherPackageItemDTO;
import com.ray.dto.MerchantVoucherProductUpdateDTO;
import com.ray.dto.VoucherProductCashRuleDTO;
import com.ray.entity.VoucherProduct;
import com.ray.exception.BusinessException;
import java.util.List;
import org.junit.jupiter.api.Test;

class ProductDraftValidatorTest {
    private final ProductDraftValidator validator = new ProductDraftValidator();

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

    private VoucherProduct product(String type) {
        return new VoucherProduct().setId(31L).setShopId(10L).setProductType(type)
                .setPlatformDiscountAmount(0L).setReviewStatus("DRAFT").setVersion(0);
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
