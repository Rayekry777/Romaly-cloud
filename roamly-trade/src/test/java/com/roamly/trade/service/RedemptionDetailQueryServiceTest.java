package com.roamly.trade.service;

import com.roamly.trade.repository.RedemptionDetailQueryRepository;
import com.roamly.trade.security.RedemptionFinancialAuthority;
import com.roamly.trade.security.TradeAdminAuthorityService;
import com.roamly.trade.security.TradeAuthorityGateway;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import com.roamly.trade.exception.BusinessException;
import com.roamly.trade.vo.RedemptionIncomeBreakdownVO;
import com.roamly.api.finance.RedemptionFinancialContext;
import com.roamly.api.finance.RedemptionFinancialReference;
import com.roamly.api.identity.AdminAuthority;
import com.roamly.api.merchant.MerchantAuthority;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** 独立验证详情权限、完整历史快照及单体展示状态口径。 */
class RedemptionDetailQueryServiceTest {
    private final RedemptionDetailQueryRepository repository = mock(RedemptionDetailQueryRepository.class);
    private final TradeAuthorityGateway merchants = mock(TradeAuthorityGateway.class);
    private final TradeAdminAuthorityService admins = mock(TradeAdminAuthorityService.class);
    private final RedemptionFinancialAuthority finance = mock(RedemptionFinancialAuthority.class);
    private final RedemptionDetailQueryService service = new RedemptionDetailQueryService(repository,merchants,admins,finance);
    private final LocalDateTime ordered = LocalDateTime.of(2026,1,1,9,0);
    private final LocalDateTime paid = ordered.plusMinutes(1);
    private final LocalDateTime redeemed = ordered.plusHours(1);
    private final RedemptionIncomeBreakdownVO income = new RedemptionIncomeBreakdownVO(10000L,100L,200L,9700L,12345L,321,101L,-23L);

    @BeforeEach void authority() {
        when(merchants.requireMerchantRedemptionReader()).thenReturn(new MerchantAuthority("7","VERIFIER","ACTIVE","3",List.of("merchant:redemption:manage")));
        when(admins.current()).thenReturn(new AdminAuthority("17","FINANCE",List.of("TRADE_READ")));
        when(finance.read(anyList())).thenReturn(Map.of("9",context(false,false,false,false)));
    }

    @Test void authorityDenialPrecedesAllDetailAndFinancialReads() {
        doThrow(new BusinessException(403,"MERCHANT_ACCOUNT_DISABLED","disabled")).when(merchants).requireMerchantRedemptionReader();
        doThrow(new BusinessException(403,"ADMIN_FORBIDDEN","denied")).when(admins).current();
        assertEquals("MERCHANT_ACCOUNT_DISABLED",assertThrows(BusinessException.class,() -> service.merchant(9L)).code());
        assertEquals("ADMIN_FORBIDDEN",assertThrows(BusinessException.class,() -> service.admin(9L)).code());
        verifyNoInteractions(repository,finance);
    }

    @Test void missingAndForeignResourcesAreHiddenBeforeRelatedOrFinancialLookup() {
        assertEquals("REDEMPTION_NOT_FOUND",assertThrows(BusinessException.class,() -> service.merchant(9L)).code());
        assertEquals("REDEMPTION_NOT_FOUND",assertThrows(BusinessException.class,() -> service.admin(9L)).code());
        verify(repository).find(9L,3L); verify(repository).find(9L,null); verifyNoMoreInteractions(repository);
        verifyNoInteractions(finance); verify(merchants,never()).requireMerchantOrderReader();
    }

    @Test void verifierReceivesAllHistoricalFieldsAndLatestRatherThanAnyRefundControlsDetail() {
        populate("SUCCEEDED","11");
        when(finance.read(anyList())).thenReturn(Map.of("9",context(false,false,true,false)));
        var result = service.merchant(9L);
        assertEquals("9",result.id()); assertEquals("8",result.voucherId()); assertEquals("11",result.orderId());
        assertEquals("2",result.productId()); assertEquals("3",result.shopId()); assertEquals("7",result.operatorId());
        assertEquals("SUCCEEDED",result.status()); assertEquals("可撤销核销",result.statusLabel());
        assertEquals(3,result.useCount()); assertEquals(4,result.remainingUseCount()); assertEquals("123456789012",result.voucherCode());
        assertEquals("历史标题",result.productTitle()); assertEquals("/snapshot-cover",result.productCover());
        assertEquals("历史门店",result.shopName()); assertEquals("历史核销员",result.operatorName());
        assertEquals("QR_CODE",result.redemptionMethod()); assertEquals("历史备注",result.merchantNote()); assertEquals(income,result.income());
        assertTrue(result.canReverse()); assertTrue(result.canAssistRefund()); assertEquals("21",result.refundId());
        assertEquals("CONTENT",result.orderSource()); assertEquals("CONTENT",result.dealChannel()); assertEquals("CONSUMER",result.promoterRole());
        assertEquals("原带货人",result.promoterName()); assertEquals("/posts/old",result.contentAddress());
        assertEquals(ordered,result.orderTime()); assertEquals(paid,result.paidTime()); assertEquals(redeemed,result.redeemedTime());
        assertNull(result.reversedTime()); assertNull(result.reversalReason());
        verify(finance).read(List.of(new RedemptionFinancialReference("9","8")));
        verifyNoInteractions(admins); verify(merchants,never()).requireMerchantOrderReader();
    }

    @Test void refundedLatestOverridesReversedStatusButDoesNotEraseReversalHistoryOrMoney() {
        populate("REVERSED","11");
        when(finance.read(anyList())).thenReturn(Map.of("9",context(true,false,true,true)));
        var result = service.admin(9L);
        assertEquals("REFUNDED",result.status()); assertEquals("核销已退款",result.statusLabel());
        assertFalse(result.canReverse()); assertFalse(result.canAssistRefund()); assertEquals(income,result.income());
        assertEquals(redeemed.plusDays(1),result.reversedTime()); assertEquals("原撤销原因",result.reversalReason());
        verify(admins).current(); verify(repository).find(9L,null); verifyNoInteractions(merchants);
    }

    @Test void settledAndReversedRecordsMayStillAssistRefundWhileActiveRefundBlocksBothActions() {
        populate("SUCCEEDED","11");
        when(finance.read(anyList())).thenReturn(Map.of("9",context(false,false,false,true)));
        var settled = service.merchant(9L);
        assertFalse(settled.canReverse()); assertTrue(settled.canAssistRefund()); assertEquals("已核销",settled.statusLabel());
        when(finance.read(anyList())).thenReturn(Map.of("9",context(false,true,false,false)));
        var active = service.merchant(9L);
        assertFalse(active.canReverse()); assertFalse(active.canAssistRefund()); assertEquals("已核销",active.statusLabel());
        populate("REVERSED","11");
        when(finance.read(anyList())).thenReturn(Map.of("9",context(false,false,false,false)));
        var reversed = service.merchant(9L);
        assertFalse(reversed.canReverse()); assertTrue(reversed.canAssistRefund()); assertEquals("核销已撤销",reversed.statusLabel());
    }

    @Test void missingVoucherDoesNotByItselfChangeCanReverseAndRefundingVoucherOnlyBlocksAssist() {
        populate("SUCCEEDED","11");
        for (String state : List.of("REFUNDING","REFUNDED")) {
            when(repository.voucher("8")).thenReturn(new RedemptionDetailQueryRepository.VoucherRow("11","123456789012",4,state));
            var result = service.merchant(9L);
            assertTrue(result.canReverse()); assertFalse(result.canAssistRefund());
        }
        doReturn(null).when(repository).voucher("8");
        var missing = service.merchant(9L);
        assertTrue(missing.canReverse()); assertFalse(missing.canAssistRefund());
        assertNull(missing.remainingUseCount()); assertNull(missing.voucherCode()); assertEquals("CONTENT",missing.orderSource());
    }

    @Test void nullRemainingDefaultsToOneWhileMissingOrderLeavesOnlyOrderMetadataEmpty() {
        populate("SUCCEEDED","11");
        when(repository.voucher("8")).thenReturn(new RedemptionDetailQueryRepository.VoucherRow("11","123456789012",null,"UNUSED"));
        doReturn(null).when(repository).order("11");
        var result = service.merchant(9L);
        assertEquals(1,result.remainingUseCount()); assertTrue(result.canAssistRefund()); assertEquals(income,result.income());
        assertEquals("11",result.orderId()); assertNull(result.orderSource()); assertNull(result.orderTime()); assertNull(result.paidTime());
        assertEquals("历史标题",result.productTitle());
    }

    @Test void nullRedemptionOrderUsesVoucherOrderForMetadataWithoutRewritingSnapshotId() {
        populate("SUCCEEDED",null);
        var result = service.merchant(9L);
        assertNull(result.orderId()); assertEquals("CONTENT",result.orderSource()); assertEquals(ordered,result.orderTime());
        verify(repository).order("11");
    }

    @Test void unavailableFinancialAuthorityNeverProducesAFalseSuccessView() {
        populate("SUCCEEDED","11");
        doThrow(new BusinessException(503,"FINANCE_AUTHORITY_UNAVAILABLE","unavailable")).when(finance).read(anyList());
        assertEquals("FINANCE_AUTHORITY_UNAVAILABLE",assertThrows(BusinessException.class,() -> service.merchant(9L)).code());
    }

    private void populate(String status,String orderId) {
        var row = new RedemptionDetailQueryRepository.RedemptionRow("9","8",orderId,"2","3","7",status,3,
                "历史标题","/snapshot-cover","历史门店","历史核销员","QR_CODE","历史备注",income,redeemed,
                status.equals("REVERSED")?redeemed.plusDays(1):null,status.equals("REVERSED")?"原撤销原因":null);
        when(repository.find(9L,3L)).thenReturn(row); when(repository.find(9L,null)).thenReturn(row);
        when(repository.voucher("8")).thenReturn(new RedemptionDetailQueryRepository.VoucherRow("11","123456789012",4,"PARTIALLY_USED"));
        when(repository.order("11")).thenReturn(new RedemptionDetailQueryRepository.OrderRow("CONTENT","CONTENT","CONSUMER","原带货人","/posts/old",ordered,paid));
    }
    private RedemptionFinancialContext context(boolean refunded,boolean active,boolean any,boolean settled) {
        return new RedemptionFinancialContext("9","8","21",refunded,active,any,settled);
    }
}
