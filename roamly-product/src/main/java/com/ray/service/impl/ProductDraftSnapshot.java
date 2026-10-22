package com.ray.service.impl;

import com.ray.dto.BusinessDayHoursDTO;
import com.ray.dto.MerchantVoucherPackageItemDTO;
import com.ray.dto.VoucherProductCashRuleDTO;
import com.ray.dto.VoucherProductDetailDTO;
import com.ray.dto.VoucherProductDiscountRuleDTO;
import com.ray.dto.VoucherProductMultiUseRuleDTO;
import com.ray.dto.VoucherProductTagDTO;
import com.ray.enums.VoucherValidityType;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/** 校验和归一化后的商品草稿完整快照。 */
record ProductDraftSnapshot(
        String title, String subTitle, Long coverMediaId, List<Long> detailMediaIds,
        Long priceAmount, Long marketAmount, Long merchantSubsidyAmount, Long platformDiscountAmount,
        Long faceValueAmount, Long minimumSpendAmount, Integer totalUseCount,
        Integer totalStock, Integer purchaseLimit, LocalDateTime saleBeginTime, LocalDateTime saleEndTime,
        VoucherValidityType validityType, LocalDateTime validBeginTime, LocalDateTime validEndTime,
        Integer validDays, List<BusinessDayHoursDTO> usageRules, List<LocalDate> excludedDates,
        Boolean reservationRequired, String reservationNotice, Boolean stackable,
        Boolean refundAnytime, Boolean refundExpired, List<MerchantVoucherPackageItemDTO> packageItems,
        List<VoucherProductDetailDTO> details, List<VoucherProductTagDTO> tags,
        VoucherProductCashRuleDTO cashRule, VoucherProductDiscountRuleDTO discountRule,
        VoucherProductMultiUseRuleDTO multiUseRule) {}
