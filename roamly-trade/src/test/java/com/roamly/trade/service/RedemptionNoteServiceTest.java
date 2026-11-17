package com.roamly.trade.service;

import com.roamly.trade.repository.RedemptionDetailQueryRepository;
import com.roamly.trade.security.RedemptionFinancialAuthority;
import com.roamly.trade.security.TradeAdminAuthorityService;
import com.roamly.trade.security.TradeAuthorityGateway;
import com.roamly.trade.transaction.RedemptionNoteTransaction;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.roamly.trade.dto.RedemptionNoteUpdateDTO;
import com.roamly.trade.exception.BusinessException;
import com.roamly.trade.vo.RedemptionIncomeBreakdownVO;
import com.roamly.api.finance.RedemptionFinancialContext;
import com.roamly.api.merchant.MerchantAuthority;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

/** 核销备注更新保留原归属、trim、状态及失败回滚语义。 */
class RedemptionNoteServiceTest {
    private final TradeAuthorityGateway authorities = mock(TradeAuthorityGateway.class);
    private final RedemptionDetailQueryRepository snapshots = mock(RedemptionDetailQueryRepository.class);
    private final RedemptionFinancialAuthority finance = mock(RedemptionFinancialAuthority.class);
    private final RedemptionNoteTransaction transaction = mock(RedemptionNoteTransaction.class);
    private final RedemptionDetailQueryService details = new RedemptionDetailQueryService(snapshots, authorities,
            mock(TradeAdminAuthorityService.class), finance);
    private final RedemptionNoteService service = new RedemptionNoteService(authorities, snapshots, details, transaction);
    private final RedemptionIncomeBreakdownVO income = new RedemptionIncomeBreakdownVO(100L, 1L, 2L, 97L, 100L, 250, 2L, -7L);

    @BeforeEach void defaults() {
        when(authorities.requireMerchantRedemptionReader()).thenReturn(
                new MerchantAuthority("7", "VERIFIER", "ACTIVE", "3", List.of()));
        when(authorities.requestId()).thenReturn("trace-note");
        var time = LocalDateTime.of(2026, 1, 1, 10, 0);
        when(snapshots.find(9L, 3L)).thenReturn(new RedemptionDetailQueryRepository.RedemptionRow(
                "9", "8", "11", "2", "3", "6", "REVERSED", 3, "历史标题", "/old", "历史门店",
                "历史核销员", "QR_CODE", "旧备注", income, time, time.plusDays(1), "历史撤销原因"));
        when(finance.read(anyList())).thenReturn(Map.of("9", new RedemptionFinancialContext(
                "9", "8", "21", false, false, false, true)));
    }

    @Test void trimsNoteAndPreservesThirtyOtherDetailFieldsBeforeTheWrite() {
        var result = service.update(9L, new RedemptionNoteUpdateDTO("  新备注  "));
        assertEquals("新备注", result.merchantNote());
        assertEquals("REVERSED", result.status()); assertEquals("核销已撤销", result.statusLabel());
        assertEquals(3, result.useCount()); assertEquals(income, result.income());
        assertEquals("历史核销员", result.operatorName()); assertEquals("历史门店", result.shopName());
        assertEquals("21", result.refundId()); assertFalse(result.canReverse());
        var ordered = inOrder(authorities, snapshots, finance, transaction);
        ordered.verify(authorities).requireMerchantRedemptionReader();
        ordered.verify(snapshots).find(9L, 3L);
        ordered.verify(finance).read(anyList());
        ordered.verify(transaction).update(9, 3, "7", "新备注", "trace-note");
        verify(transaction, never()).failed(anyLong(), anyString(), anyString());
        verify(authorities, never()).requireMerchantOrderReader();
    }

    @ParameterizedTest @NullSource @ValueSource(strings = {"", "  \t\r\n", "\u2003"})
    void nullEmptyAndUnicodeBlankClearTheNote(String note) {
        assertNull(service.update(9L, new RedemptionNoteUpdateDTO(note)).merchantNote());
        verify(transaction).update(9, 3, "7", null, "trace-note");
    }

    @Test void unicodeWhitespaceIsOnlyRemovedWhenTheWholeInputIsBlankLikeTheMonolith() {
        String note = "\u2003内容\u2003";
        assertEquals(note, service.update(9L, new RedemptionNoteUpdateDTO(note)).merchantNote());
        verify(transaction).update(9, 3, "7", note, "trace-note");
    }

    @Test void missingOrForeignResourcesDoNotReadFinanceOrWriteAnyAudit() {
        when(snapshots.find(9L, 3L)).thenReturn(null);
        assertEquals("REDEMPTION_NOT_FOUND", assertThrows(BusinessException.class,
                () -> service.update(9L, new RedemptionNoteUpdateDTO("x"))).code());
        verifyNoInteractions(finance, transaction);
    }

    @Test void merchantDenialPrecedesResourceFinanceAndWrites() {
        doThrow(new BusinessException(403, "MERCHANT_ACCOUNT_DISABLED", "disabled"))
                .when(authorities).requireMerchantRedemptionReader();
        assertEquals("MERCHANT_ACCOUNT_DISABLED", assertThrows(BusinessException.class,
                () -> service.update(9L, new RedemptionNoteUpdateDTO("x"))).code());
        verifyNoInteractions(snapshots, finance, transaction);
    }

    @Test void financeFailureKeepsTheNoteUntouchedAndRetainsFailedAuditSemantics() {
        var error = new BusinessException(503, "FINANCE_AUTHORITY_UNAVAILABLE", "unavailable");
        when(finance.read(anyList())).thenThrow(error);
        assertSame(error, assertThrows(BusinessException.class, () -> service.update(9L, new RedemptionNoteUpdateDTO("x"))));
        verify(transaction, never()).update(anyLong(), anyLong(), anyString(), any(), anyString());
        verify(transaction).failed(9, "7", "trace-note");
    }

    @Test void writeOrAuditFailureRemainsTheOriginalFailureAfterFailedAuditAttempt() {
        var error = new IllegalStateException("database write failed");
        doThrow(error).when(transaction).update(9, 3, "7", "x", "trace-note");
        doThrow(new IllegalStateException("audit offline")).when(transaction).failed(9, "7", "trace-note");
        assertSame(error, assertThrows(IllegalStateException.class, () -> service.update(9L, new RedemptionNoteUpdateDTO("x"))));
        verify(transaction).failed(9, "7", "trace-note");
    }
}
