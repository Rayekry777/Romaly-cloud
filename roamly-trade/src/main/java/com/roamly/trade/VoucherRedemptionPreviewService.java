package com.roamly.trade;

import com.ray.dto.VoucherRedemptionPreviewDTO;
import com.ray.dto.VoucherQrTokenPreviewDTO;
import com.ray.exception.BusinessException;
import com.ray.vo.VoucherRedemptionPreviewVO;
import com.roamly.api.merchant.MerchantAuthority;
import com.roamly.api.product.ProductRedemptionSnapshot;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.UUID;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

/** 商户核销预览：只读权威业务事实，仅保存五分钟临时确认上下文。 */
@Service
public class VoucherRedemptionPreviewService {
    private static final String PREVIEW_PREFIX = "roamly:redemption:preview:";
    private static final Duration PREVIEW_TTL = Duration.ofMinutes(5);
    private final TradeVoucherRepository vouchers;
    private final TradeAuthorityGateway authorities;
    private final StringRedisTemplate redis;
    private final Clock clock;
    private final VoucherQrTokenService qrTokens;

    public VoucherRedemptionPreviewService(TradeVoucherRepository vouchers,
            TradeAuthorityGateway authorities, StringRedisTemplate redis, Clock clock,
            VoucherQrTokenService qrTokens) {
        this.vouchers = vouchers;
        this.authorities = authorities;
        this.redis = redis;
        this.clock = clock;
        this.qrTokens = qrTokens;
    }

    /** 按券码生成一次核销预览；不修改用户券、核销记录或账本。 */
    public VoucherRedemptionPreviewVO preview(VoucherRedemptionPreviewDTO request) {
        MerchantAuthority operator = authorities.requireMerchantOperator();
        var voucher = vouchers.findByCodeHash(sha256(request.code()));
        validate(operator, voucher);
        return create(operator, voucher, "MANUAL_CODE");
    }

    /** 验证固定二维码并生成一次核销预览；二维码和券事实均不改变。 */
    public VoucherRedemptionPreviewVO previewByQrToken(VoucherQrTokenPreviewDTO request) {
        VoucherQrTokenService.Resolution resolution = qrTokens.resolve(request.token());
        var voucher = vouchers.findForRedemption(resolution.voucherId());
        if (voucher == null) {
            throw BusinessException.notFound("VOUCHER_NOT_FOUND", "券不存在");
        }
        if (voucher.userId() != resolution.userId()) {
            throw BusinessException.conflict("QR_TOKEN_INVALID", "二维码绑定关系无效");
        }
        MerchantAuthority operator = authorities.requireMerchantOperator();
        validate(operator, voucher);
        return create(operator, voucher, "QR_CODE");
    }

    private VoucherRedemptionPreviewVO create(MerchantAuthority operator,
            TradeVoucherRepository.RedemptionVoucher voucher, String method) {
        ProductRedemptionSnapshot product = authorities.redemptionProduct(voucher.productId());
        String token = UUID.randomUUID().toString().replace("-", "");
        String context = voucher.id() + "|" + operator.shopId() + "|" + operator.id() + "|" + method;
        try {
            redis.opsForValue().set(PREVIEW_PREFIX + token, context, PREVIEW_TTL);
        } catch (DataAccessException exception) {
            throw new BusinessException(503, "REDEMPTION_PREVIEW_UNAVAILABLE", "核销预览服务暂不可用");
        }
        LocalDateTime expiresAt = LocalDateTime.now(clock).plus(PREVIEW_TTL);
        return new VoucherRedemptionPreviewVO(token, Long.toString(voucher.id()), voucher.codeLast4(),
                product == null ? null : product.title(), product == null ? null : product.productType(),
                product == null ? null : product.productTypeLabel(),
                product == null ? null : product.benefitText(),
                product == null ? null : product.validityText(),
                product == null ? null : product.usageRules(),
                voucher.remainingUseCount() == null ? 1 : voucher.remainingUseCount(), expiresAt);
    }

    private void validate(MerchantAuthority operator, TradeVoucherRepository.RedemptionVoucher voucher) {
        long shopId = Long.parseLong(operator.shopId());
        if (voucher == null || voucher.shopId() != shopId) {
            throw BusinessException.notFound("VOUCHER_NOT_FOUND", "券不存在或不属于当前门店");
        }
        if (!"UNUSED".equals(voucher.status()) && !"PARTIALLY_USED".equals(voucher.status())) {
            throw BusinessException.conflict("VOUCHER_NOT_REDEEMABLE", "券当前不可核销");
        }
        LocalDateTime now = LocalDateTime.now(clock);
        if (voucher.validFrom() != null && voucher.validFrom().isAfter(now)
                || voucher.expireTime() != null && !voucher.expireTime().isAfter(now)) {
            throw BusinessException.conflict("VOUCHER_NOT_IN_VALIDITY", "券不在有效期");
        }
    }

    private String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
