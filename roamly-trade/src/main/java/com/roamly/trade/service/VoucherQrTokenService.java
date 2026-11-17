package com.roamly.trade.service;

import com.roamly.trade.repository.TradeVoucherRepository;
import com.roamly.trade.security.TradeAuthorityGateway;

import com.roamly.trade.exception.BusinessException;
import com.roamly.trade.vo.VoucherQrTokenVO;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 为消费者固定签发二维码，并为商户预览验证格式、签名、绑定关系和有效期。 */
@Service
public class VoucherQrTokenService {
    private static final String TOKEN_PREFIX = "rq1";
    private static final String HMAC_ALGORITHM = "HmacSHA256";
    private final TradeVoucherRepository vouchers;
    private final TradeAuthorityGateway authorities;
    private final Clock clock;
    private final String hmacSecret;

    public VoucherQrTokenService(TradeVoucherRepository vouchers, TradeAuthorityGateway authorities,
            Clock clock, @Value("${ray.qr.hmac-secret}") String hmacSecret) {
        if (hmacSecret == null || hmacSecret.length() < 32) {
            throw new IllegalArgumentException("QR HMAC secret must contain at least 32 characters");
        }
        this.vouchers = vouchers;
        this.authorities = authorities;
        this.clock = clock;
        this.hmacSecret = hmacSecret;
    }

    /** 获取或创建当前消费者一张券的固定二维码；并发首次打开由唯一索引仲裁。 */
    @Transactional
    public VoucherQrTokenVO issue(Long voucherId) {
        long userId = parseUserId(authorities.requireConsumer().id());
        var voucher = vouchers.findForConsumer(voucherId, userId);
        validateConsumerVoucher(voucher);
        var qrCode = vouchers.findQrByVoucherId(voucherId);
        if (qrCode == null) {
            var candidate = new TradeVoucherRepository.QrCode(voucherId, userId,
                    UUID.randomUUID().toString().replace("-", ""), 1, voucher.expireTime());
            try {
                vouchers.insertQr(candidate);
                qrCode = candidate;
            } catch (DuplicateKeyException exception) {
                qrCode = vouchers.findQrByVoucherId(voucherId);
                if (qrCode == null) throw exception;
            }
        }
        if (qrCode.userId() != userId) {
            throw new BusinessException(403, "QR_TOKEN_FORBIDDEN", "二维码不属于当前用户");
        }
        return new VoucherQrTokenVO(sign(qrCode), qrCode.expireTime());
    }

    /** 验证固定二维码且不修改二维码、券或核销事实。 */
    public Resolution resolve(String token) {
        if (token == null || token.isBlank()) {
            throw BusinessException.badRequest("QR_TOKEN_INVALID", "二维码令牌无效");
        }
        String[] parts = token.split("\\.", -1);
        if (parts.length != 3 || !TOKEN_PREFIX.equals(parts[0])
                || parts[1].isBlank() || parts[2].isBlank()) {
            throw BusinessException.badRequest("QR_TOKEN_INVALID", "二维码令牌格式无效");
        }
        var qrCode = vouchers.findQrByTokenKey(parts[1]);
        if (qrCode == null) {
            throw BusinessException.conflict("QR_TOKEN_INVALID", "二维码令牌无效");
        }
        String expected = sign(qrCode);
        if (!MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII),
                token.getBytes(StandardCharsets.US_ASCII))) {
            throw BusinessException.conflict("QR_TOKEN_INVALID", "二维码签名无效");
        }
        if (qrCode.expireTime() != null
                && !qrCode.expireTime().isAfter(LocalDateTime.now(clock))) {
            throw BusinessException.conflict("QR_TOKEN_EXPIRED", "二维码已过期");
        }
        return new Resolution(qrCode.voucherId(), qrCode.userId());
    }

    private void validateConsumerVoucher(TradeVoucherRepository.RedemptionVoucher voucher) {
        if (voucher == null) {
            throw BusinessException.notFound("USER_VOUCHER_NOT_FOUND", "用户券不存在");
        }
        if (!"UNUSED".equals(voucher.status()) && !"PARTIALLY_USED".equals(voucher.status())) {
            throw BusinessException.conflict("VOUCHER_NOT_USABLE", "当前券状态不可核销");
        }
        LocalDateTime now = LocalDateTime.now(clock);
        if (voucher.validFrom() != null && voucher.validFrom().isAfter(now)
                || voucher.expireTime() != null && !voucher.expireTime().isAfter(now)) {
            throw BusinessException.conflict("VOUCHER_NOT_IN_VALIDITY", "券不在有效期");
        }
    }

    private String sign(TradeVoucherRepository.QrCode qrCode) {
        String payload = qrCode.tokenKey() + "|" + qrCode.voucherId() + "|" + qrCode.userId()
                + "|" + qrCode.version() + "|" + expiryEpoch(qrCode.expireTime());
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            mac.init(new SecretKeySpec(hmacSecret.getBytes(StandardCharsets.UTF_8), HMAC_ALGORITHM));
            return TOKEN_PREFIX + "." + qrCode.tokenKey() + "." + Base64.getUrlEncoder()
                    .withoutPadding().encodeToString(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) {
            throw new IllegalStateException("二维码签名算法不可用", exception);
        }
    }

    private long expiryEpoch(LocalDateTime expireTime) {
        return expireTime == null ? 0L : expireTime.toEpochSecond(ZoneOffset.UTC);
    }

    private long parseUserId(String value) {
        try {
            long id = Long.parseLong(value);
            if (id < 1) throw new NumberFormatException();
            return id;
        } catch (NumberFormatException exception) {
            throw new BusinessException(503, "CONSUMER_AUTH_SERVICE_UNAVAILABLE", "消费者认证服务暂不可用");
        }
    }

    /** 已完成固定二维码安全校验的最小绑定结果。 */
    public record Resolution(long voucherId, long userId) {}
}
