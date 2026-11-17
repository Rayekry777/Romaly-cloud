package com.roamly.trade.vo;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDateTime;

/** 与单体商户核销预览保持一致的最小展示结果。 */
@Schema(description = "核销预览")
public record VoucherRedemptionPreviewVO(
        String previewToken,
        @Schema(type = "string") String voucherId,
        String codeLast4,
        String productTitle,
        String productType,
        String productTypeLabel,
        String benefitText,
        String validityText,
        String usageRules,
        Integer remainingUseCount,
        LocalDateTime expiresAt) {}
