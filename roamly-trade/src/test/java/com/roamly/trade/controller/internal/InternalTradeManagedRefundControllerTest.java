package com.roamly.trade.controller.internal;

import com.roamly.trade.service.TradeManagedRefundReservationService;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.roamly.api.trade.ManagedRefundReservationCommand;
import com.roamly.api.trade.RefundReservationReceipt;
import jakarta.servlet.http.HttpServletRequest;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 控制器只使用过滤器认证的finance调用方。 */
class InternalTradeManagedRefundControllerTest {
    @Test void delegatesAuthenticatedManagedReservation() {
        var service = mock(TradeManagedRefundReservationService.class);
        var request = mock(HttpServletRequest.class);
        var command = new ManagedRefundReservationCommand("91", "MERCHANT", "51", "71",
                "10", List.of("81"), List.of(), LocalDateTime.of(2026, 10, 25, 12, 0));
        var receipt = new RefundReservationReceipt("91", "71", "7", "10",
                "双人餐", 300L, "AUTO_APPROVED", List.of());
        when(request.getAttribute("roamly.service.caller")).thenReturn("roamly-finance");
        when(service.reserve("roamly-finance", "managed-key-001", command))
                .thenReturn(receipt);

        var actual = new InternalTradeManagedRefundController(service, request)
                .reserve("managed-key-001", command);

        assertEquals(receipt, actual);
        verify(service).reserve("roamly-finance", "managed-key-001", command);
    }
}
