package com.roamly.trade;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.api.trade.RefundReservationCommand;
import com.roamly.api.trade.RefundReservationReceipt;
import com.roamly.api.trade.RefundDecisionCommand;
import com.roamly.api.trade.RefundDecisionReceipt;
import com.roamly.api.trade.RefundDecisionVoucher;
import jakarta.servlet.http.HttpServletRequest;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 固定控制器只使用过滤器已认证的调用方，不信任正文中的服务身份。 */
class InternalTradeRefundControllerTest {
    @Test
    void delegatesWithAuthenticatedCallerAndIdempotencyKey() {
        var service = mock(TradeRefundReservationService.class);
        var request = mock(HttpServletRequest.class);
        var command = new RefundReservationCommand("91", "7", "71",
                List.of("81"), LocalDateTime.of(2026, 10, 25, 12, 0));
        var expected = new RefundReservationReceipt("91", "71", "7", "10",
                "双人餐", 300L, "AUTO_APPROVED", List.of());
        when(request.getAttribute("roamly.service.caller")).thenReturn("roamly-finance");
        when(service.reserve("roamly-finance", "refund-key-001", command)).thenReturn(expected);

        var actual = new InternalTradeRefundController(service,
                mock(TradeRefundDecisionService.class), request)
                .reserve("refund-key-001", command);

        assertEquals(expected, actual);
        verify(service).reserve("roamly-finance", "refund-key-001", command);
    }

    @Test
    void delegatesDecisionWithAuthenticatedCaller() {
        var reservations = mock(TradeRefundReservationService.class);
        var decisions = mock(TradeRefundDecisionService.class);
        var request = mock(HttpServletRequest.class);
        var command = new RefundDecisionCommand("91", "71", "REJECTED",
                List.of(new RefundDecisionVoucher("81", false)), true,
                LocalDateTime.of(2026, 10, 25, 12, 0));
        var expected = new RefundDecisionReceipt("91", "71", "REJECTED", "REJECTED");
        when(request.getAttribute("roamly.service.caller")).thenReturn("roamly-finance");
        when(decisions.decide("roamly-finance", "decision-key-001", command))
                .thenReturn(expected);

        var actual = new InternalTradeRefundController(reservations, decisions, request)
                .decide("decision-key-001", command);

        assertEquals(expected, actual);
        verify(decisions).decide("roamly-finance", "decision-key-001", command);
    }
}
