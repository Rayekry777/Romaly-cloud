package com.roamly.trade.service;

import com.roamly.trade.repository.AdminOrderQueryRepository;
import com.roamly.trade.security.TradeAdminAuthorityService;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.roamly.trade.exception.BusinessException;
import com.roamly.trade.result.PageResult;
import java.util.List;
import org.junit.jupiter.api.Test;

/** 固定鉴权优先级、历史状态兼容和分页边界。 */
class AdminOrderQueryServiceTest {
    private final TradeAdminAuthorityService authority = mock(TradeAdminAuthorityService.class);
    private final AdminOrderQueryRepository repository = mock(AdminOrderQueryRepository.class);
    private final AdminOrderQueryService service = new AdminOrderQueryService(authority, repository);

    @Test void permissionFailurePrecedesStatusAndPageValidation() {
        when(authority.current()).thenThrow(new BusinessException(403, "ADMIN_FORBIDDEN", "denied"));
        assertEquals("ADMIN_FORBIDDEN", assertThrows(BusinessException.class,
                () -> service.list("bad", 0, 0)).code());
        verifyNoInteractions(repository);
    }

    @Test void acceptsTrimmedCaseInsensitiveAndHistoricalStatuses() {
        for (String state : List.of("paid", "refunding", "refunded", "canceled", "completed", "pending_payment")) {
            service.list(" " + state + " ", 1, 20);
            verify(repository).list(state.toUpperCase(java.util.Locale.ROOT), 1, 20);
        }
    }

    @Test void treatsBlankAsUnfiltered() {
        service.list(" \t", 1, 20);
        verify(repository).list(null, 1, 20);
    }

    @Test void rejectsInvalidStatusWithoutReadingDatabase() {
        assertEquals("INVALID_STATUS", assertThrows(BusinessException.class,
                () -> service.list("PAID' OR 1=1", 1, 20)).code());
        verifyNoInteractions(repository);
    }

    @Test void rejectsInvalidPagesButRetainsExtremeValidPage() {
        assertEquals("INVALID_PAGE", assertThrows(BusinessException.class,
                () -> service.list(null, 0, 20)).code());
        assertEquals("INVALID_PAGE", assertThrows(BusinessException.class,
                () -> service.list(null, 1, 101)).code());
        var empty = new PageResult<com.roamly.trade.vo.VoucherOrderVO>(List.of(), Integer.MAX_VALUE, 100, 3);
        when(repository.list(null, Integer.MAX_VALUE, 100)).thenReturn(empty);
        assertEquals(empty, service.list(null, Integer.MAX_VALUE, 100));
    }
}
