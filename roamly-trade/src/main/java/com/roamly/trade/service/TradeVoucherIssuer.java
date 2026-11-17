package com.roamly.trade.service;

import com.roamly.trade.dto.VoucherOrderSnapshot;

import com.roamly.trade.repository.TradeVoucherRepository;

import com.roamly.trade.exception.BusinessException;
import com.roamly.api.product.ProductPurchaseSnapshot;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.util.HexFormat;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

/** 按订单数量幂等发券，并固定有效期和金额分摊。 */
@Service
public class TradeVoucherIssuer {
    private static final SecureRandom RANDOM = new SecureRandom();
    private final TradeVoucherRepository vouchers;

    public TradeVoucherIssuer(TradeVoucherRepository vouchers) {
        this.vouchers = vouchers;
    }

    /** 补齐订单尚未发放的券；全部已存在时不重复确认销量。 */
    public boolean issue(VoucherOrderSnapshot order, ProductPurchaseSnapshot product,
            LocalDateTime paidTime) {
        long existing = vouchers.countByOrder(order.id());
        int quantity = order.quantity() == null || order.quantity() < 1 ? 1 : order.quantity();
        if (existing >= quantity) return false;
        Validity validity = validity(product, paidTime);
        int useCount = product.totalUseCount() == null || product.totalUseCount() < 1
                ? 1 : product.totalUseCount();
        for (int sequence = (int) existing + 1; sequence <= quantity; sequence++) {
            boolean issued = false;
            for (int attempt = 0; attempt < 3 && !issued; attempt++) {
                String code = nextCode();
                var voucher = new TradeVoucherRepository.IssuedVoucher(order.userId(), order.id(), sequence,
                        order.productId(), order.shopId(), code, sha256(code), code.substring(8), useCount,
                        split(order.totalAmount(), quantity, sequence),
                        split(order.merchantSubsidyAmount(), quantity, sequence),
                        split(order.platformDiscountAmount(), quantity, sequence),
                        split(order.payAmount(), quantity, sequence),
                        Boolean.TRUE.equals(product.refundAnytime()),
                        Boolean.TRUE.equals(product.refundExpired()),
                        validity.from(), validity.until(), paidTime);
                try {
                    issued = vouchers.insert(voucher) == 1;
                } catch (DuplicateKeyException exception) {
                    issued = vouchers.exists(order.id(), sequence);
                }
            }
            if (!issued) throw new BusinessException(500, "VOUCHER_ISSUE_FAILED", "用户券发放失败");
        }
        return true;
    }

    private Validity validity(ProductPurchaseSnapshot product, LocalDateTime paidTime) {
        if (product == null) throw new BusinessException(500, "VOUCHER_PRODUCT_MISSING", "订单商品不存在");
        if ("FIXED_RANGE".equals(product.validityType()) && product.validBeginTime() != null
                && product.validEndTime() != null && product.validEndTime().isAfter(product.validBeginTime())) {
            return new Validity(product.validBeginTime(), product.validEndTime());
        }
        if ("DAYS_AFTER_PURCHASE".equals(product.validityType())
                && product.validDays() != null && product.validDays() > 0) {
            return new Validity(paidTime, paidTime.plusDays(product.validDays()));
        }
        throw new BusinessException(500, "VOUCHER_VALIDITY_INVALID", "商品有效期配置无效");
    }

    private String nextCode() {
        StringBuilder code = new StringBuilder(12);
        for (int index = 0; index < 12; index++) code.append(RANDOM.nextInt(10));
        return code.toString();
    }

    private long split(Long amount, int parts, int index) {
        long safe = amount == null ? 0 : amount;
        long base = safe / Math.max(1, parts);
        return index == parts ? base + safe % parts : base;
    }

    private String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }

    private record Validity(LocalDateTime from, LocalDateTime until) {}
}
