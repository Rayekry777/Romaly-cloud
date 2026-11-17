package com.roamly.trade.service;

import com.roamly.trade.repository.TradeVoucherRepository;
import com.roamly.trade.security.TradeAuthorityGateway;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.trade.exception.BusinessException;
import com.roamly.api.identity.ConsumerSummary;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;

class VoucherQrTokenServiceTest {
    private static final String SECRET = "0123456789abcdef0123456789abcdef";
    private static final Clock CLOCK = Clock.fixed(
            Instant.parse("2026-10-25T08:30:00Z"), ZoneId.of("Asia/Shanghai"));
    private final TradeVoucherRepository vouchers = mock(TradeVoucherRepository.class);
    private final TradeAuthorityGateway authorities = mock(TradeAuthorityGateway.class);
    private final VoucherQrTokenService service =
            new VoucherQrTokenService(vouchers, authorities, CLOCK, SECRET);

    @Test
    void lazilyCreatesAndThenReturnsTheSameSignedToken() {
        var voucher = voucher("UNUSED", LocalDateTime.of(2026, 10, 26, 0, 0));
        var qr = new TradeVoucherRepository.QrCode(
                81L, 51L, "0123456789abcdef0123456789abcdef", 1, voucher.expireTime());
        when(authorities.requireConsumer()).thenReturn(consumer("51"));
        when(vouchers.findForConsumer(81L, 51L)).thenReturn(voucher);
        when(vouchers.findQrByVoucherId(81L)).thenReturn(null, qr);
        when(vouchers.findQrByTokenKey(qr.tokenKey())).thenReturn(qr);

        var first = service.issue(81L);
        var second = service.issue(81L);

        verify(vouchers).insertQr(any());
        assertEquals(second.token(), service.issue(81L).token());
        assertEquals("rq1", first.token().split("\\.")[0]);
        assertEquals(81L, service.resolve(second.token()).voucherId());
    }

    @Test
    void rereadsWinnerAfterConcurrentFirstIssue() {
        var voucher = voucher("UNUSED", null);
        var winner = new TradeVoucherRepository.QrCode(
                81L, 51L, "fedcba9876543210fedcba9876543210", 1, null);
        when(authorities.requireConsumer()).thenReturn(consumer("51"));
        when(vouchers.findForConsumer(81L, 51L)).thenReturn(voucher);
        when(vouchers.findQrByVoucherId(81L)).thenReturn(null, winner);
        org.mockito.Mockito.doThrow(new DuplicateKeyException("duplicate"))
                .when(vouchers).insertQr(any());

        assertEquals(winner.tokenKey(), service.issue(81L).token().split("\\.")[1]);
    }

    @Test
    void rejectsOtherUserStateValidityTamperingAndExpiry() {
        when(authorities.requireConsumer()).thenReturn(consumer("51"));
        when(vouchers.findForConsumer(81L, 51L)).thenReturn(null);
        assertCode("USER_VOUCHER_NOT_FOUND", () -> service.issue(81L));

        when(vouchers.findForConsumer(81L, 51L)).thenReturn(voucher("USED", null));
        assertCode("VOUCHER_NOT_USABLE", () -> service.issue(81L));

        when(vouchers.findForConsumer(81L, 51L)).thenReturn(voucher("UNUSED",
                LocalDateTime.of(2026, 10, 25, 16, 30)));
        assertCode("VOUCHER_NOT_IN_VALIDITY", () -> service.issue(81L));

        var qr = new TradeVoucherRepository.QrCode(
                81L, 51L, "0123456789abcdef0123456789abcdef", 1,
                LocalDateTime.of(2026, 10, 26, 0, 0));
        when(vouchers.findQrByTokenKey(qr.tokenKey())).thenReturn(qr);
        String signed = sign(qr);
        assertCode("QR_TOKEN_INVALID", () -> service.resolve(signed + "changed"));

        var expired = new TradeVoucherRepository.QrCode(qr.voucherId(), qr.userId(), qr.tokenKey(),
                qr.version(), LocalDateTime.of(2026, 10, 25, 16, 30));
        when(vouchers.findQrByTokenKey(qr.tokenKey())).thenReturn(expired);
        String expiredToken = sign(expired);
        assertCode("QR_TOKEN_EXPIRED", () -> service.resolve(expiredToken));
    }

    @Test
    void rejectsWeakSecretAtStartup() {
        assertThrows(IllegalArgumentException.class,
                () -> new VoucherQrTokenService(vouchers, authorities, CLOCK, "short"));
    }

    private ConsumerSummary consumer(String id) {
        return new ConsumerSummary(id, "用户", null);
    }

    private TradeVoucherRepository.RedemptionVoucher voucher(String status, LocalDateTime expiry) {
        return new TradeVoucherRepository.RedemptionVoucher(
                81L, 51L, 31L, 10L, "9012", 1, status,
                LocalDateTime.of(2026, 10, 25, 0, 0), expiry);
    }

    private void assertCode(String code, org.junit.jupiter.api.function.Executable action) {
        BusinessException exception = assertThrows(BusinessException.class, action);
        assertEquals(code, exception.code());
    }

    private String sign(TradeVoucherRepository.QrCode qr) {
        try {
            long expiry = qr.expireTime() == null ? 0L : qr.expireTime().toEpochSecond(ZoneOffset.UTC);
            String payload = qr.tokenKey() + "|" + qr.voucherId() + "|" + qr.userId()
                    + "|" + qr.version() + "|" + expiry;
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return "rq1." + qr.tokenKey() + "." + Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) {
            throw new IllegalStateException(exception);
        }
    }
}
