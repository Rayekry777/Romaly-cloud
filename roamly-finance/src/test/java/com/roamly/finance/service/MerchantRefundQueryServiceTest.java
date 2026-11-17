package com.roamly.finance.service;

import com.roamly.finance.client.FinanceRefundReadTradeGateway;
import com.roamly.finance.exception.FinanceBusinessException;
import com.roamly.finance.repository.FinanceRefundRepository;
import com.roamly.finance.repository.MerchantRefundQueryRepository;
import com.roamly.finance.security.FinanceMerchantAfterSalesAuthority;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.finance.enums.MerchantAfterSaleStage;
import com.roamly.finance.vo.VoucherRefundVO;
import com.roamly.api.merchant.MerchantAuthority;
import com.roamly.api.trade.MerchantRefundCandidateSnapshot;
import com.roamly.api.trade.RefundOrderReference;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 固定商户售后四项只读接口的权限、筛选和逐券资格口径。 */
class MerchantRefundQueryServiceTest {
    private final FinanceMerchantAfterSalesAuthority authorities = mock(FinanceMerchantAfterSalesAuthority.class);
    private final FinanceRefundReadTradeGateway trade = mock(FinanceRefundReadTradeGateway.class);
    private final MerchantRefundQueryRepository queries = mock(MerchantRefundQueryRepository.class);
    private final FinanceRefundRepository refunds = mock(FinanceRefundRepository.class);
    private final FinanceRefundService views = mock(FinanceRefundService.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-11-05T04:00:00Z"), ZoneId.of("Asia/Shanghai"));
    private final MerchantRefundQueryService service = new MerchantRefundQueryService(
            authorities, trade, queries, refunds, views, clock);

    @BeforeEach
    void authority() {
        MerchantAuthority authority = new MerchantAuthority("8", "TENANT", "ACTIVE", "10", List.of());
        when(authorities.reader()).thenReturn(authority);
        when(authorities.creator()).thenReturn(authority);
    }

    @Test
    void listUsesReaderAndExactStageKeywordWithCurrentPresentation() {
        var refund = refund();
        when(trade.resolveVoucher(eq(10L), org.mockito.ArgumentMatchers.anyString())).thenReturn(81L);
        when(queries.findPage(10L, List.of("REJECTED", "FAILED"), true,
                91L, 81L, 1, 20)).thenReturn(new FinanceRefundRepository.RefundPage(List.of(refund), 1));
        when(trade.orderReferences(List.of(71L))).thenReturn(Map.of(71L,
                new RefundOrderReference("71", "31", "当前标题")));
        when(queries.findLatestPaymentProviders(List.of(71L))).thenReturn(Map.of(71L, "WECHAT"));
        when(refunds.findItemsByRefundIds(List.of(91L))).thenReturn(Map.of(91L, List.of()));
        VoucherRefundVO expected = mock(VoucherRefundVO.class);
        when(views.merchantView(refund, List.of(), "当前标题", "WECHAT")).thenReturn(expected);

        var result = service.list(null, MerchantAfterSaleStage.DECLINED, " 91 ", 1, 20);

        assertEquals(expected, result.items().getFirst());
        verify(authorities).reader();
    }

    @Test
    void statusDoesNotTrimAndInvalidFilterStopsBeforeTradeOrFinance() {
        FinanceBusinessException invalid = assertThrows(FinanceBusinessException.class,
                () -> service.list(" REQUESTED ", null, null, 1, 20));
        assertEquals("INVALID_STATUS", invalid.code());
        FinanceBusinessException conflict = assertThrows(FinanceBusinessException.class,
                () -> service.list("REQUESTED", MerchantAfterSaleStage.PENDING, null, 1, 20));
        assertEquals("INVALID_REFUND_FILTER", conflict.code());
        verify(queries, never()).findPage(eq(10L), anyList(), eq(false), eq(null), eq(null), eq(1), eq(20));
    }

    @Test
    void candidateRequiresCreatorAndAllowsUsedWhileActiveUnusedIsRejected() {
        when(trade.candidate(eq(10L), eq(71L), org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(new MerchantRefundCandidateSnapshot("71", "历史标题", "PAID", 2,
                        101L, null, List.of(
                        voucher("81", 1, "USED", true, true, null),
                        voucher("82", 2, "UNUSED", true, true, null))));
        when(queries.findActiveVoucherIds(71L)).thenReturn(Set.of(82L));

        var result = service.candidate("71");

        assertTrue(result.refundable());
        assertTrue(result.vouchers().getFirst().refundable());
        assertEquals(50L, result.vouchers().getFirst().refundAmount());
        assertFalse(result.vouchers().getLast().refundable());
        assertEquals(51L, result.vouchers().getLast().refundAmount());
        assertEquals("该券已有退款记录", result.vouchers().getLast().unavailableReason());
        verify(authorities).creator();
        verify(authorities, never()).reader();
    }

    @Test
    void candidatePreservesHistoricalZeroQuantityButUsesSafeAllocationDivisor() {
        when(trade.candidate(eq(10L), eq(71L), org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(new MerchantRefundCandidateSnapshot("71", "历史标题", "PAID", 0,
                        101L, null, List.of(voucher("81", 1, "UNUSED", true, true, null))));
        when(queries.findActiveVoucherIds(71L)).thenReturn(Set.of());

        var result = service.candidate("71");

        assertEquals(0, result.quantity());
        assertEquals(101L, result.vouchers().getFirst().refundAmount());
    }

    @Test
    void expiryBoundaryUsesExpiredRuleAndMissingProductIsDistinct() {
        LocalDateTime boundary = LocalDateTime.of(2026, 11, 5, 12, 0);
        when(trade.candidate(eq(10L), eq(71L), org.mockito.ArgumentMatchers.anyString()))
                .thenReturn(new MerchantRefundCandidateSnapshot("71", "标题", "PAID", 1, 100L,
                        null, List.of(voucher("81", 1, "UNUSED", false, true, boundary))));
        when(queries.findActiveVoucherIds(71L)).thenReturn(Set.of());
        var result = service.candidate("71");
        assertFalse(result.vouchers().getFirst().refundable());
        assertEquals("退款商品不存在", result.vouchers().getFirst().unavailableReason());
    }

    private MerchantRefundCandidateSnapshot.Voucher voucher(String id, int sequence,
            String status, boolean exists, boolean anytime, LocalDateTime expiry) {
        return new MerchantRefundCandidateSnapshot.Voucher(id, sequence, "1234", status,
                expiry, exists, anytime, false);
    }

    private FinanceRefundRepository.Refund refund() {
        return new FinanceRefundRepository.Refund(91L, 81L, 71L, 7L, 10L, 100L,
                "REQUESTED", "SHOP_EXCEPTION", null, "历史标题", "MOCK", "MERCHANT",
                null, null, null, null, "PENDING_REVIEW", "NOT_STARTED", null,
                null, null, 0, null, null, null, 0,
                LocalDateTime.of(2026, 11, 5, 10, 0), null, null);
    }
}
