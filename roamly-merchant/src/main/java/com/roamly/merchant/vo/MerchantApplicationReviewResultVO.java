package com.roamly.merchant.vo;

import com.roamly.merchant.enums.MerchantApplicationReviewDecision;
import com.roamly.merchant.enums.MerchantApplicationStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDateTime;

/** 管理端申请审核的最终决定和可选门店摘要。 */
@Schema(description="商户申请审核结果")
public record MerchantApplicationReviewResultVO(
    @Schema(type="string") String applicationId,
    MerchantApplicationStatus status,
    String statusLabel,
    MerchantApplicationReviewDecision decision,
    String decisionLabel,
    @Schema(type="string") String reviewerAdminId,
    String reviewerDisplayName,
    LocalDateTime reviewedAt,
    @Schema(minimum="0") int version,
    AdminShopSummaryVO shop) {}
